#!/usr/bin/env python3
"""
Compiles ONNX parts for the Galaxy S25 NPU on Qualcomm AI Hub (precompiled_qnn_onnx, QAIRT 2.51) (the user's own account, token from
the QAI_HUB_API_TOKEN environment variable, never printed), downloads each compiled part (EPContext wrapper + QNN context binary),
then profiles it on a real S25 at AI Hub. Results go to <dir>/aihub.json; parts already done are
skipped, so the script can be re-run after a failure.

Usage: python aihub_compile.py --dir <dir with parts.json> [--device "Samsung Galaxy S25 (Family)"] [--only blocks0,...]
       [--submit-only]  (upload + queue, so the local part can be deleted; re-run without it to finish)
"""
import argparse, json, os, sys, time, traceback

from qai_hub.client import Client, ClientConfig
import qai_hub as hub


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", required=True)
    ap.add_argument("--device", default="Samsung Galaxy S25 (Family)")
    ap.add_argument("--only", default="")
    # qnn_context_binary is no longer offered; precompiled_qnn_onnx is an EPContext .onnx + context
    # binary, the format the app loads. QAIRT pinned to the phone runtime (2.51).
    ap.add_argument("--options", default="--target_runtime precompiled_qnn_onnx --qairt_version 2.51")
    ap.add_argument("--no-profile", action="store_true")
    # Upload and queue only (the local .onnx can be deleted afterwards); a later run without it
    # waits for the queued jobs, downloads and profiles them.
    ap.add_argument("--submit-only", action="store_true")
    a = ap.parse_args()

    token = os.environ.get("QAI_HUB_API_TOKEN")
    if not token: sys.exit("QAI_HUB_API_TOKEN is not set")
    c = Client(config=ClientConfig(api_token=token))
    dev = hub.Device(a.device)
    parts = json.load(open(os.path.join(a.dir, "parts.json")))
    res_path = os.path.join(a.dir, "aihub.json")
    res = json.load(open(res_path)) if os.path.exists(res_path) else {}
    only = set(x for x in a.only.split(",") if x)

    os.makedirs(os.path.join(a.dir, "npu"), exist_ok=True)

    def save(): json.dump(res, open(res_path, "w"), indent=1)

    for f in parts["files"]:
        name = f.rsplit(".", 1)[0]
        if only and name not in only: continue
        r = res.setdefault(name, {})
        if r.get("profile_ms") is not None or (a.no_profile and r.get("bin")) or (a.submit_only and r.get("compile_job") and "compile failed" not in r.get("error", "")): print(f"{name}: done"); continue
        try:
            if not r.get("bin"):
                t0 = time.time()
                if r.get("compile_job") and "compile failed" not in r.get("error", ""):
                    job = c.get_job(r["compile_job"])  # submitted earlier (--submit-only): wait for it
                else:
                    job = c.submit_compile_job(os.path.join(a.dir, f), device=dev, name=f"vidzy-{os.path.basename(a.dir)}-{name}", options=a.options)
                    r["compile_job"] = job.job_id; r.pop("error", None); save()
                    print(f"{name}: compile job {job.job_id}", flush=True)
                if a.submit_only: continue
                st = job.wait()
                r["compile_s"] = round(time.time() - t0)
                if not st.success:
                    r["error"] = f"compile failed: {st.message}"; save(); print(f"{name}: {r['error']}", flush=True); continue
                out = job.get_target_model().download(os.path.join(a.dir, "npu", name))
                out = str(out)
                size = sum(os.path.getsize(os.path.join(d, x)) for d, _, xs in os.walk(out) for x in xs) if os.path.isdir(out) else os.path.getsize(out)
                r["bin"] = out; r["bin_mb"] = round(size / 1e6, 1); r.pop("error", None); save()
                print(f"{name}: {r['bin_mb']} MB in {r['compile_s']} s", flush=True)
            if a.no_profile: continue
            job = c.submit_profile_job(c.get_job(r["compile_job"]).get_target_model(), device=dev, name=f"vidzy-{name}-profile")
            r["profile_job"] = job.job_id; save()
            st = job.wait()
            if not st.success:
                r["error"] = f"profile failed: {st.message}"; save(); print(f"{name}: {r['error']}", flush=True); continue
            p = job.download_profile()
            s = p.get("execution_summary", {})
            r["profile_ms"] = round(s.get("estimated_inference_time", 0) / 1000, 1)
            r["peak_mb"] = round(s.get("estimated_inference_peak_memory", 0) / 1e6, 1)
            r["first_load_ms"] = round(s.get("first_load_time", 0) / 1000, 1)
            r["warm_load_ms"] = round(s.get("warm_load_time", 0) / 1000, 1)
            r.pop("error", None); save()
            print(f"{name}: S25 {r['profile_ms']} ms, peak {r['peak_mb']} MB, load {r['first_load_ms']} ms", flush=True)
        except Exception as e:
            r["error"] = f"{type(e).__name__}: {e}"; save()
            print(f"{name}: {r['error']}", flush=True); traceback.print_exc()


if __name__ == "__main__":
    main()
