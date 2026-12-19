#!/usr/bin/env python3
"""
Reads the FastWan 2.2 TI2V 5B NPU pack (latentdivergence/fastwan22-ti2v-5b-i2v-npu-8elite-49f) and
writes what the app's runner (engine/FastWanEngine.kt) has to guess at run time:

  - every input and output of dit/p0, dit/c0..c9, text/umt5_te_c0..c3, tae/tae_enc, tae/tae_dec
    (name, shape, dtype), read from the ONNX graphs without loading the weights;
  - which DiT output feeds which input (the app's own rules, FastWanBind.plan, re-done here), with
    every input it can't place listed under "unresolved";
  - the first bytes of text/umt5_vocab.bin, so the vocabulary layout can be checked;
  - quantization (scale, offset) of uint16/uint8 DiT inputs and outputs, when QNN's
    `qnn-context-binary-utility` JSON for each dit/*/model.bin is given with --qnn-json.

Output: <pack>/fastwan_report.json (everything) and <pack>/fastwan_spec.json (only what the app reads:
"bind", "quant", "final"; add "image_range", "latent_mean", "latent_std" by hand if a test run needs
them). Copy fastwan_spec.json into the phone's pack folder next to the model files; with no spec file
the app guesses.

Usage:
  pip install onnx numpy
  python fastwan_inspect.py --pack <folder with dit/ text/ tae/>
  # optional, with QAIRT 2.51 on PATH, one JSON per part:
  #   qnn-context-binary-utility --context_binary <pack>/dit/c0/model.bin --json_file qnn/c0.json
  python fastwan_inspect.py --pack <folder> --qnn-json qnn/
"""
import argparse, json, os, re, struct, sys

import onnx
from onnx import TensorProto

PARTS = ["p0"] + [f"c{i}" for i in range(10)]
TOKENS, LATENT = 2925, 48 * 13 * 30 * 30
PATCH_DIM, HEAD_DIM = 192, 128
TEXT = 512 * 4096


def io_of(path):
    m = onnx.load(path, load_external_data=False)
    init = {i.name for i in m.graph.initializer}

    def one(v):
        t = v.type.tensor_type
        dims = [d.dim_value if d.HasField("dim_value") else (d.dim_param or -1) for d in t.shape.dim]
        return {"name": v.name, "shape": dims, "dtype": TensorProto.DataType.Name(t.elem_type)}

    ops = sorted({n.op_type for n in m.graph.node})
    ep = [{a.name: (a.s.decode(errors="replace") if a.type == onnx.AttributeProto.STRING else onnx.helper.get_attribute_value(a))
           for a in n.attribute if a.name != "ep_cache_context" or len(a.s) < 300}
          for n in m.graph.node if n.op_type == "EPContext"]
    return {"inputs": [one(v) for v in m.graph.input if v.name not in init],
            "outputs": [one(v) for v in m.graph.output], "ops": ops, "ep_context": ep}


def count(shape):
    n = 1
    for d in shape:
        n *= d if isinstance(d, int) and d > 0 else 1
    return n


def norm(n):
    s = n.lower().split(":")[0].replace(".", "_").replace("/", "_")
    for p in ("input_", "output_", "in_", "out_"):
        if s.startswith(p):
            s = s[len(p):]
    for x in ("_input", "_output", "_in", "_out", "_new", "_next"):
        if s.endswith(x):
            s = s[: -len(x)]
    return s


def role(i):
    """Same rules as FastWanBind.role: a value the app makes itself."""
    n, c, rank = i["name"].lower(), count(i["shape"]), len(i["shape"])
    if c == LATENT:
        if rank == 5:
            return "LATENT"
        if "patch" in n or (i["shape"] and i["shape"][-1] == PATCH_DIM):
            return "LATENT_PATCHES"
    if any(k in n for k in ("timestep", "time", "sigma")) or n == "t":
        if c in (1, 13, TOKENS):
            return "TIMESTEP"
        if c in (256, 512):
            return "TIME_SINUSOID"
    if (n == "tsin" or "sinus" in n or "t_sin" in n) and i["shape"] and i["shape"][-1] == 256 and c in (256, 512):
        return "TIME_SINUSOID"
    if any(k in n for k in ("context", "text", "encoder_hidden", "ctx", "prompt", "umt5", "t5")) and c == TEXT:
        return "TEXT"
    full, half = TOKENS * HEAD_DIM, TOKENS * HEAD_DIM // 2
    if "cos" in n:
        return {full: "ROPE_COS", half: "ROPE_COS_HALF"}.get(c)
    if "sin" in n and "sinus" not in n:
        return {full: "ROPE_SIN", half: "ROPE_SIN_HALF"}.get(c)
    return None


def plan(parts):
    """Same order of rules as FastWanBind.plan. Returns (bind, unresolved)."""
    avail, bind, unresolved = [], {}, []
    for p in PARTS:
        for i in parts[p]["inputs"]:
            key, c = f"{p}.{i['name']}", count(i["shape"])
            newest = list(reversed(avail))
            hit = next((a for a in newest if a[1] == i["name"]), None) \
                or next((a for a in newest if norm(a[1]) == norm(i["name"]) and a[2] == c), None)
            if hit:
                bind[key] = f"{hit[0]}.{hit[1]}"
                continue
            r = role(i)
            if r:
                bind[key] = f"role:{r}"
                continue
            same = [a for a in newest if a[2] == c]
            cands = [a for a in same if same and a[0] == same[0][0]]
            older = list({a[1]: a for a in same}.values())
            if len(cands) == 1:
                bind[key] = f"{cands[0][0]}.{cands[0][1]}"
            elif not cands and len(older) == 1:
                bind[key] = f"{older[0][0]}.{older[0][1]}"
            else:
                unresolved.append({"input": key, "shape": i["shape"], "candidates": [f"{a[0]}.{a[1]}" for a in same]})
        avail += [(p, o["name"], count(o["shape"])) for o in parts[p]["outputs"]]
    return bind, unresolved


