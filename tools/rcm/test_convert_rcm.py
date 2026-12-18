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
print("ok")
