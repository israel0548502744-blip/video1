#!/usr/bin/env python3
"""Turn an rCM-distilled Wan 2.1 T2V checkpoint into a safetensors file that stable-diffusion.cpp reads.

rCM (NVlabs/rcm) saves its student network as a PyTorch file whose keys start with "net." and whose
patch embedding is a Linear layer ([dim, 16*1*2*2]) instead of Wan's Conv3d ([dim, 16, 1, 2, 2]).
The flattening order is the same ("(c kt kh kw)", rcm/networks/wan2pt1.py), so a reshape is enough.
Every other key already has Wan's original name (blocks.N.self_attn.q.weight, head.head.weight, ...).

Usage (needs only numpy; torch is NOT needed: the .pt file is read by a restricted unpickler that
accepts nothing but plain tensors, so no pickled code can run):
  python3 -I tools/rcm/convert_rcm.py rCM_Wan2.1_T2V_1.3B_480p.pt wan21_rcm_1.3b.safetensors \
      [--reference Wan2.1-T2V-1.3B-Q8_0.gguf | wan2.1_t2v_1.3B_fp16.safetensors]
then
  sd-cli -M convert -m wan21_rcm_1.3b.safetensors --type q8_0 -o Wan2.1-T2V-1.3B-rCM-Q8_0.gguf

--reference (the Wan 2.1 T2V 1.3B GGUF the app already uses, needs the `gguf` package, or Comfy-Org's
safetensors, needs `safetensors`) makes the script check that the converted file has exactly the same
tensor names and shapes as the base model stable-diffusion.cpp already runs.

Tested 2026-12-25 on rCM_Wan2.1_T2V_1.3B_480p.pt (sha256 3baa20e8...7370a): 825 tensors, 30 blocks,
bf16, no problems against Wan2.1-T2V-1.3B-Q8_0.gguf (samuelchristlie).
"""
import argparse
import collections
import json
import pickle
import sys
import zipfile

import numpy as np

PATCH = (1, 2, 2)
NESTED = ("net_ema", "ema", "model", "state_dict", "net")


def unwrap(obj):
    """Finds the flat name -> tensor dict inside a saved checkpoint."""
    if not isinstance(obj, dict):
        raise SystemExit("checkpoint is not a dict")
    if any(hasattr(v, "shape") for v in obj.values()):
        return obj
    for key in NESTED:
        if isinstance(obj.get(key), dict):
            return unwrap(obj[key])
    raise SystemExit("no tensors found; top-level keys: %s" % sorted(obj)[:20])


# torch storage class -> (numpy dtype used to hold the bytes, safetensors dtype)
STORAGES = {"BFloat16Storage": (np.uint16, "BF16"), "HalfStorage": (np.float16, "F16"),
            "FloatStorage": (np.float32, "F32"), "LongStorage": (np.int64, "I64")}
ST_OF = {np.dtype(np.float16): "F16", np.dtype(np.float32): "F32", np.dtype(np.int64): "I64"}


class Tensor:
    """A tensor read from a .pt file: numpy array of its raw elements plus its real dtype name."""

    def __init__(self, array, st_dtype):
        self.array, self.st_dtype = array, st_dtype

    @property
    def shape(self):
        return self.array.shape

    @property
    def dtype(self):
        return self.st_dtype

    def reshape(self, *shape):
        return Tensor(self.array.reshape(*shape), self.st_dtype)


def load_pt(path):
    """Reads a PyTorch zip checkpoint without torch. Only OrderedDict, tensor rebuilds and the storage
    types in STORAGES are allowed; anything else stops the load (like torch's weights_only=True)."""
    z = zipfile.ZipFile(path)
    pkl = [n for n in z.namelist() if n.endswith("/data.pkl")]
    if len(pkl) != 1:
        raise SystemExit("not a PyTorch zip checkpoint (no single data.pkl)")
    root = pkl[0][: -len("data.pkl")]
    order = z.read(root + "byteorder").decode().strip() if root + "byteorder" in z.namelist() else "little"
    if order != "little":
        raise SystemExit("big-endian checkpoint not supported")
    cache = {}

    def storage(kind, key, numel):
        if key not in cache:
            np_dtype, _ = STORAGES[kind]
            cache[key] = np.frombuffer(z.read(root + "data/" + key), dtype=np_dtype)
        return cache[key]

    def rebuild(st, offset, size, stride, *_):
        kind, arr = st
        np_dtype, st_dtype = STORAGES[kind]
        size, stride = tuple(size), tuple(stride)
        n = int(np.prod(size)) if size else 1
        if size and stride != tuple(int(np.prod(size[i + 1:])) for i in range(len(size))):
            item = arr.itemsize
            view = np.lib.stride_tricks.as_strided(arr[offset:], shape=size, strides=tuple(s * item for s in stride))
            return Tensor(np.ascontiguousarray(view), st_dtype)
        return Tensor(arr[offset:offset + n].reshape(size), st_dtype)

    class Restricted(pickle.Unpickler):
        def find_class(self, module, name):
            if (module, name) == ("collections", "OrderedDict"):
                return collections.OrderedDict
            if (module, name) == ("torch._utils", "_rebuild_tensor_v2"):
                return rebuild
            if module == "torch" and name in STORAGES:
                return name
            raise pickle.UnpicklingError("refusing %s.%s (only plain tensors are allowed)" % (module, name))

        def persistent_load(self, pid):
            if not (isinstance(pid, tuple) and pid[0] == "storage" and pid[1] in STORAGES):
                raise pickle.UnpicklingError("unexpected persistent id %r" % (pid[:2],))
            _, kind, key, _location, numel = pid
            return kind, storage(kind, key, numel)

    with z.open(pkl[0]) as f:
        return Restricted(f).load()


