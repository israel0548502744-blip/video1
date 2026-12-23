#!/usr/bin/env python3
"""Writes a tiny T5 encoder with random weights as GGUF (Hugging Face tensor names) and, with the
same weights, runs T5's encoder in numpy, to compare with vidzy_t5.cpp. Needs: pip install gguf numpy
Usage: make_tiny_t5.py tiny.gguf ref.f32 <token ids...>   (ids as the bridge printed them)"""
import sys
import numpy as np
import gguf

D, HEADS, FF, L, V = 128, 2, 256, 2, 32128


def weights():
    r = np.random.default_rng(1)
    n = lambda *s, k=0.05: (r.standard_normal(s) * k).astype(np.float32)
    w = {"shared.weight": n(V, D, k=1.0), "encoder.final_layer_norm.weight": 1 + n(D),
         "encoder.block.0.layer.0.SelfAttention.relative_attention_bias.weight": n(32, HEADS, k=1.0)}
    for i in range(L):
        a, f = f"encoder.block.{i}.layer.0.", f"encoder.block.{i}.layer.1."
        for q in "qkvo":
            w[a + f"SelfAttention.{q}.weight"] = n(D, D, k=0.1)
        w[a + "layer_norm.weight"] = 1 + n(D)
        w[f + "layer_norm.weight"] = 1 + n(D)
        w[f + "DenseReluDense.wi_0.weight"], w[f + "DenseReluDense.wi_1.weight"] = n(FF, D, k=0.1), n(FF, D, k=0.1)
        w[f + "DenseReluDense.wo.weight"] = n(D, FF, k=0.1)
    return w


def bucket(rel):
    n, out = abs(rel), 16 if rel > 0 else 0
    return out + (n if n < 8 else min(8 + int(np.log(n / 8) / np.log(128 / 8) * 8), 15))


def encode(w, ids):
    from math import erf
    gelu = np.vectorize(lambda v: 0.5 * v * (1 + erf(v / 2 ** 0.5)))
    rms = lambda x, s: x / np.sqrt((x ** 2).mean(-1, keepdims=True) + 1e-6) * s
    x = w["shared.weight"][ids].astype(np.float64)
    n = len(ids)
    b = np.array([[bucket(k - q) for k in range(n)] for q in range(n)])
    bias = w["encoder.block.0.layer.0.SelfAttention.relative_attention_bias.weight"][b].transpose(2, 0, 1)
    for i in range(L):
        a, f = f"encoder.block.{i}.layer.0.", f"encoder.block.{i}.layer.1."
        h = rms(x, w[a + "layer_norm.weight"])
        q, k, v = (np.reshape(h @ w[a + f"SelfAttention.{c}.weight"].T, (n, HEADS, -1)).transpose(1, 0, 2) for c in "qkv")
        s = q @ k.transpose(0, 2, 1) + bias                       # T5 does not divide by sqrt(d)
        s = np.exp(s - s.max(-1, keepdims=True)); s /= s.sum(-1, keepdims=True)
        x = x + (s @ v).transpose(1, 0, 2).reshape(n, -1) @ w[a + "SelfAttention.o.weight"].T
        h = rms(x, w[f + "layer_norm.weight"])
        g = gelu(h @ w[f + "DenseReluDense.wi_0.weight"].T) * (h @ w[f + "DenseReluDense.wi_1.weight"].T)
        x = x + g @ w[f + "DenseReluDense.wo.weight"].T
    return rms(x, w["encoder.final_layer_norm.weight"])


w = weights()
g = gguf.GGUFWriter(sys.argv[1], "t5encoder")
for k, v in w.items():
    g.add_tensor(k, v)
g.write_header_to_file(); g.write_kv_data_to_file(); g.write_tensors_to_file(); g.close()
if len(sys.argv) > 3:
    encode(w, [int(i) for i in sys.argv[3:]]).astype("<f4").tofile(sys.argv[2])
