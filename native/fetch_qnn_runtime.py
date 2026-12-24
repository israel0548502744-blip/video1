#!/usr/bin/env python3
"""Fetches the QAIRT 2.49 QNN runtime files that Neodragon's binaries were compiled with.

The app ships the 2.51 runtime (qnn-runtime AAR, needed by FastWan). Neodragon's context binaries
(huggingface.co/AbrahamPJ/neodragon-npu-s25u) were compiled with QAIRT 2.49.0.260730, and the
reference app runs them on the matching runtime. These four files are bundled as APK assets and
opened by path for Neodragon only (engine/QnnRuntime.kt):

  lib/aarch64-android/libQnnHtp.so          the HTP backend
  lib/aarch64-android/libQnnSystem.so       context-binary metadata
  lib/aarch64-android/libQnnHtpV79Stub.so   the CPU side of the DSP call
  lib/hexagon-v79/unsigned/libQnnHtpV79Skel.so   the DSP side (found through ADSP_LIBRARY_PATH)

Source: the same public QAIRT Community zip fetch_qnn_headers.py reads, again through HTTP Range
requests (only these entries, ~20 MB, never the whole zip). Writes
<dest>/qnn_runtime/<version>/ plus manifest.txt ("sha256 size name" per file); the app checks its
copy against that manifest. Never fails the build: without the files the app uses 2.51 for
Neodragon too and says so in the log.
"""
import hashlib, io, os, sys, zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from fetch_qnn_headers import HttpRange, URL, VERSION  # noqa: E402

HERE = Path(__file__).resolve().parent
DEST = Path(sys.argv[1]) if len(sys.argv) > 1 else HERE.parent / "android/app/src/main/cpp/third_party/qnn_runtime_assets"
OUT = DEST / "qnn_runtime" / VERSION
WANT = {
    "libQnnHtp.so": "/lib/aarch64-android/libQnnHtp.so",
    "libQnnSystem.so": "/lib/aarch64-android/libQnnSystem.so",
    "libQnnHtpV79Stub.so": "/lib/aarch64-android/libQnnHtpV79Stub.so",
    "libQnnHtpV79Skel.so": "/lib/hexagon-v79/unsigned/libQnnHtpV79Skel.so",
}


def from_sdk(root: Path):
    out = {}
    for name, suffix in WANT.items():
        f = root / suffix.lstrip("/")
        if not f.exists(): return None
        out[name] = f.read_bytes()
    return out


def from_zip():
    print(f"reading the QNN {VERSION} runtime out of QAIRT (Range requests)")
    raw = HttpRange(URL)
    out = {}
    with zipfile.ZipFile(io.BufferedReader(raw, buffer_size=1 << 20)) as z:
        names = z.namelist()
        for name, suffix in WANT.items():
            hits = [n for n in names if n.endswith(suffix)]
            if len(hits) != 1: raise IOError(f"{suffix}: {len(hits)} entries in the zip")
            out[name] = z.read(hits[0])
    return out


def main():
    manifest = OUT / "manifest.txt"
    if manifest.exists() and all((OUT / n).exists() for n in WANT):
        return
    try:
        sdk = os.environ.get("QNN_SDK_ROOT")
        files = (from_sdk(Path(sdk)) if sdk else None) or from_zip()
        OUT.mkdir(parents=True, exist_ok=True)
        lines = [f"# QAIRT {VERSION} QNN runtime for Neodragon (native/fetch_qnn_runtime.py)"]
        for name, data in files.items():
            (OUT / name).write_bytes(data)
            sha = hashlib.sha256(data).hexdigest()
            lines.append(f"{sha} {len(data)} {name}")
            print(f"  {name}: {len(data)} bytes, sha256 {sha}")
        manifest.write_text("\n".join(lines) + "\n")   # last: its presence means the folder is complete
        print(f"QNN {VERSION} runtime ready in {OUT}")
    except Exception as e:  # never break the app build over the optional runtime
        print(f"warning: QNN {VERSION} runtime not fetched ({e}); Neodragon will use the app's own runtime",
              file=sys.stderr)


if __name__ == "__main__":
    main()
