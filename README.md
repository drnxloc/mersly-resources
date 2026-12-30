# Mersly Resources

Open-source repository for Mersly's offline **TTS voice models** and **reader dictionary builder**.
All catalog tooling, validation, packing, and dictionary building are unified in one C# (.NET 11) solution (`Mersly.Resources.slnx`), with a single thin generic Python helper (`voices/scripts/quantize_onnx.py`) for ONNX `quantize_dynamic`.

## Repository Layout

- `Mersly.Resources.slnx`: unified .NET 11 solution containing both `Mersly.VoiceBuilder` and `Mersly.DictionaryBuilder` (plus unit tests).
- `runners/`: standalone Kotlin Multiplatform ONNX TTS runner library (`com.mersly.resources:mersly-tts-runners`) supporting `jvm`, `iosArm64`, and `iosSimulatorArm64` with all 9 families (`piper`, `kokoro`, `piper-en`, `kokoro-en`, `vieneu`, `vieneu-turbo`, `zerotts`, `supertonic`, `vifasttts`).
- `voices/`: schema-driven voice catalog (`voices/catalog/models/*.json` with `upstream` + declarative `build` recipes), compiled `voices/manifest.json`, `Mersly.VoiceBuilder` CLI (`mersly-voice`), JSON Schema, and `voices/scripts/quantize_onnx.py`.
- `dictionaries/`: standalone `Mersly.DictionaryBuilder` CLI (`mersly-dict`: `build`, `fetch-sources`, `check-urls`, `validate-registry`, `list-pairs`), `dictionary-registry.json`, `sources.json`, and unit tests.
- `.github/workflows/`: automated PR validation, voice builds, dictionary pack builds, Kotlin runner publishing to GitHub Packages, and weekly URL health checks running on free public-repo GitHub Actions runners.

## Current Voice Models

The unified catalog is published at `voices/manifest.json` (raw URL: `https://raw.githubusercontent.com/drnxloc/mersly-resources/main/voices/manifest.json`).

| ID | Name | Family | Languages | Size (base) | License | Summary |
| --- | --- | --- | --- | --- | --- | --- |
| `piper-vi` | NghiTTS | `piper` | `vi` | ~69 MB (+22 optional) | MIT | Fast & lightweight (INT8+FP32) |
| `piper-vi-original` | NghiTTS | `piper` | `vi` | ~223 MB (+22 optional) | MIT | Fast & crystal clear (FP32) |
| `kokoro-vi` | Kokoro TTS | `kokoro` | `vi` | ~106 MB | Apache-2.0 | Warm & natural (INT8+FP32) |
| `kokoro-vi-original` | Kokoro TTS | `kokoro` | `vi` | ~288 MB | Apache-2.0 | Warm & crisp (FP32) |
| `piper-en` | Piper TTS | `piper-en` | `en` | ~35 MB | MIT | Fast & lightweight (INT8+FP32) |
| `piper-en-original` | Piper TTS | `piper-en` | `en` | ~113 MB | MIT | Fast & crystal clear (FP32) |
| `kokoro-en` | Kokoro TTS | `kokoro-en` | `en` | ~111 MB | Apache-2.0 | Smooth & natural (INT8+FP32) |
| `kokoro-en-original` | Kokoro TTS | `kokoro-en` | `en` | ~293 MB | Apache-2.0 | Smooth & crisp (FP32) |
| `vieneu-nano` | VieNeu v3 Nano | `vieneu` | `vi`, `en` | ~135 MB | Apache-2.0 | Balanced & bilingual (INT8+FP32) |
| `vieneu-nano-original` | VieNeu v3 Nano | `vieneu` | `vi`, `en` | ~265 MB | Apache-2.0 | Crisp & bilingual (FP32) |
| `vieneu-turbo` | VieNeu v3 Turbo | `vieneu-turbo` | `vi`, `en` | ~161 MB | Apache-2.0 | Rich & lifelike |
| `zerotts` | ZeroTTS | `zerotts` | `vi`, `en` | ~267 MB | MIT | Expressive storytelling (INT8) |
| `zerotts-original` | ZeroTTS | `zerotts` | `vi`, `en` | ~799 MB | MIT | Studio-grade storytelling (FP32) |
| `korva-vi` | KorvaTTS | `supertonic` | `vi`, `en` | ~147 MB | Apache-2.0 | Code-switching & lightweight (INT8+FP32, disabled pending runner) |
| `korva-vi-original` | KorvaTTS | `supertonic` | `vi`, `en` | ~353 MB | Apache-2.0 | Code-switching & studio crisp (FP32, disabled pending runner) |
| `supertonic-3` | Supertonic 3 | `supertonic` | 31 languages | ~146 MB | OpenRAIL-M | 31 languages & fast (INT8+FP32, disabled pending runner) |
| `supertonic-3-original` | Supertonic 3 | `supertonic` | 31 languages | ~354 MB | OpenRAIL-M | 31 languages & studio crisp (FP32, disabled pending runner) |
| `vifasttts-vi` | ViFastTts | `vifasttts` | `vi` | ~56 MB | CC-BY-NC-4.0 | Ultra-fast Vietnamese (INT8+FP32, research only, disabled pending runner) |
| `vifasttts-vi-original` | ViFastTts | `vifasttts` | `vi` | ~76 MB | CC-BY-NC-4.0 | Ultra-fast FP32 (research only, disabled pending runner) |