def save_safetensors(tensors, path, metadata):
    """Writes the safetensors format by hand (bf16 has no numpy dtype, so safetensors.numpy can't)."""
    header, offset, arrays = {"__metadata__": metadata}, 0, []
    for k in sorted(tensors):
        v = tensors[k]
        arr = np.ascontiguousarray(v.array if isinstance(v, Tensor) else v)
        st = v.st_dtype if isinstance(v, Tensor) else ST_OF[arr.dtype]
        header[k] = {"dtype": st, "shape": list(arr.shape), "data_offsets": [offset, offset + arr.nbytes]}
        offset += arr.nbytes
        arrays.append(arr)
    h = json.dumps(header, separators=(",", ":")).encode()
    h += b" " * (-len(h) % 8)
    with open(path, "wb") as f:
        f.write(len(h).to_bytes(8, "little"))
        f.write(h)
        for arr in arrays:
            f.write(arr.tobytes())


def to_wan(state):
    """rCM names and shapes -> Wan's original names and shapes. Works on torch or numpy arrays."""
    if any(k.startswith("net_ema.") for k in state):
        prefix = "net_ema."  # the EMA weights are the ones rCM's own loader keeps when both exist
    else:
        prefix = "net."
    out = {}
    for k, v in state.items():
        if not hasattr(v, "shape"):
            continue
        if k.split(".")[-1].startswith("accum_"):
            continue  # training counters (accum_iteration, ...), not weights
        if k.startswith("net.") or k.startswith("net_ema."):
            if not k.startswith(prefix):
                continue
            k = k[len(prefix):]
        elif k.startswith("net_fake_score.") or k.startswith("net_teacher."):
            continue  # training-only copies, if a file ever carries them
        if k == "patch_embedding.weight" and len(v.shape) == 2:
            dim, flat = v.shape
            cin = flat // (PATCH[0] * PATCH[1] * PATCH[2])
            if cin * PATCH[0] * PATCH[1] * PATCH[2] != flat:
                raise SystemExit("patch_embedding.weight has an unexpected shape %s" % (tuple(v.shape),))
            v = v.reshape(dim, cin, *PATCH)
        out[k] = v
    return out


def check(out, reference_shapes=None):
    """Sanity checks for Wan 2.1 1.3B; returns a list of problems (empty = fine)."""
    problems = []
    need = ["patch_embedding.weight", "patch_embedding.bias", "text_embedding.0.weight", "time_embedding.0.weight",
            "time_projection.1.weight", "head.head.weight", "head.modulation", "blocks.0.self_attn.q.weight",
            "blocks.0.cross_attn.k.weight", "blocks.0.ffn.0.weight", "blocks.0.modulation"]
    for k in need:
        if k not in out:
            problems.append("missing " + k)
    blocks = {int(k.split(".")[1]) for k in out if k.startswith("blocks.")}
    if blocks and blocks != set(range(max(blocks) + 1)):
        problems.append("blocks are not numbered 0..N")
    pe = out.get("patch_embedding.weight")
    if pe is not None and len(pe.shape) != 5:
        problems.append("patch_embedding.weight is not 5-D: %s" % (tuple(pe.shape),))
    if reference_shapes is not None:
        mine = {k: tuple(v.shape) for k, v in out.items()}
        for k in sorted(set(reference_shapes) - set(mine)):
            problems.append("missing (in reference): " + k)
        for k in sorted(set(mine) - set(reference_shapes)):
            problems.append("extra (not in reference): " + k)
        for k in sorted(set(mine) & set(reference_shapes)):
            if mine[k] != tuple(reference_shapes[k]):
                problems.append("shape %s: %s vs reference %s" % (k, mine[k], tuple(reference_shapes[k])))
    return problems


def reference_shapes(path):
    if path.endswith(".gguf"):
        import gguf  # GGUF stores dims innermost first
        return {t.name: tuple(int(d) for d in reversed(list(t.shape))) for t in gguf.GGUFReader(path).tensors}
    from safetensors import safe_open
    shapes = {}
    with safe_open(path, "np") as f:
        for k in f.keys():
            name = k
            for p in ("model.diffusion_model.", "diffusion_model."):
                if name.startswith(p):
                    name = name[len(p):]
            shapes[name] = tuple(f.get_slice(k).get_shape())
    return shapes


def main(argv):
    ap = argparse.ArgumentParser()
    ap.add_argument("src")
    ap.add_argument("dst")
    ap.add_argument("--reference")
    a = ap.parse_args(argv)

    try:  # plain tensors only; refuse anything that would need to run pickled code
        raw = load_pt(a.src)
    except pickle.UnpicklingError as e:
        raise SystemExit("could not load %s safely: %s" % (a.src, e))
    out = to_wan(unwrap(raw))
    problems = check(out, reference_shapes(a.reference) if a.reference else None)
    dtypes = sorted({str(v.dtype) for v in out.values()})
    print("%d tensors, %d blocks, dtypes %s" % (len(out), len({k.split('.')[1] for k in out if k.startswith('blocks.')}), dtypes))
    if problems:
        print("\n".join(problems))
        raise SystemExit("not written: %d problems" % len(problems))
    save_safetensors(out, a.dst, metadata={"source": "rCM Wan2.1 T2V 1.3B (worstcoder/rcm-Wan), converted for stable-diffusion.cpp"})
    print("wrote", a.dst)


if __name__ == "__main__":
    main(sys.argv[1:])
