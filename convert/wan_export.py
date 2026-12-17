#!/usr/bin/env python3
"""
Exports a diffusers WanTransformer3DModel to ONNX (opset 17, static shapes) in parts, for
compiling to the S25 NPU (Qualcomm AI Hub, precompiled_qnn_onnx):

    pre      patch_embedding + condition_embedder
             in:  latents [1,C,F,H,W], timestep [1], text [1,512,4096]
             out: tokens [1,N,D], ctx [1,512,D], tproj [1,6,D], temb [1,D]
    blocksK  K transformer blocks
             in:  tokens, ctx, tproj, rope_cos [1,N,1,hd], rope_sin [1,N,1,hd]
             out: tokens
    post     norm_out + proj_out
             in:  tokens, temb
             out: patches [1,N,pt*ph*pw*C]; unpatchify (a pure reorder, rank 8, which QNN rejects)
                  runs on the CPU and gives the noise prediction [1,C,F,H,W]

rope_cos/rope_sin are constants for the fixed shape; they are saved next to the parts (rope.npz).

Rewrites for export (numerically the same as diffusers):
  - norm_q/norm_k RMSNorm by hand (opset 17 has no RMSNormalization),
  - RoPE as x*cos + rot(x)*sin with rot(x) = stack(-x2, x1) instead of strided writes,
  - plain scaled-dot-product attention.

Usage:
  python wan_export.py --model <dir with transformer/> --out <dir> --frames 17 --height 320 --width 480 --chunk 5 --check
  Wan 2.2 TI2V 5B (15 GB RAM, little disk): --height 832 --width 512 --vae-stride 16 --chunk 2 --dtype bf16 --stream \
      --after-part "python aihub_compile.py --dir <out> --only {name} --submit-only && rm {file}"
  (text-to-video only: the TI2V image mode needs a per-token timestep, which this export does not cover)
"""
import argparse, json, os, sys, time

import numpy as np
import torch
import torch.nn.functional as F


def rms(x, weight, eps):
    x32 = x.float()
    return (x32 * torch.rsqrt(x32.pow(2).mean(-1, keepdim=True) + eps)).type_as(x) * weight


def rope(x, cos, sin):
    # x [B,N,heads,hd]; pairs (2i, 2i+1) rotate together; cos/sin are repeat-interleaved per pair.
    x1, x2 = x.unflatten(-1, (-1, 2)).unbind(-1)
    rot = torch.stack((-x2, x1), dim=-1).flatten(-2)
    return (x.float() * cos + rot.float() * sin).type_as(x)


class ExportAttn:
    """Drop-in processor for WanAttention (no image branch)."""

    def __call__(self, attn, hidden_states, encoder_hidden_states=None, attention_mask=None, rotary_emb=None, **kw):
        ctx = hidden_states if encoder_hidden_states is None else encoder_hidden_states
        q = attn.to_q(hidden_states)
        k = attn.to_k(ctx)
        v = attn.to_v(ctx)
        q = rms(q, attn.norm_q.weight, attn.norm_q.eps)
        k = rms(k, attn.norm_k.weight, attn.norm_k.eps)
        q = q.unflatten(2, (attn.heads, -1))
        k = k.unflatten(2, (attn.heads, -1))
        v = v.unflatten(2, (attn.heads, -1))
        if rotary_emb is not None:
            q = rope(q, *rotary_emb)
            k = rope(k, *rotary_emb)
        o = F.scaled_dot_product_attention(q.transpose(1, 2), k.transpose(1, 2), v.transpose(1, 2))
        o = o.transpose(1, 2).flatten(2, 3).type_as(q)
        o = attn.to_out[0](o)
        return attn.to_out[1](o)


class Pre(torch.nn.Module):
    def __init__(self, m):
        super().__init__(); self.m = m

    def forward(self, latents, timestep, text):
        h = self.m.patch_embedding(latents).flatten(2).transpose(1, 2)
        temb, tproj, ctx, _ = self.m.condition_embedder(timestep, text, None)
        return h, ctx, tproj.unflatten(1, (6, -1)), temb


class Blocks(torch.nn.Module):
    def __init__(self, blocks):
        super().__init__(); self.blocks = torch.nn.ModuleList(blocks)

    def forward(self, tokens, ctx, tproj, rope_cos, rope_sin):
        for b in self.blocks:
            tokens = b(tokens, ctx, tproj, (rope_cos, rope_sin))
        return tokens