Each model JSON declares both `summary` (short localized subtitle shown in app lists) and `description` (concise localized description of the pack without repeating structured fields such as `upstream` or `license`).

## Current Dictionary Pairs

Defined in `dictionaries/dictionary-registry.json`:

| Pair | Sources | Licence |
| --- | --- | --- |
| `en-vi` | `fvdp-en-vi`, `kaikki-viwikt-en-vi` | GPL-3.0-or-later |
| `vi-en` | `fvdp-vi-en`, `kaikki-vi-en` | GPL-3.0-or-later |
| `en-en` | `kaikki-simple-en-en` | CC BY-SA 4.0 |
| `vi-vi` | `kaikki-viwikt-vi-vi` | CC BY-SA 4.0 |
| `zh-vi` | `cvdict`, `cc-cedict` | CC BY-SA 4.0 |
| `ja-vi` | `jmdict` | CC BY-SA 4.0 |
| `ko-vi` | `krdict`, `kaikki-ko-en` | CC BY-SA 4.0 |

## Common Commands

```bash
# Kotlin TTS runners
(cd runners && ./gradlew jvmTest)
(cd runners && ./gradlew iosSimulatorArm64Test) # macOS

# Run real ONNX synthesis check against downloaded models-v7 archives
MERSLY_TEST_MODELS_DIR=/path/to/models-v7 ./gradlew -p runners jvmTest --tests "*RealModelSynthesisTest" --rerun-tasks

# Run all tests (voices + dictionaries)
dotnet test Mersly.Resources.slnx

# Voices
dotnet run --project voices/src/Mersly.VoiceBuilder -- build-manifest
dotnet run --project voices/src/Mersly.VoiceBuilder -- validate --check-sync --verify-urls
dotnet run --project voices/src/Mersly.VoiceBuilder -- build --only piper-en
dotnet run --project voices/src/Mersly.VoiceBuilder -- list-models

# Dictionaries
dotnet run --project dictionaries/src/Mersly.DictionaryBuilder -- validate-registry
dotnet run --project dictionaries/src/Mersly.DictionaryBuilder -- list-pairs
dotnet run --project dictionaries/src/Mersly.DictionaryBuilder -- fetch-sources --pair zh-vi --out-dir /tmp/dict-dumps --map-out /tmp/dict-dumps/map.json
```

## Contributing

Contributions are welcome via Pull Request! See [CONTRIBUTING.md](CONTRIBUTING.md) for schema-driven guides covering voice models, optional voices, build recipes, dictionary sources, and language pairs.

## Licenses

- Repository C# source code, helper script, schemas, catalog metadata, workflows, and documentation are licensed under the [MIT License](LICENSE).
- Prebuilt voice weights, lexicons, dictionary packs, and upstream datasets remain under the individual open licenses declared in `voices/catalog/models/*.json` and `dictionaries/dictionary-registry.json`.
