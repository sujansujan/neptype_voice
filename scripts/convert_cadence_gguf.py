#!/usr/bin/env python3
"""
Convert ai4bharat/Cadence-Fast (Gemma-3-270M bidirectional token classifier)
into a self-contained Q8_0 GGUF v3 file for NepType Voice's native ggml C++ engine.

Features:
- Quantizes 2D weight matrices (including 262k embed_tokens) to GGML Q8_0 (~285 MB total).
- Pre-adds +1.0 to all Gemma-3 RMSNorm weights so runtime uses standard ggml_rms_norm.
- Embeds BPE vocabulary, pre-indexed merge triples (left_id, right_id, merged_id),
  and all 31 punctuation id2label strings directly inside GGUF KV metadata.
"""

import argparse
import json
import os
import struct
import sys
import numpy as np

GGUF_MAGIC = b"GGUF"
GGUF_VERSION = 3
GGUF_ALIGNMENT = 32

GGUF_TYPE_UINT32 = 4
GGUF_TYPE_INT32 = 5
GGUF_TYPE_FLOAT32 = 6
GGUF_TYPE_STRING = 8
GGUF_TYPE_ARRAY = 9

GGML_TYPE_F32 = 0
GGML_TYPE_Q8_0 = 8

# Gemma-3 RMSNorm weights store (weight - 1.0); pre-shift by +1.0 at conversion time.
GEMMA_NORM_SUFFIXES = (
    "input_layernorm.weight",
    "post_attention_layernorm.weight",
    "pre_feedforward_layernorm.weight",
    "post_feedforward_layernorm.weight",
    "self_attn.q_norm.weight",
    "self_attn.k_norm.weight",
    "model.norm.weight",
)


def quantize_q8_0(arr_f32: np.ndarray) -> bytes:
    """Vectorized GGML Q8_0 quantization: 32 floats -> float16 scale + 32 int8."""
    flat = np.ascontiguousarray(arr_f32, dtype=np.float32).reshape(-1, 32)
    amax = np.max(np.abs(flat), axis=1)
    scales = (amax / 127.0).astype(np.float32)
    inv_scales = np.where(scales != 0.0, 1.0 / scales, 0.0)
    qs = np.rint(flat * inv_scales[:, None]).clip(-127, 127).astype(np.int8)
    d_f16 = scales.astype(np.float16).view(np.uint8).reshape(-1, 2)
    qs_u8 = qs.view(np.uint8)
    blocks = np.concatenate([d_f16, qs_u8], axis=1)
    return np.ascontiguousarray(blocks).tobytes()


def pack_str(s: str) -> bytes:
    b = s.encode("utf-8")
    return struct.pack("<Q", len(b)) + b


def pack_kv_u32(key: str, val: int) -> bytes:
    return pack_str(key) + struct.pack("<II", GGUF_TYPE_UINT32, val)


def pack_kv_f32(key: str, val: float) -> bytes:
    return pack_str(key) + struct.pack("<If", GGUF_TYPE_FLOAT32, val)


def pack_kv_str(key: str, val: str) -> bytes:
    return pack_str(key) + struct.pack("<I", GGUF_TYPE_STRING) + pack_str(val)


def pack_kv_str_array(key: str, vals: list[str]) -> bytes:
    parts = [pack_str(key), struct.pack("<IIQ", GGUF_TYPE_ARRAY, GGUF_TYPE_STRING, len(vals))]
    for v in vals:
        parts.append(pack_str(v))
    return b"".join(parts)


def pack_kv_i32_array(key: str, arr: np.ndarray) -> bytes:
    a = np.ascontiguousarray(arr, dtype=np.int32)
    return (
        pack_str(key)
        + struct.pack("<IIQ", GGUF_TYPE_ARRAY, GGUF_TYPE_INT32, a.size)
        + a.tobytes()
    )


def align_up(offset: int, alignment: int = GGUF_ALIGNMENT) -> int:
    rem = offset % alignment
    return offset if rem == 0 else offset + (alignment - rem)


