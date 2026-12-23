#!/usr/bin/env python3
"""Reference numbers for LtxMathTest and EditMathTest, with numpy only.

Follows the published implementations step by step, separately from the Kotlin code:
  rope    diffusers 0.43.0 transformer_ltx.py LTXVideoRotaryPosEmbed.forward, with the coordinates
          of pipeline_ltx_condition.py (_prepare_video_ids, _scale_video_ids)      (Apache-2.0)
  edit    k-diffusion 0.1.1 get_sigmas_karras, sigma_to_t, sample_dpmpp_2m          (MIT)
Run: python3 reference.py
"""
import numpy as np


def rope(T, H, W, fps, dim=2048, theta=10000.0):
    f, h, w = np.meshgrid(np.arange(T), np.arange(H), np.arange(W), indexing="ij")
    ids = np.stack([f, h, w]).reshape(3, -1).astype(np.float64)
    ids *= np.array([8, 32, 32])[:, None]
    ids[0] = np.maximum(ids[0] + 1 - 8, 0) / fps
    grid = np.stack([ids[0] / 20, ids[1] / 2048, ids[2] / 2048], axis=-1)              # [N, 3]
    freqs = theta ** np.linspace(np.log(1.0) / np.log(theta), 1.0, dim // 6) * np.pi / 2
    v = freqs * (grid[..., None] * 2 - 1)                                               # [N, 3, 341]
    v = v.transpose(0, 2, 1).reshape(len(grid), -1)                                     # [N, 1023]
    cos, sin = np.cos(v).repeat(2, -1), np.sin(v).repeat(2, -1)
    pad = dim % 6
    return (np.concatenate([np.ones((len(grid), pad)), cos], -1),
            np.concatenate([np.zeros((len(grid), pad)), sin], -1))


def edit():
    betas = np.linspace(0.00085 ** 0.5, 0.012 ** 0.5, 1000) ** 2
    ac = np.cumprod(1 - betas)
    train = ((1 - ac) / ac) ** 0.5
    lo, hi = train[0] ** (1 / 7), train[-1] ** (1 / 7)
    sig = np.append((hi + np.linspace(0, 1, 10) * (lo - hi)) ** 7, 0.0)
    t = np.interp(np.log(sig[:-1]), np.log(train), np.arange(1000))
    # A toy model whose clean estimate depends on x and sigma, sampled with DPM++ 2M.
    x, old = np.array([1.0, -2.0, 0.5]) * sig[0], None
    target = np.array([0.3, -0.1, 0.8])
    den = lambda x, s: target + 0.1 * x / (1 + s)
    for i in range(10):
        d = den(x, sig[i])
        if sig[i + 1] == 0:
            x = d
        else:
            tt, tn = -np.log(sig[i]), -np.log(sig[i + 1])
            h = tn - tt
            dd = d
            if old is not None:
                r = (tt + np.log(sig[i - 1])) / h
                dd = (1 + 1 / (2 * r)) * d - (1 / (2 * r)) * old
            x = np.exp(-tn) / np.exp(-tt) * x - np.expm1(-h) * dd
        old = d
    return train, sig, t, x


if __name__ == "__main__":
    np.set_printoptions(precision=6, suppress=True, linewidth=200)
    c, s = rope(4, 16, 24, 24.0)
    n = (2 * 16 + 5) * 24 + 7                      # token of latent frame 2, row 5, column 7
    at = [0, 1, 2, 3, 4, 6, 8, 101, 1000, 1025, 2046, 2047]
    print("rope shape", c.shape, "token", n)
    print("at ", at)
    print("cos", [round(float(c[n, k]), 6) for k in at])
    print("sin", [round(float(s[n, k]), 6) for k in at])
    print("sums", round(float(c.sum()), 2), round(float(s.sum()), 2))
    train, sig, t, x = edit()
    print("sigma min/max", round(train[0], 6), round(train[-1], 6))
    print("karras", [round(float(v), 5) for v in sig])
    print("timesteps", [round(float(v), 3) for v in t])
    print("toy result", [round(float(v), 6) for v in x])