def final_output(outputs):
    hit = [o for o in outputs if count(o["shape"]) == LATENT]
    five = next((o for o in hit if len(o["shape"]) == 5), None)
    if five:
        return five["name"]
    return next((o["name"] for o in hit if o["shape"] and o["shape"][-1] == PATCH_DIM), None)


def qnn_quant(js, part):
    """scale/offset per tensor name from qnn-context-binary-utility's JSON (QNN: real = (q + offset)·scale)."""
    out = {}

    def walk(x):
        if isinstance(x, dict):
            info = x.get("info", x)
            name, qp = info.get("name"), info.get("quantizeParams")
            so = (qp or {}).get("scaleOffset")
            if name and so and "scale" in so:
                out[f"{part}.{name}"] = {"scale": so["scale"], "offset": so.get("offset", 0)}
            for v in x.values():
                walk(v)
        elif isinstance(x, list):
            for v in x:
                walk(v)
    walk(js)
    return out


def vocab_head(path):
    b = open(path, "rb").read(256)
    size = os.path.getsize(path)
    head = {"size": size, "hex": b[:64].hex(), "int32_le": list(struct.unpack("<8i", b[:32]))}
    try:
        text = open(path, encoding="utf-8").read(400)
        head["looks_like_text"] = "\n" in text and "\x00" not in text
        head["first_lines"] = text.split("\n")[:6]
    except UnicodeDecodeError:
        head["looks_like_text"] = False
    return head


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--pack", required=True)
    ap.add_argument("--qnn-json", help="folder with <part>.json from qnn-context-binary-utility")
    a = ap.parse_args()
    pk = a.pack

    parts = {p: io_of(os.path.join(pk, "dit", p, "model.onnx")) for p in PARTS}
    report = {"dit": parts,
              "text": {f"c{c}": io_of(os.path.join(pk, "text", f"umt5_te_c{c}.onnx")) for c in range(4)},
              "tae": {n: io_of(os.path.join(pk, "tae", f"{n}.onnx")) for n in ("tae_enc", "tae_dec")}}
    for name in ("dit/shape.json", "text/umt5_te.json", "kind.txt"):
        f = os.path.join(pk, name)
        if os.path.exists(f):
            report[name] = open(f).read()
    report["vocab"] = vocab_head(os.path.join(pk, "text", "umt5_vocab.bin"))

    bind, unresolved = plan(parts)
    spec = {"bind": bind}
    fin = final_output(parts["c9"]["outputs"])
    if fin:
        spec["final"] = f"c9.{fin}"
    else:
        unresolved.append({"input": "c9 final output", "outputs": parts["c9"]["outputs"]})

    quant_needed = [f"{p}.{v['name']}" for p in PARTS for v in parts[p]["inputs"] + parts[p]["outputs"]
                    if v["dtype"] in ("UINT16", "UINT8", "INT16", "INT8")]
    if a.qnn_json:
        q = {}
        for p in PARTS:
            f = os.path.join(a.qnn_json, f"{p}.json")
            if os.path.exists(f):
                q.update(qnn_quant(json.load(open(f)), p))
        spec["quant"] = {k: v for k, v in q.items() if k in quant_needed}
    missing_q = [k for k in quant_needed if k not in spec.get("quant", {})]
    uint16 = [k for k in quant_needed if any(v["dtype"] == "UINT16" for p in PARTS
              for v in parts[p]["inputs"] if f"{p}.{v['name']}" == k)]

    report["unresolved"] = unresolved
    report["quant_missing"] = missing_q
    report["uint16_inputs"] = uint16
    json.dump(report, open(os.path.join(pk, "fastwan_report.json"), "w"), indent=1, ensure_ascii=False)
    json.dump(spec, open(os.path.join(pk, "fastwan_spec.json"), "w"), indent=1)

    print("DiT parts:", ", ".join(f"{p} ({len(parts[p]['inputs'])} in, {len(parts[p]['outputs'])} out)" for p in PARTS))
    print(f"bindings: {len(bind)}, unresolved: {len(unresolved)}, final: {spec.get('final')}")
    if unresolved:
        print("  fill these in fastwan_spec.json \"bind\" by hand:", *[u["input"] for u in unresolved], sep="\n   ")
    if missing_q:
        print(f"  {len(missing_q)} quantized tensors without scale/offset: run with --qnn-json (see the top of this file)")
    if uint16:
        print(f"  {len(uint16)} DiT inputs are uint16: ONNX Runtime for Java can't make such tensors; the app"
              " stops with a Hebrew message. Needs a wrapper with int16/float inputs.")
    print(f"vocab: {report['vocab']['size']} bytes, text={report['vocab']['looks_like_text']}, "
          f"first int32s {report['vocab']['int32_le'][:3]}")
    return 1 if unresolved or uint16 else 0


if __name__ == "__main__":
    sys.exit(main())
