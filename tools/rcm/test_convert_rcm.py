"""Tests for convert_rcm.to_wan and check, with numpy arrays (no torch needed): python3 -I test_convert_rcm.py"""
import importlib.util, os
import numpy as np

spec = importlib.util.spec_from_file_location("c", os.path.join(os.path.dirname(os.path.abspath(__file__)), "convert_rcm.py"))
c = importlib.util.module_from_spec(spec); spec.loader.exec_module(c)

def fake(prefix="net.", blocks=2, dim=8):
    z = lambda *s: np.zeros(s, np.float32)
    d = {"patch_embedding.weight": np.arange(dim * 64, dtype=np.float32).reshape(dim, 64), "patch_embedding.bias": z(dim),
         "text_embedding.0.weight": z(dim, 4096), "time_embedding.0.weight": z(dim, 256), "time_projection.1.weight": z(dim * 6, dim),
         "head.head.weight": z(64, dim), "head.modulation": z(1, 2, dim)}
    for i in range(blocks):
        for k in ("self_attn.q.weight", "cross_attn.k.weight", "ffn.0.weight"):
            d["blocks.%d.%s" % (i, k)] = z(dim, dim)
        d["blocks.%d.modulation" % i] = z(1, 6, dim)
    return {prefix + k: v for k, v in d.items()}

out = c.to_wan(fake())
assert "patch_embedding.weight" in out and not any(k.startswith("net.") for k in out)
pe = out["patch_embedding.weight"]
assert pe.shape == (8, 16, 1, 2, 2), pe.shape
# same flattening as Conv3d weight [out, c, kt, kh, kw]: element (o, c, 0, h, w) = o*64 + c*4 + h*2 + w
assert pe[3, 5, 0, 1, 0] == 3 * 64 + 5 * 4 + 1 * 2 + 0
assert c.check(out) == [], c.check(out)

both = fake("net."); both.update(fake("net_ema.")); both["net_ema.head.modulation"] = np.ones((1, 2, 8), np.float32)
out = c.to_wan(both)
assert out["head.modulation"].sum() == 16  # EMA weights win when both are present

assert c.to_wan(fake(""))["patch_embedding.weight"].shape == (8, 16, 1, 2, 2)  # no prefix at all
assert c.unwrap({"state_dict": fake()}) is not None

ref = {k: v.shape for k, v in c.to_wan(fake()).items()}
bad = c.to_wan(fake(blocks=3))
assert any(p.startswith("extra") for p in c.check(bad, ref))
missing = c.to_wan(fake()); del missing["head.head.weight"]
assert "missing head.head.weight" in c.check(missing)
# --- load_pt: a hand-made PyTorch zip checkpoint (no torch needed), and the restricted unpickler ---
import json, pickle, struct, tempfile, zipfile

def u(t): b = t.encode(); return b"X" + struct.pack("<I", len(b)) + b
def i(n): return b"J" + struct.pack("<i", n)
def g(mod, name): return b"c" + mod.encode() + b"\n" + name.encode() + b"\n"
def tup(*items): return b"(" + b"".join(items) + b"t"
def tensor(kind, key, numel, offset, size, stride):
    st = tup(u("storage"), g("torch", kind), u(key), u("cpu"), i(numel)) + b"Q"
    return g("torch._utils", "_rebuild_tensor_v2") + tup(st, i(offset), tup(*map(i, size)), tup(*map(i, stride)), b"\x89", g("collections", "OrderedDict") + b")R") + b"R"

def checkpoint(path, pkl, data):
    with zipfile.ZipFile(path, "w", zipfile.ZIP_STORED) as z:
        z.writestr("ck/data.pkl", pkl); z.writestr("ck/byteorder", "little")
        for k, v in data.items(): z.writestr("ck/data/" + k, v)

pe = np.arange(2 * 64, dtype=np.uint16)              # bf16 bits, 2 x 64 (rCM's Linear patch embedding)
mod = np.arange(6, dtype=np.uint16)                  # stored [3, 2], read transposed as [2, 3]
pkl = (b"\x80\x02" + g("collections", "OrderedDict") + b")R(" +
       u("net.patch_embedding.weight") + tensor("BFloat16Storage", "0", 128, 0, (2, 64), (64, 1)) +
       u("net.head.modulation") + tensor("BFloat16Storage", "1", 6, 0, (2, 3), (1, 2)) +
       u("net.accum_iteration") + tensor("LongStorage", "2", 1, 0, (), ()) + b"u.")
with tempfile.TemporaryDirectory() as d:
    src = os.path.join(d, "ck.pt")
    checkpoint(src, pkl, {"0": pe.tobytes(), "1": mod.tobytes(), "2": np.int64(7).tobytes()})
    st = c.load_pt(src)
    assert st["net.patch_embedding.weight"].shape == (2, 64) and st["net.patch_embedding.weight"].dtype == "BF16"
    assert st["net.head.modulation"].array.tolist() == [[0, 2, 4], [1, 3, 5]]  # strides honoured
    out = c.to_wan(st)
    assert sorted(out) == ["head.modulation", "patch_embedding.weight"], sorted(out)  # counters dropped
    assert out["patch_embedding.weight"].shape == (2, 16, 1, 2, 2)
    dst = os.path.join(d, "out.safetensors")
    c.save_safetensors(out, dst, {"source": "test"})
    raw = open(dst, "rb").read()
    n = struct.unpack("<Q", raw[:8])[0]; hdr = json.loads(raw[8:8 + n]); body = raw[8 + n:]
    assert n % 8 == 0 and hdr["__metadata__"] == {"source": "test"}
    e = hdr["patch_embedding.weight"]
    assert e["dtype"] == "BF16" and e["shape"] == [2, 16, 1, 2, 2]
    a, b = e["data_offsets"]
    assert np.frombuffer(body[a:b], np.uint16).tolist() == pe.tolist()  # bytes unchanged, only the shape moved

    evil = os.path.join(d, "evil.pt")
    checkpoint(evil, b"\x80\x02" + g("os", "system") + tup(u("true")) + b"R.", {})
    try:
        c.load_pt(evil); raise AssertionError("os.system was not refused")
    except pickle.UnpicklingError:
        pass
print("ok")
