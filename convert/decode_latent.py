#!/usr/bin/env python3
"""Decodes a Wan latent saved on the phone (Reports > test mode > "save the latent") on a server.

The phone writes latents/<run id>.npy and <run id>.json into the report zip. This runs the same
decoder the phone used (taew2_1 or the Wan 2.1 VAE) through stable-diffusion.cpp at the app's
pinned commit, so a broken video can be split into "the model made a bad latent" and "the decoder
broke a good latent":

    python3 convert/decode_latent.py latents/<run>.npy --sd-cli /path/to/sd-cli \\
        --models /path/to/wan21-files --out decoded.webm [--compare good.npy]

--models is a folder with the files the app downloads (taew2_1.safetensors, wan_2.1_vae.safetensors);
the decoder is picked from <run>.json ("decoder": "tae" or "vae") unless --decoder is given.
--compare prints how far the latent is from another one (e.g. the same run made on the server).
Needs only numpy (for --compare and the latent summary).
"""
import argparse
import json
import os
import subprocess
import sys
import tempfile

DECODERS = {"tae": ("load_tae", "taew2_1.safetensors"), "vae": ("load_vae", "wan_2.1_vae.safetensors")}


def program(loader, decoder_path, latent_path, out_path, fps):
    # Same calls as the end of stable-diffusion.cpp's video_wan.dgl template.
    q = json.dumps  # DGL string literals use the same escapes as JSON for plain paths
    return f"""
fn main() {{
    vae = {loader}({q(decoder_path)}, family = "wan2")
    latent = tensor::load({q(latent_path)})
    frames = vae_decode(vae, dit_to_vae_latents(vae, latent))
    saved = video::save({q(out_path)}, {{frames = frames, fps_num = {fps}, fps_den = 1}})
    return {{saved = saved}}
}}
"""


def summary(name, a):
    import numpy as np
    finite = np.isfinite(a)
    print(f"{name}: shape {a.shape}, {a.dtype}, finite {finite.mean() * 100:.2f}%, "
          f"mean {a[finite].mean():.4f}, std {a[finite].std():.4f}, min {a[finite].min():.3f}, max {a[finite].max():.3f}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("latent")
    ap.add_argument("--sd-cli", required=True)
    ap.add_argument("--models", required=True)
    ap.add_argument("--out", required=True, help="video file (.webm, .avi) or image pattern")
    ap.add_argument("--decoder", choices=sorted(DECODERS))
    ap.add_argument("--fps", type=int, default=16)
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("--compare")
    a = ap.parse_args()

    meta_path = os.path.splitext(a.latent)[0] + ".json"
    meta = json.load(open(meta_path)) if os.path.isfile(meta_path) else {}
    if meta:
        print("run:", json.dumps(meta, ensure_ascii=False))
    decoder = a.decoder or meta.get("decoder") or "tae"
    loader, name = DECODERS[decoder]
    try:
        import numpy as np
        lat = np.load(a.latent)
        summary("latent", lat)
        if a.compare:
            ref = np.load(a.compare)
            summary("compare", ref)
            if ref.shape == lat.shape:
                d = np.abs(lat - ref)
                corr = np.corrcoef(lat.ravel(), ref.ravel())[0, 1]
                print(f"difference: mean {d.mean():.4f}, max {d.max():.4f}, correlation {corr:.4f}")
                # Where along the width the two differ most (a seam in the middle shows here).
                print("mean difference per latent column:", " ".join(f"{v:.2f}" for v in d.mean(axis=tuple(range(d.ndim - 1)))))
            else:
                print("shapes differ, no comparison")
    except ImportError:
        print("numpy not installed: no summary or comparison")

    with tempfile.NamedTemporaryFile("w", suffix=".dgl", delete=False) as f:
        f.write(program(loader, os.path.abspath(os.path.join(a.models, name)), os.path.abspath(a.latent),
                        os.path.abspath(a.out), a.fps))
        script = f.name
    try:
        r = subprocess.run([a.sd_cli, "-M", "dgl", "--script", script, "-t", str(a.threads)])
    finally:
        os.unlink(script)
    if r.returncode == 0:
        print("decoded with", name, "->", a.out)
    sys.exit(r.returncode)


if __name__ == "__main__":
    main()
