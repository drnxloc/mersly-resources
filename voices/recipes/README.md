# Voice Build Recipes

Most voice models should be defined declaratively right inside `voices/catalog/models/<model-id>.json` using the `upstream` and `build` blocks so `Mersly.VoiceBuilder` can fetch, merge CSVs, split optional voices, run generic INT8 quantization (`voices/scripts/quantize_onnx.py`), verify ONNX Runtime loading, and zip deterministically without adding new scripts.

Use this folder only when a model needs custom pre-processing or export notes that cannot yet be expressed via the declarative `build` schema.

## Guidelines

1. Pin every upstream Hugging Face revision (commit SHA) and every external URL so builds remain reproducible.
2. Keep vocoder / audio reconstruction blocks (such as `/dec/`, `/dp/`, `/decoder/generator/`, `codec_decoder`, `duration_predictor`) in FP32 when quantizing to INT8 so audio stays clean without buzzing artifacts.
3. Confirm upstream weights and datasets allow open redistribution under their declared licenses (MIT, Apache-2.0, CC BY, etc.).

Never commit `.onnx`, `.zip`, or `.wav` binaries to this directory.
