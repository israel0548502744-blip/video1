#!/usr/bin/env python3
"""Makes ltx_latent_stats.json: LTX-Video's 128 per-channel latent means and stds.

They sit in the VAE's safetensors file as per_channel_statistics.mean-of-means and .std-of-means.
Only the header and those two small tensors are read, over HTTP ranges, so the big file is not
downloaded. Works on a local file too.

  python3 latent_stats.py <url or path of a .safetensors with the LTX-Video 0.9.5+ VAE> > \
      ../../android/app/src/main/assets/ltx/ltx_latent_stats.json

Sources: ltxv_0.9.5_vae_fp16.safetensors in calcuis/ltxv-gguf, or (full precision, better)
ltxv-2b-0.9.8-distilled.safetensors in Lightricks/LTX-Video.
"""
import json, struct, sys, urllib.request


def reader(src):
    if src.startswith("http"):
        def read(a, n):
            r = urllib.request.Request(src, headers={"Range": f"bytes={a}-{a + n - 1}"})
            with urllib.request.urlopen(r, timeout=60) as f:
                if f.status != 206:
                    sys.exit("the server ignored the byte range")
                return f.read()
    else:
        def read(a, n):
            with open(src, "rb") as f:
                f.seek(a)
                return f.read(n)
    return read


def floats(raw, dtype):
    if dtype == "F32":
        return list(struct.unpack(f"<{len(raw) // 4}f", raw))
    if dtype == "F16":
        return list(struct.unpack(f"<{len(raw) // 2}e", raw))
    if dtype == "BF16":
        return [struct.unpack("<f", b"\0\0" + raw[i:i + 2])[0] for i in range(0, len(raw), 2)]
    sys.exit(f"unsupported dtype {dtype}")


def main(src):
    read = reader(src)
    n = struct.unpack("<Q", read(0, 8))[0]
    head = json.loads(read(8, n))
    out = {"source": src.rsplit("/", 1)[-1]}
    for key, want in (("mean", "mean-of-means"), ("std", "std-of-means")):
        hit = [k for k in head if k.endswith("per_channel_statistics." + want)]
        if len(hit) != 1:
            sys.exit(f"expected one {want}, found {hit}")
        a, b = head[hit[0]]["data_offsets"]
        v = floats(read(8 + n + a, b - a), head[hit[0]]["dtype"])
        if len(v) != 128 or (key == "std" and min(v) <= 0):
            sys.exit(f"{want}: {len(v)} values, min {min(v)}")
        out[key] = [float(f"{x:.8g}") for x in v]
    json.dump(out, sys.stdout)
    print()


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