class Post(torch.nn.Module):
    def __init__(self, m, grid):
        super().__init__(); self.m = m; self.grid = grid

    def forward(self, tokens, temb):
        m = self.m
        shift, scale = (m.scale_shift_table + temb.unsqueeze(1)).chunk(2, dim=1)
        h = (m.norm_out(tokens.float()) * (1 + scale) + shift).type_as(tokens)
        # Unpatchify is a rank-8 permute, which QNN rejects ("Invalid tensor rank(8)"); it is a pure
        # reorder, so the app does it on the CPU (see unpatchify below).
        return m.proj_out(h)


def unpatchify(h, grid, patch):
    """[1,N,pt*ph*pw*C] patches (order f,h,w then pt,ph,pw,C) -> [1,C,F,H,W], as diffusers does."""
    f, hh, ww = grid
    pt, ph, pw = patch
    h = h.reshape(1, f, hh, ww, pt, ph, pw, -1).transpose(0, 7, 1, 4, 2, 5, 3, 6)
    return h.reshape(1, h.shape[1], f * pt, hh * ph, ww * pw)


def export(mod, args, names_in, names_out, path):
    t0 = time.time()
    torch.onnx.export(mod, args, path, opset_version=17, input_names=names_in, output_names=names_out,
                      do_constant_folding=True, dynamo=False)
    print(f"  exported {os.path.basename(path)} in {time.time()-t0:.0f}s, {os.path.getsize(path)/1e6:.0f} MB", flush=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--frames", type=int, default=17)
    ap.add_argument("--height", type=int, default=320)
    ap.add_argument("--width", type=int, default=480)
    ap.add_argument("--vae-stride", type=int, default=8)
    ap.add_argument("--chunk", type=int, default=5)
    ap.add_argument("--dtype", default="fp32", help="load dtype (bf16 keeps RAM low; each part is cast to fp32 to export)")
    ap.add_argument("--only", default="", help="comma list: pre,post,blocks0,... (default all)")
    ap.add_argument("--check", action="store_true", help="compare the chunked ONNX with the original model")
    ap.add_argument("--stream", action="store_true",
                    help="low RAM/disk: reference computed first (blocks cast to fp32 one at a time), each part is "
                         "checked through onnxruntime right after export, then --after-part runs (e.g. upload + delete)")
    ap.add_argument("--allow-odd-grid", action="store_true")
    ap.add_argument("--after-part", default="", help="shell command run after each part; {file} and {name} are replaced")
    a = ap.parse_args()

    from diffusers import WanTransformer3DModel
    os.makedirs(a.out, exist_ok=True)
    load = torch.bfloat16 if a.dtype == "bf16" else torch.float32
    m = WanTransformer3DModel.from_pretrained(a.model, subfolder="transformer", torch_dtype=load).eval()
    cfg = m.config
    C = cfg.in_channels
    lf = (a.frames - 1) // 4 + 1
    lh, lw = a.height // a.vae_stride, a.width // a.vae_stride
    pt, ph, pw = cfg.patch_size
    grid = (lf // pt, lh // ph, lw // pw)
    N = grid[0] * grid[1] * grid[2]
    if (grid[1] % 2 or grid[2] % 2) and not a.allow_odd_grid:
        # Seen on the S25 (QAIRT 2.51): Wan 2.2 5B at 480x832 (token grid 26x15) compiles but every part
        # fails at run time with QNN_COMMON_ERROR_SYSTEM 1003; 512x832 (26x16) and 960x640 (20x30) run.
        sys.exit(f"token grid {grid[1]}x{grid[2]} has an odd side, which fails on the S25 NPU; "
                 f"pick a size where height/{a.vae_stride * ph} and width/{a.vae_stride * pw} are even (--allow-odd-grid to force)")
    D = cfg.num_attention_heads * cfg.attention_head_dim
    print(f"latent [1,{C},{lf},{lh},{lw}] -> {N} tokens, D={D}, {len(m.blocks)} blocks", flush=True)

    g = torch.Generator().manual_seed(0)
    lat = torch.randn(1, C, lf, lh, lw, generator=g)
    ts = torch.tensor([500.0])
    text = torch.randn(1, 512, cfg.text_dim, generator=g) * 0.1

    with torch.no_grad():
        rc, rs = m.rope(lat.to(load))
        rc, rs = rc.float(), rs.float()
    np.savez(os.path.join(a.out, "rope.npz"), cos=rc.numpy(), sin=rs.numpy())

    only = set(x for x in a.only.split(",") if x)
    want = lambda n: not only or n in only
    chunks = [list(range(i, min(i + a.chunk, len(m.blocks)))) for i in range(0, len(m.blocks), a.chunk)]
    parts = {"shape": {"latents": [1, C, lf, lh, lw], "tokens": [1, N, D], "text": [1, 512, cfg.text_dim],
                       "patches": [1, N, pt * ph * pw * C], "grid": list(grid), "patch": [pt, ph, pw]},
             "chunks": chunks, "files": []}

    for n in ["pre"] + [f"blocks{i}" for i in range(len(chunks))] + ["post"]: parts["files"].append(n + ".onnx")
    json.dump(parts, open(os.path.join(a.out, "parts.json"), "w"), indent=1)

    small = (m.patch_embedding, m.condition_embedder, m.norm_out, m.proj_out)
    if a.stream:
        # Reference through the untouched diffusers forward in fp32, holding only one block in fp32 at a time.
        print("stream: reference forward (fp32, block by block)", flush=True)
        for mod in small: mod.float()
        m.scale_shift_table.data = m.scale_shift_table.data.float()
        hooks = []
        for blk in m.blocks:
            hooks.append(blk.register_forward_pre_hook(lambda mod, inp: mod.float() and None))
            hooks.append(blk.register_forward_hook(lambda mod, inp, out: mod.to(load) and None))
        t0 = time.time()
        with torch.no_grad():
            ref = m(lat, ts, text, return_dict=False)[0].float().numpy()
        for h in hooks: h.remove()
        print(f"  reference in {time.time()-t0:.0f}s", flush=True)
        # Free every block; each chunk is loaded back from the safetensors only while it is exported.
        for blk in m.blocks: blk.to("meta")
        import gc; gc.collect()
        from safetensors import safe_open
        tdir = os.path.join(a.model, "transformer")
        wmap = json.load(open(os.path.join(tdir, "diffusion_pytorch_model.safetensors.index.json")))["weight_map"]

        def load_block(i):
            pre_ = f"blocks.{i}."
            sd = {}
            for shard in sorted({v for k, v in wmap.items() if k.startswith(pre_)}):
                with safe_open(os.path.join(tdir, shard), "pt") as fh:
                    for k in fh.keys():
                        if k.startswith(pre_): sd[k[len(pre_):]] = fh.get_tensor(k).float()
            m.blocks[i].to_empty(device="cpu")
            m.blocks[i].load_state_dict(sd, strict=True)
            m.blocks[i].float()
        import onnxruntime as ort
        so = ort.SessionOptions(); so.intra_op_num_threads = os.cpu_count()
        run = lambda f, feeds: ort.InferenceSession(os.path.join(a.out, f), so, providers=["CPUExecutionProvider"]).run(None, feeds)
        state = {}

    def after(name):
        f = name + ".onnx"
        if a.stream:
            t0 = time.time()
            if name == "pre":
                state["tok"], state["ctx"], state["tp"], state["temb"] = run(f, {"latents": lat.numpy(), "timestep": ts.numpy(), "text": text.numpy()})
            elif name == "post":
                state["out"] = unpatchify(run(f, {"tokens": state["tok"], "temb": state["temb"]})[0], grid, (pt, ph, pw))
            else:
                state["tok"] = run(f, {"tokens": state["tok"], "ctx": state["ctx"], "tproj": state["tp"],
                                       "rope_cos": rc.numpy(), "rope_sin": rs.numpy()})[0]
            print(f"  ran {f} in onnxruntime in {time.time()-t0:.0f}s", flush=True)
        if a.after_part:
            cmd = a.after_part.replace("{file}", os.path.join(a.out, f)).replace("{name}", name)
            rc_ = os.system(cmd)
            print(f"  after-part exit {rc_}", flush=True)

    for blk in m.blocks:
        blk.attn1.set_processor(ExportAttn()); blk.attn2.set_processor(ExportAttn())

    with torch.no_grad():
        pre = Pre(m)
        if want("pre"):
            for mod in (m.patch_embedding, m.condition_embedder): mod.float()
            export(pre, (lat, ts, text), ["latents", "timestep", "text"], ["tokens", "ctx", "tproj", "temb"],
                   os.path.join(a.out, "pre.onnx"))
            after("pre")
        for ci, ids in enumerate(chunks):
            name = f"blocks{ci}"
            if not want(name): continue
            if a.stream:
                for i in ids: load_block(i)
            bl = Blocks([m.blocks[i] for i in ids]).float()
            tok = torch.randn(1, N, D, generator=g)
            ctx = torch.randn(1, 512, D, generator=g)
            tp = torch.randn(1, 6, D, generator=g) * 0.1
            export(bl, (tok, ctx, tp, rc, rs), ["tokens", "ctx", "tproj", "rope_cos", "rope_sin"], ["tokens_out"],
                   os.path.join(a.out, name + ".onnx"))
            if a.stream:
                for i in ids: m.blocks[i].to("meta")
            elif load != torch.float32: bl.to(load)
            after(name)
        if want("post"):
            for mod in (m.norm_out, m.proj_out): mod.float()
            m.scale_shift_table.data = m.scale_shift_table.data.float()
            export(Post(m, grid), (torch.randn(1, N, D, generator=g), torch.randn(1, D, generator=g)),
                   ["tokens", "temb"], ["patches"], os.path.join(a.out, "post.onnx"))
            after("post")

    if a.stream and "out" in state:
        out = state["out"]
        err = np.abs(out - ref)
        snr = 10 * np.log10((ref ** 2).mean() / max(((out - ref) ** 2).mean(), 1e-30))
        cos = float((out * ref).sum() / np.sqrt((out ** 2).sum() * (ref ** 2).sum()))
        print(f"  stream check: max abs err {err.max():.3e}, mean {err.mean():.3e}, SNR {snr:.1f} dB, cosine {cos:.6f}", flush=True)
        json.dump({"max_abs": float(err.max()), "mean_abs": float(err.mean()), "snr_db": float(snr), "cosine": cos,
                   "reference": "diffusers forward, fp32 per block (weights stored bf16)"},
                  open(os.path.join(a.out, "check.json"), "w"))

    if a.check:
        import onnxruntime as ort
        print("checking: chunked ONNX vs the original diffusers model", flush=True)
        m.float()
        # Reference: original diffusers attention, untouched model path.
        from diffusers.models.transformers.transformer_wan import WanAttnProcessor
        for blk in m.blocks:
            blk.attn1.set_processor(WanAttnProcessor()); blk.attn2.set_processor(WanAttnProcessor())
        with torch.no_grad():
            ref = m(lat, ts, text, return_dict=False)[0].numpy()
        so = ort.SessionOptions(); so.intra_op_num_threads = os.cpu_count()
        run = lambda f, feeds: ort.InferenceSession(os.path.join(a.out, f), so, providers=["CPUExecutionProvider"]).run(None, feeds)
        tok, ctx, tp, temb = run("pre.onnx", {"latents": lat.numpy(), "timestep": ts.numpy(), "text": text.numpy()})
        for ci in range(len(chunks)):
            tok = run(f"blocks{ci}.onnx", {"tokens": tok, "ctx": ctx, "tproj": tp, "rope_cos": rc.numpy(), "rope_sin": rs.numpy()})[0]
        out = unpatchify(run("post.onnx", {"tokens": tok, "temb": temb})[0], grid, (pt, ph, pw))
        err = np.abs(out - ref)
        snr = 10 * np.log10((ref ** 2).mean() / max(((out - ref) ** 2).mean(), 1e-30))
        cos = float((out * ref).sum() / np.sqrt((out ** 2).sum() * (ref ** 2).sum()))
        print(f"  max abs err {err.max():.3e}, mean {err.mean():.3e}, SNR {snr:.1f} dB, cosine {cos:.6f}", flush=True)
        json.dump({"max_abs": float(err.max()), "mean_abs": float(err.mean()), "snr_db": float(snr), "cosine": cos},
                  open(os.path.join(a.out, "check.json"), "w"))


if __name__ == "__main__":
    main()
