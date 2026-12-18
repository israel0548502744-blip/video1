#!/usr/bin/env python3
"""Turn an rCM-distilled Wan 2.1 T2V checkpoint into a safetensors file that stable-diffusion.cpp reads.

rCM (NVlabs/rcm) saves its student network as a PyTorch file whose keys start with "net." and whose
patch embedding is a Linear layer ([dim, 16*1*2*2]) instead of Wan's Conv3d ([dim, 16, 1, 2, 2]).
The flattening order is the same ("(c kt kh kw)", rcm/networks/wan2pt1.py), so a reshape is enough.
Every other key already has Wan's original name (blocks.N.self_attn.q.weight, head.head.weight, ...).

Usage (needs torch and safetensors):
  python3 -I tools/rcm/convert_rcm.py rCM_Wan2.1_T2V_1.3B_480p.pt wan21_rcm_1.3b.safetensors \
      [--reference wan2.1_t2v_1.3B_fp16.safetensors]
then
  sd-cli -M convert --diffusion-model wan21_rcm_1.3b.safetensors --type q8_0 -o Wan2.1-T2V-1.3B-rCM-Q8_0.gguf

--reference (Comfy-Org's Wan 2.1 T2V 1.3B safetensors) makes the script check that the converted file
has exactly the same tensor names and shapes as the base model stable-diffusion.cpp already runs.
"""
import argparse
import sys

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

    import torch
    from safetensors.torch import save_file

    try:  # plain tensors only; refuse anything that would need to run pickled code
        raw = torch.load(a.src, map_location="cpu", weights_only=True, mmap=True)
    except Exception as e:
        raise SystemExit("could not load %s with weights_only=True: %s" % (a.src, e))
    out = to_wan(unwrap(raw))
    out = {k: v.contiguous() for k, v in out.items()}
    problems = check(out, reference_shapes(a.reference) if a.reference else None)
    dtypes = sorted({str(v.dtype) for v in out.values()})
    print("%d tensors, %d blocks, dtypes %s" % (len(out), len({k.split('.')[1] for k in out if k.startswith('blocks.')}), dtypes))
    if problems:
        print("\n".join(problems))
        raise SystemExit("not written: %d problems" % len(problems))
    save_file(out, a.dst, metadata={"source": "rCM Wan2.1 T2V 1.3B (worstcoder/rcm-Wan), converted for stable-diffusion.cpp"})
    print("wrote", a.dst)


if __name__ == "__main__":
    main(sys.argv[1:])