def main():
    parser = argparse.ArgumentParser(description="Convert ai4bharat/Cadence-Fast to Q8_0 GGUF")
    parser.add_argument("--src", required=True, help="Directory with model.safetensors, config.json, tokenizer.json")
    parser.add_argument("--out", required=True, help="Output .gguf file path")
    args = parser.parse_args()

    cfg_path = os.path.join(args.src, "config.json")
    tok_path = os.path.join(args.src, "tokenizer.json")
    sf_path = os.path.join(args.src, "model.safetensors")

    cfg = json.load(open(cfg_path, "r", encoding="utf-8"))
    tok = json.load(open(tok_path, "r", encoding="utf-8"))

    # Build ordered vocab list (index = token_id)
    vocab_dict = tok["model"]["vocab"]
    vocab_size = int(cfg["vocab_size"])
    vocab_list = [""] * vocab_size
    for token_str, idx in vocab_dict.items():
        if 0 <= idx < vocab_size:
            vocab_list[idx] = token_str

    # Pre-index BPE merges as packed int32 triples [left_id, right_id, merged_id] in priority order
    merges_raw = tok["model"]["merges"]
    merge_triples = []
    skipped_merges = 0
    for entry in merges_raw:
        if isinstance(entry, list) and len(entry) == 2:
            a, b = entry[0], entry[1]
        elif isinstance(entry, str):
            parts = entry.split(" ", 1)
            if len(parts) != 2:
                skipped_merges += 1
                continue
            a, b = parts[0], parts[1]
        else:
            skipped_merges += 1
            continue
        lid = vocab_dict.get(a)
        rid = vocab_dict.get(b)
        mid = vocab_dict.get(a + b)
        if lid is not None and rid is not None and mid is not None:
            merge_triples.append((lid, rid, mid))
        else:
            skipped_merges += 1

    merge_arr = np.array(merge_triples, dtype=np.int32).reshape(-1)
    print(f"Vocab: {vocab_size}, Indexed merges: {len(merge_triples)} (skipped {skipped_merges})")

    # Build ordered id2label list
    id2label_map = cfg["id2label"]
    num_labels = len(id2label_map)
    labels = [id2label_map[str(i)] for i in range(num_labels)]
    print(f"Punctuation labels ({num_labels}): {labels}")

    # Layer types (0 = sliding/local RoPE 10k, 1 = full/global RoPE 1M)
    layer_types = np.array(
        [1 if t == "full_attention" else 0 for t in cfg["layer_types"]],
        dtype=np.int32,
    )

    # Read safetensors header
    sf_file = open(sf_path, "rb")
    (hlen,) = struct.unpack("<Q", sf_file.read(8))
    sf_hdr = json.loads(sf_file.read(hlen).decode("utf-8"))
    data_base = 8 + hlen

    tensor_names = sorted(k for k in sf_hdr.keys() if k != "__metadata__")
    print(f"Converting {len(tensor_names)} tensors...")

    # Build KV metadata entries
    kvs = [
        pack_kv_str("general.architecture", "cadence_gemma3"),
        pack_kv_str("general.name", "AI4Bharat Cadence-Fast"),
        pack_kv_u32("cadence.vocab_size", vocab_size),
        pack_kv_u32("cadence.hidden_size", int(cfg["hidden_size"])),
        pack_kv_u32("cadence.intermediate_size", int(cfg["intermediate_size"])),
        pack_kv_u32("cadence.num_hidden_layers", int(cfg["num_hidden_layers"])),
        pack_kv_u32("cadence.num_attention_heads", int(cfg["num_attention_heads"])),
        pack_kv_u32("cadence.num_key_value_heads", int(cfg["num_key_value_heads"])),
        pack_kv_u32("cadence.head_dim", int(cfg["head_dim"])),
        pack_kv_u32("cadence.num_labels", num_labels),
        pack_kv_u32("cadence.bos_token_id", int(cfg["bos_token_id"])),
        pack_kv_u32("cadence.eos_token_id", int(cfg["eos_token_id"])),
        pack_kv_u32("cadence.pad_token_id", int(cfg["pad_token_id"])),
        pack_kv_f32("cadence.rms_norm_eps", float(cfg["rms_norm_eps"])),
        pack_kv_f32("cadence.rope_local_theta", float(cfg["rope_local_base_freq"])),
        pack_kv_f32("cadence.rope_global_theta", float(cfg["rope_theta"])),
        pack_kv_f32("cadence.query_pre_attn_scalar", float(cfg["query_pre_attn_scalar"])),
        pack_kv_i32_array("cadence.layer_is_global", layer_types),
        pack_kv_str_array("cadence.labels", labels),
        pack_kv_str_array("cadence.vocab", vocab_list),
        pack_kv_i32_array("cadence.merge_triples", merge_arr),
    ]

    # Pre-plan tensor info (ggml type, dims, byte size, aligned offset)
    tensor_plan = []
    cur_offset = 0
    for name in tensor_names:
        meta = sf_hdr[name]
        shape = meta["shape"]  # PyTorch order: [out, in] or [dim]
        ggml_dims = list(reversed(shape))  # GGUF order: ne[0] = inner dim
        is_2d = len(shape) == 2
        # Keep tiny lm_head.1.weight (31x640 = 79 KB) in F32 for maximum classifier accuracy;
        # quantize all large 2D matrices (embed_tokens + 18 layer projections) to Q8_0.
        use_q8 = is_2d and (name != "lm_head.1.weight") and (ggml_dims[0] % 32 == 0)
        gtype = GGML_TYPE_Q8_0 if use_q8 else GGML_TYPE_F32
        n_elem = int(np.prod(shape))
        n_bytes = (n_elem // 32) * 34 if use_q8 else n_elem * 4
        cur_offset = align_up(cur_offset)
        tensor_plan.append((name, meta, ggml_dims, gtype, n_bytes, cur_offset))
        cur_offset += n_bytes

    # Write GGUF file
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    tmp_out = args.out + ".tmp"
    with open(tmp_out, "wb") as out:
        # 1. Header
        out.write(GGUF_MAGIC)
        out.write(struct.pack("<IQQ", GGUF_VERSION, len(tensor_plan), len(kvs)))
        # 2. KV section
        for kv in kvs:
            out.write(kv)
        # 3. Tensor info section
        for name, _meta, ggml_dims, gtype, _n_bytes, offset in tensor_plan:
            out.write(pack_str(name))
            out.write(struct.pack("<I", len(ggml_dims)))
            for d in ggml_dims:
                out.write(struct.pack("<Q", d))
            out.write(struct.pack("<IQ", gtype, offset))
        # 4. Align to GGUF_ALIGNMENT before tensor data block
        header_end = out.tell()
        data_start = align_up(header_end)
        if data_start > header_end:
            out.write(b"\x00" * (data_start - header_end))

        # 5. Stream-convert and write each tensor
        for idx, (name, meta, _ggml_dims, gtype, n_bytes, offset) in enumerate(tensor_plan):
            target_pos = data_start + offset
            cur_pos = out.tell()
            if target_pos > cur_pos:
                out.write(b"\x00" * (target_pos - cur_pos))

            start_off, end_off = meta["data_offsets"]
            sf_file.seek(data_base + start_off)
            raw = sf_file.read(end_off - start_off)
            arr = np.frombuffer(raw, dtype=np.float32)

            if name.endswith(GEMMA_NORM_SUFFIXES):
                arr = arr + np.float32(1.0)

            if gtype == GGML_TYPE_Q8_0:
                payload = quantize_q8_0(arr)
            else:
                payload = np.ascontiguousarray(arr, dtype=np.float32).tobytes()

            assert len(payload) == n_bytes, f"Size mismatch on {name}: {len(payload)} != {n_bytes}"
            out.write(payload)

            if (idx + 1) % 50 == 0 or idx + 1 == len(tensor_plan):
                print(f"  Written {idx + 1}/{len(tensor_plan)} tensors...", flush=True)

    sf_file.close()
    os.replace(tmp_out, args.out)
    final_mb = os.path.getsize(args.out) / (1024 * 1024)
    print(f"SUCCESS: {args.out} ({final_mb:.1f} MB)")


if __name__ == "__main__":
    main()
