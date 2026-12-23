#!/usr/bin/env python3
"""After a CI run: how many tests ran, what failed, and small copies of the screenshots in the log.

The log can be read where the artifact download is blocked. Usage: report.py android/app/build
Get the pictures back from a saved log: report.py --extract job.log outdir
"""
import base64, glob, os, re, sys
import xml.etree.ElementTree as ET

WIDTH, LINE = 420, 4000


def tests(build):
    ran = failed = skipped = 0
    for f in sorted(glob.glob(f"{build}/test-results/testDebugUnitTest/*.xml")):
        s = ET.parse(f).getroot()
        ran += int(s.get("tests")); skipped += int(s.get("skipped"))
        failed += int(s.get("failures")) + int(s.get("errors"))
        for c in s.iter("testcase"):
            for bad in list(c.findall("failure")) + list(c.findall("error")):
                print(f"FAILED {c.get('classname')}.{c.get('name')}\n" + "\n".join((bad.text or "").splitlines()[:12]))
    print(f"TESTS ran={ran} failed={failed} skipped={skipped}")


def shots(build):
    import io
    from PIL import Image
    for f in sorted(glob.glob(f"{build}/screenshots/*.png")):
        im = Image.open(f).convert("L")  # the design is black and white
        im = im.resize((WIDTH, round(im.height * WIDTH / im.width)), Image.LANCZOS)
        b = io.BytesIO(); im.save(b, "JPEG", quality=60)
        t = base64.b64encode(b.getvalue()).decode()
        for i in range(0, len(t), LINE):
            print(f"SHOT {os.path.basename(f)[:-4]} {t[i:i + LINE]}")


def extract(log, out):
    parts = {}
    for m in re.finditer(r"SHOT ([\w-]+) ([A-Za-z0-9+/=]+)", open(log, encoding="utf-8").read()):
        parts.setdefault(m[1], []).append(m[2])
    os.makedirs(out, exist_ok=True)
    for n, p in parts.items():
        open(f"{out}/{n}.jpg", "wb").write(base64.b64decode("".join(p)))
    print(len(parts), "pictures")


if __name__ == "__main__":
    if sys.argv[1] == "--extract": extract(sys.argv[2], sys.argv[3])
    else: tests(sys.argv[1]); shots(sys.argv[1])
