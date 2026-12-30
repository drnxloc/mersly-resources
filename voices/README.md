# Mersly Voices

Schema-driven offline TTS voice catalog, compiler, validator, and generic pack builder (`Mersly.VoiceBuilder`).

## Layout

- `catalog/config.json`: manifest schema version, current release tag, repository slug, and display order.
- `catalog/models/<id>.json`: one file per voice model containing runtime metadata (`name`, `summary`, `description`, `files`, `optionalVoices`), `upstream` origin repository, and optional declarative `build` recipe.
- `catalog/upstream-snapshot.json`: latest observed commit SHA and live voice snapshot for curated upstream repositories, updated by `check-updates --write-snapshot`.
- `manifest.json`: compiled runtime catalog consumed by Mersly backend and mobile (omits `upstream` and `build`).
- `schemas/model.schema.json`: JSON Schema for editing `catalog/models/*.json`.
- `src/Mersly.VoiceBuilder/`: .NET 11 CLI (`mersly-voice`) for `build-manifest`, `validate`, `build`, `list-models`, and `check-updates`.
- `tests/Mersly.VoiceBuilder.Tests/`: xUnit unit tests.
- `scripts/quantize_onnx.py`: thin generic PEP 723 helper (~110 lines) called by `Mersly.VoiceBuilder` only for `onnxruntime.quantization.quantize_dynamic` (no hardcoded model logic).

## Commands

```bash
dotnet test voices/Mersly.VoiceBuilder.slnx
dotnet run --project voices/src/Mersly.VoiceBuilder -- build-manifest
dotnet run --project voices/src/Mersly.VoiceBuilder -- check-updates --write-snapshot
dotnet run --project voices/src/Mersly.VoiceBuilder -- validate --check-sync --verify-urls
dotnet run --project voices/src/Mersly.VoiceBuilder -- list-models
dotnet run --project voices/src/Mersly.VoiceBuilder -- build --only piper-en
```
