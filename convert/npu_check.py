#!/usr/bin/env python3
"""
Runs the compiled parts as a chain on a real Galaxy S25 at Qualcomm AI Hub (inference jobs) and
compares them with the same chain in onnxruntime on the CPU (fp32), to see what the NPU's fp16 does
to the numbers. Each part gets the device output of the part before it (the real chain), and each
part is also compared on the CPU's input (its own error, without the error carried in).

Needs <dir>/parts.json, <dir>/aihub.json (compile_job per part, from aihub_compile.py), the .onnx
parts and rope.npz. Inputs are the same seeded random inputs wan_export.py checks with.
Results: <dir>/npu_check.json.

Usage: python npu_check.py --dir <dir> [--device "Samsung Galaxy S25 (Family)"]
"""
import argparse, json, os, sys, time

import numpy as np
import onnxruntime as ort
import qai_hub as hub
import torch
from qai_hub.client import Client, ClientConfig

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from wan_export import unpatchify


def stats(out, ref):
    out = out.astype(np.float64); ref = ref.astype(np.float64)
    snr = 10 * np.log10((ref ** 2).mean() / max(((out - ref) ** 2).mean(), 1e-30))
    cos = float((out * ref).sum() / np.sqrt((out ** 2).sum() * (ref ** 2).sum()))
    return {"snr_db": round(float(snr), 1), "cosine": round(cos, 6), "max_abs": float(np.abs(out - ref).max()),
            "finite": bool(np.isfinite(out).all())}


def by_shape(dev_out, ref):
    """AI Hub renames outputs; the parts' outputs all have different shapes, so match on shape."""
    arrs = [np.asarray(v[0]) for v in dev_out.values()]
    out = []
    for r in ref:
        m = [x for x in arrs if tuple(x.shape) == tuple(r.shape)]
        if len(m) != 1: raise RuntimeError(f"cannot match output {r.shape} among {[x.shape for x in arrs]} ({list(dev_out)})")
        out.append(m[0])
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", required=True)
    ap.add_argument("--device", default="Samsung Galaxy S25 (Family)")
    a = ap.parse_args()
    parts = json.load(open(os.path.join(a.dir, "parts.json")))
    jobs = json.load(open(os.path.join(a.dir, "aihub.json")))
    c = Client(config=ClientConfig(api_token=os.environ["QAI_HUB_API_TOKEN"]))
    dev = hub.Device(a.device)
    rope = np.load(os.path.join(a.dir, "rope.npz"))
    C, lf, lh, lw = parts["shape"]["latents"][1:]
    tdim = parts["shape"]["text"][2]

    g = torch.Generator().manual_seed(0)  # same inputs as wan_export.py --check
    lat = torch.randn(1, C, lf, lh, lw, generator=g).numpy()
    text = (torch.randn(1, 512, tdim, generator=g) * 0.1).numpy()
    ts = np.array([500.0], dtype=np.float32)

    so = ort.SessionOptions(); so.intra_op_num_threads = os.cpu_count()
    cpu = lambda f, feeds: ort.InferenceSession(os.path.join(a.dir, f), so, providers=["CPUExecutionProvider"]).run(None, feeds)

    def npu(name, feeds):
        model = c.get_job(jobs[name]["compile_job"]).get_target_model()
        job = c.submit_inference_job(model, device=dev, inputs={k: [v] for k, v in feeds.items()}, name=f"vidzy-check-{name}")
        st = job.wait()
        if not st.success: raise RuntimeError(f"{name}: {st.message}")
        out = job.download_output_data()
        return out, job.job_id

    res = {"parts": {}}
    path = os.path.join(a.dir, "npu_check.json")
    t0 = time.time()
    # pre
    feeds = {"latents": lat, "timestep": ts, "text": text}
    ref = cpu("pre.onnx", feeds)
    dv, jid = npu("pre", feeds)
    dv = by_shape(dv, ref)
    res["parts"]["pre"] = {"job": jid, **{n: stats(d, r) for n, d, r in zip(["tokens", "ctx", "tproj", "temb"], dv, ref)}}
    print("pre", res["parts"]["pre"], flush=True)
    c_tok, c_ctx, c_tp, c_temb = ref
    d_tok, d_ctx, d_tp, d_temb = dv
    nblk = len(parts["chunks"])
    for i in range(nblk):
        n = f"blocks{i}"
        rf = {"rope_cos": rope["cos"], "rope_sin": rope["sin"]}
        c_next = cpu(n + ".onnx", {"tokens": c_tok, "ctx": c_ctx, "tproj": c_tp, **rf})[0]
        d_next, jid = npu(n, {"tokens": d_tok, "ctx": d_ctx, "tproj": d_tp, **rf})
        d_next = by_shape(d_next, [c_next])[0]
        own = cpu(n + ".onnx", {"tokens": d_tok, "ctx": d_ctx, "tproj": d_tp, **rf})[0]
        res["parts"][n] = {"job": jid, "chain": stats(d_next, c_next), "own": stats(d_next, own)}
        print(n, res["parts"][n], flush=True)
        c_tok, d_tok = c_next, d_next
        json.dump(res, open(path, "w"), indent=1)
    c_out = cpu("post.onnx", {"tokens": c_tok, "temb": c_temb})[0]
    d_out, jid = npu("post", {"tokens": d_tok, "temb": d_temb})
    grid, patch = parts["shape"]["grid"], parts["shape"]["patch"]
    d_out = by_shape(d_out, [c_out])[0]
    res["parts"]["post"] = {"job": jid, "chain": stats(d_out, c_out)}
    res["end_to_end"] = stats(unpatchify(d_out, grid, patch), unpatchify(c_out, grid, patch))
    res["minutes"] = round((time.time() - t0) / 60, 1)
    print("end to end (S25 NPU chain vs CPU fp32 chain):", res["end_to_end"], flush=True)
    json.dump(res, open(path, "w"), indent=1)


if __name__ == "__main__":
    main()
