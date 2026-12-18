#!/usr/bin/env python3
"""Fetches the QNN SDK headers (include/QNN) that vidzy_qnn.cpp compiles against.

The headers are needed at build time only and are not committed (Qualcomm's license). Sources,
first that works:
  1. $QNN_SDK_ROOT/include/QNN   a QAIRT SDK already installed on the build machine.
  2. The public QAIRT "Community" zip on Qualcomm's software center. Only the zip's central
     directory and the header entries are read (HTTP Range requests, a few MB), never the whole
     ~1.5 GB zip. Each header is checked against qnn_headers_<version>.sha256 next to this script.

Never fails the build: on any error it prints a warning and exits 0. CMake then skips the
NPU runner and the app tells the user Neodragon can't run on this build.
"""
import hashlib, io, os, shutil, sys, urllib.request, zipfile
from pathlib import Path

VERSION = os.environ.get("QAIRT_VERSION", "2.49.0.260730")
URL = ("https://softwarecenter.qualcomm.com/api/download/software/sdks/"
       f"Qualcomm_AI_Runtime_Community/All/{VERSION}/v{VERSION}.zip")
HERE = Path(__file__).resolve().parent
DEST = Path(sys.argv[1]) if len(sys.argv) > 1 else HERE.parent / "android/app/src/main/cpp/third_party/qnn/include"
MARK = DEST / ".vidzy_qnn_headers"


class HttpRange(io.RawIOBase):
    """A read-only, seekable view of a remote file through HTTP Range requests."""

    def __init__(self, url):
        self.url, self.pos = url, 0
        # A one-byte Range GET: proves Range works and gives the size in Content-Range ("bytes 0-0/N").
        req = urllib.request.Request(url, headers={"User-Agent": "vidzy-build", "Range": "bytes=0-0"})
        with urllib.request.urlopen(req, timeout=60) as r:
            if r.status != 206:
                raise IOError(f"server does not take Range requests (HTTP {r.status})")
            self.size = int(r.headers["Content-Range"].rsplit("/", 1)[1])

    def readable(self): return True
    def seekable(self): return True
    def tell(self): return self.pos

    def seek(self, off, whence=0):
        self.pos = {0: off, 1: self.pos + off, 2: self.size + off}[whence]
        return self.pos

    def readinto(self, b):
        n = min(len(b), self.size - self.pos)
        if n <= 0: return 0
        req = urllib.request.Request(self.url, headers={"User-Agent": "vidzy-build",
                                                        "Range": f"bytes={self.pos}-{self.pos + n - 1}"})
        with urllib.request.urlopen(req, timeout=120) as r:
            if r.status != 206: raise IOError(f"expected 206, got {r.status}")
            data = r.read()
        b[:len(data)] = data
        self.pos += len(data)
        return len(data)


def pinned():
    f = HERE / f"qnn_headers_{VERSION}.sha256"
    if not f.exists(): return None
    out = {}
    for line in f.read_text().splitlines():
        if line.strip():
            h, p = line.split(None, 1)
            out[p.strip()] = h
    return out


def from_sdk(root: Path):
    src = root / "include" / "QNN"
    if not (src / "QnnInterface.h").exists(): return False
    if DEST.exists(): shutil.rmtree(DEST)
    shutil.copytree(src, DEST / "QNN")
    MARK.write_text(f"sdk {root}\n")
    print(f"QNN headers copied from {src}")
    return True


def from_zip():
    want = pinned()
    print(f"reading the QNN headers out of QAIRT {VERSION} (Range requests)")
    raw = HttpRange(URL)
    with zipfile.ZipFile(io.BufferedReader(raw, buffer_size=1 << 20)) as z:
        names = [n for n in z.namelist() if "/include/QNN/" in n and not n.endswith("/")]
        if not any(n.endswith("/include/QNN/QnnInterface.h") for n in names):
            raise IOError("the zip has no include/QNN/QnnInterface.h")
        tmp = DEST.with_name(DEST.name + ".tmp")
        if tmp.exists(): shutil.rmtree(tmp)
        for n in names:
            rel = n[n.index("include/QNN/"):]          # include/QNN/...
            data = z.read(n)
            if want is not None:
                if rel not in want: raise IOError(f"{rel} is not in the pinned list")
                if hashlib.sha256(data).hexdigest() != want[rel]: raise IOError(f"{rel}: SHA-256 mismatch")
            out = tmp / rel[len("include/"):]
            out.parent.mkdir(parents=True, exist_ok=True)
            out.write_bytes(data)
        if want is not None and len(names) != len(want):
            raise IOError(f"expected {len(want)} headers, the zip has {len(names)}")
    if DEST.exists(): shutil.rmtree(DEST)
    tmp.rename(DEST)
    MARK.write_text(f"qairt {VERSION}\n")
    print(f"{len(names)} QNN headers ready in {DEST}")


def main():
    if MARK.exists() and (DEST / "QNN/QnnInterface.h").exists():
        return
    DEST.parent.mkdir(parents=True, exist_ok=True)
    sdk = os.environ.get("QNN_SDK_ROOT")
    if sdk and from_sdk(Path(sdk)): return
    try:
        from_zip()
    except Exception as e:  # never break the app build over the optional NPU runner
        print(f"warning: QNN headers not fetched ({e}); Neodragon's NPU runner will not be built",
              file=sys.stderr)


if __name__ == "__main__":
    main()
