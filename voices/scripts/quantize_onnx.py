#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.11"
# dependencies = [
#   "numpy>=1.26.0",
#   "onnx>=1.17.0",
#   "onnxruntime>=1.20.0",
# ]
# ///
"""Generic dynamic INT8 ONNX quantizer driven by Mersly.VoiceBuilder.

Contains zero model-specific logic. All op types, protected prefixes, and optimization
flags are passed via CLI arguments from voices/catalog/models/<id>.json.
"""

from __future__ import annotations

import argparse
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
from onnxruntime.quantization import QuantType, quantize_dynamic


def cosine_sim(a: np.ndarray, b: np.ndarray) -> float:
    af = a.astype(np.float64).ravel()
    bf = b.astype(np.float64).ravel()
    n = min(af.size, bf.size)
    if n == 0:
        return 0.0
    af, bf = af[:n], bf[:n]
    denom = np.linalg.norm(af) * np.linalg.norm(bf)
    return float(np.dot(af, bf) / denom) if denom > 0 else 0.0


def verify_similarity(src: Path, dst: Path) -> tuple[float, float] | None:
    s_fp32 = ort.InferenceSession(str(src), providers=["CPUExecutionProvider"])
    s_q8 = ort.InferenceSession(str(dst), providers=["CPUExecutionProvider"])
    rng = np.random.default_rng(42)
    feed = {}
    for inp in s_fp32.get_inputs():
        shape = [d if isinstance(d, int) and d > 0 else (1 if i == 0 else 8) for i, d in enumerate(inp.shape)]
        if "int64" in inp.type:
            feed[inp.name] = rng.integers(1, 30, size=shape, dtype=np.int64)
        elif "int32" in inp.type:
            feed[inp.name] = rng.integers(1, 30, size=shape, dtype=np.int32)
        elif "bool" in inp.type:
            feed[inp.name] = np.ones(shape, dtype=bool)
        elif "mask" in inp.name.lower():
            feed[inp.name] = np.ones(shape, dtype=np.float32)
        elif inp.name.lower() in ("step", "t", "time"):
            feed[inp.name] = np.full(shape, 0.5, dtype=np.float32)
        else:
            feed[inp.name] = rng.standard_normal(shape).astype(np.float32) * 0.25

    try:
        out_fp32 = s_fp32.run(None, feed)[0]
        out_q8 = s_q8.run(None, feed)[0]
    except Exception as exc:
        print(f"Note: skipped synthetic similarity check for {dst.name} ({type(exc).__name__}: {exc})", flush=True)
        return None

    if not np.isfinite(out_q8).all():
        raise RuntimeError(f"Non-finite output detected in quantized graph: {dst.name}")
    rms_ratio = float(
        np.sqrt(np.mean(out_q8.astype(np.float64) ** 2))
        / max(1e-9, np.sqrt(np.mean(out_fp32.astype(np.float64) ** 2)))
    )
    return cosine_sim(out_fp32, out_q8), rms_ratio


def copy_metadata_props(src: Path, dst: Path) -> int:
    src_model = onnx.load(str(src), load_external_data=False)
    if not src_model.metadata_props:
        return 0
    dst_model = onnx.load(str(dst), load_external_data=False)
    existing = {p.key for p in dst_model.metadata_props}
    added = 0
    for prop in src_model.metadata_props:
        if prop.key not in existing:
            entry = dst_model.metadata_props.add()
            entry.key = prop.key
            entry.value = prop.value
            added += 1
    if added > 0:
        onnx.save(dst_model, str(dst))
    return added


def main() -> int:
    parser = argparse.ArgumentParser(description="Generic selective INT8 dynamic ONNX quantizer.")
    parser.add_argument("--input", type=Path, required=True, help="Source FP32 .onnx file.")
    parser.add_argument("--output", type=Path, required=True, help="Destination INT8 .onnx file.")
    parser.add_argument("--ops", required=True, help="Comma-separated op types (for example MatMul,Gemm,Conv).")
    parser.add_argument("--exclude-prefixes", default="", help="Comma-separated node name prefixes to keep FP32.")
    parser.add_argument("--fold-basic", action="store_true", help="Run ORT basic graph optimizations before quantizing.")
    parser.add_argument("--verify-similarity", action="store_true", help="Run random-tensor FP32 vs INT8 similarity check.")
    args = parser.parse_args()

    op_types = [item.strip() for item in args.ops.split(",") if item.strip()]
    if not op_types:
        raise SystemExit("Error: --ops must specify at least one ONNX op type.")
    exclude_prefixes = tuple(item.strip() for item in args.exclude_prefixes.split(",") if item.strip())

    args.output.parent.mkdir(parents=True, exist_ok=True)
    if args.output.exists():
        args.output.unlink()

    work_src = args.input
    folded = args.output.with_name(args.output.name + ".opt")
    if args.fold_basic:
        opts = ort.SessionOptions()
        opts.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_BASIC
        opts.optimized_model_filepath = str(folded)
        ort.InferenceSession(str(args.input), opts, providers=["CPUExecutionProvider"])
        work_src = folded

    try:
        model = onnx.load(str(work_src), load_external_data=False)
        initializers = {t.name for t in model.graph.initializer}
        nodes_to_exclude = [
            n.name
            for n in model.graph.node
            if n.op_type in op_types
            and (
                len(n.input) < 2
                or n.input[1] not in initializers
                or any(
                    n.name.startswith(prefix) or f"/{n.name.lstrip('/')}".startswith(prefix)
                    for prefix in exclude_prefixes
                )
            )
        ]
        if nodes_to_exclude:
            print(f"Excluding {len(nodes_to_exclude)} protected/dynamic-weight node(s)", flush=True)
        quantize_dynamic(
            str(work_src),
            str(args.output),
            weight_type=QuantType.QInt8,
            op_types_to_quantize=op_types,
            nodes_to_exclude=nodes_to_exclude or None,
        )
    finally:
        folded.unlink(missing_ok=True)

    copied = copy_metadata_props(args.input, args.output)
    if copied > 0:
        print(f"Preserved {copied} ONNX metadata prop(s)", flush=True)

    ort.InferenceSession(str(args.output), providers=["CPUExecutionProvider"])
    src_mb = args.input.stat().st_size / 1e6
    dst_mb = args.output.stat().st_size / 1e6
    msg = f"Quantized {args.input.name}: {src_mb:.2f} MB -> {dst_mb:.2f} MB"
    if args.verify_similarity:
        sim = verify_similarity(args.input, args.output)
        if sim is not None:
            cos, rms = sim
            msg += f" | cos={cos:.4f} rms_ratio={rms:.3f}"
    print(msg, flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
