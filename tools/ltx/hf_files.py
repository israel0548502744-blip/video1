#!/usr/bin/env python3
"""Prints the `files = listOf(...)` lines of engine/NewModels.kt from the Hugging Face API.

Sizes and SHA-256 come from the repo itself, pinned to one commit, so nothing is typed by hand.
Small text files outside Git LFS have no SHA-256 there; they are downloaded and hashed here.
Needs huggingface.co. Usage: python3 hf_files.py ltx | ltx5s | edit
"""
import hashlib, json, sys, urllib.parse, urllib.request

HF = "https://huggingface.co"
CHUNKS = [f"ltxv_chunk{i}.bin" for i in range(4)]
SETS = {
    "ltx": [("timmyboy26/LTX-Video-2B-0.9.8-distilled-QNN", ["v79/" + f for f in CHUNKS + ["ltxv_vae_768x512x25.bin", "ltxv_vae_enc_768x512.bin"]] + ["LICENSE.txt", "QNN_NOTICE.txt"]),
            ("calcuis/ltxv-gguf", ["t5xxl_fp16-q4_0.gguf"])],
    "ltx5s": [("timmyboy26/LTX-Video-2B-0.9.8-distilled-QNN", ["v79/512x320x121/" + f for f in CHUNKS + ["ltxv_vae_512x320x25.bin", "ltxv_vae_enc_512x320.bin"]] + ["LICENSE.txt", "QNN_NOTICE.txt"]),
              ("calcuis/ltxv-gguf", ["t5xxl_fp16-q4_0.gguf"])],
    "edit": [("latentdivergence/instruct-pix2pix-npu-8elite", ["unet/model.onnx", "unet/model.bin", "vae_encoder_npu/model.onnx",
              "vae_encoder_npu/model.bin", "vae_decoder_npu/model.onnx", "vae_decoder_npu/model.bin", "text_encoder/model.onnx",
              "tokenizer/vocab.json", "tokenizer/merges.txt", "LICENSE.txt"])],
}


def get(url):
    with urllib.request.urlopen(url, timeout=60) as r:
        return r.read()


def lines(repo, names, base=HF):
    sha = json.loads(get(f"{base}/api/models/{repo}"))["sha"]
    tree = {}
    for d in sorted({n.rpartition("/")[0] for n in names}):
        for e in json.loads(get(f"{base}/api/models/{repo}/tree/{sha}/{urllib.parse.quote(d)}")):
            tree[e["path"]] = e
    missing = [n for n in names if n not in tree]
    if missing:
        near = sorted(p for p in tree if tree[p]["type"] == "file")
        sys.exit(f"{repo}@{sha}: missing {missing}\nthe repo has: {near}")
    out = []
    for n in names:
        url = f"{base}/{repo}/resolve/{sha}/{urllib.parse.quote(n)}"
        e = tree[n]
        h = (e.get("lfs") or {}).get("oid") or hashlib.sha256(get(url)).hexdigest()
        out.append(f'            RemoteFile("{n}", "{url}",\n                {e["size"]:_}, "{h}"),')
    return out


if __name__ == "__main__":
    if len(sys.argv) < 2 or sys.argv[1] not in SETS:
        sys.exit(__doc__)
    print("        files = listOf(")
    for repo, names in SETS[sys.argv[1]]:
        print("\n".join(lines(repo, names)))
    print("        ),")
