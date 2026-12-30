# Contributing to Mersly Resources

Thank you for helping expand Mersly's open offline TTS voices and reader dictionaries!
Every contribution goes through Pull Request review and automated verification on GitHub Actions.

## 1. Contributing a Voice Model Pack (Schema-Driven)

Each model lives in its own file under `voices/catalog/models/<model-id>.json` so parallel PRs do not conflict.
Adding a new model in a supported family requires **zero code changes** (no C# or Python edits).

1. Host your open-licensed ONNX model archive (`.zip`) or files on **Hugging Face** or **GitHub Releases** (allowlisted hosts: `github.com`, `api.github.com`, `raw.githubusercontent.com`, `objects.githubusercontent.com`, `release-assets.githubusercontent.com`, `huggingface.co`, `cdn-lfs.huggingface.co`, `cas-bridge.xethub.hf.co`).
2. Create `voices/catalog/models/<model-id>.json` matching `voices/schemas/model.schema.json`:
   - `id`: 1 to 64 chars matching `[A-Za-z0-9._-]`, no `..`, must match filename stem.
   - `family`: one of `piper`, `kokoro`, `piper-en`, `kokoro-en`, `vieneu`, `vieneu-turbo`, `zerotts`, `supertonic`, `vifasttts`.
   - `name`: display name shown in clients (for example `NghiTTS`, `Piper TTS`, `Kokoro TTS`).
   - `summary`: short localized map shown in the app engine list (`<= 200` chars per locale).
   - `description`: concise localized map (`<= 1000` chars per locale) describing the pack without repeating structured fields such as `upstream` or `license`.
   - `upstream`: required object identifying the original GitHub or Hugging Face repository (`sourceType`, `repository`, `revision`, `url`, optional `projectUrl`). Stripped from compiled `voices/manifest.json`.
   - `build` (optional): declarative build recipe executed by `Mersly.VoiceBuilder` (`outputArchive`, `baseArchive`, `assets`, `csvMerges`, `splitVoices`, `quantize`, `optionalSourcesFromModel`). Stripped from compiled `voices/manifest.json`.
   - `files`: non-empty list with safe relative `path`, exact `sizeBytes`, lowercase 64-char hex `sha256`, and `https://` URL (no credentials).
   - Note: `voices/manifest.json` supports at most 20 models total.
3. Regenerate `voices/manifest.json` and validate locally:
   ```bash
   dotnet run --project voices/src/Mersly.VoiceBuilder -- build-manifest
   dotnet run --project voices/src/Mersly.VoiceBuilder -- validate --check-sync --verify-urls --models <model-id>
   ```
4. Optional deep check (downloads, verifies SHA-256 + zip safety, and loads every `.onnx` graph with C# `Microsoft.ML.OnnxRuntime`):
   ```bash
   dotnet run --project voices/src/Mersly.VoiceBuilder -- validate --verify-onnx --models <model-id>
   ```

## 2. Contributing an Optional Voice to an Existing Pack

1. Edit the model's file under `voices/catalog/models/<model-id>.json`.
2. Add an entry to `optionalVoices` (`id`, `name`, optional `region` in `bac`/`trung`/`nam`, non-empty `files`).
3. Run `build-manifest` and `validate --check-sync --verify-urls --models <model-id>`.

## 3. Contributing a Dictionary Source or Language Pair

Dictionary metadata and builder source code live under `dictionaries/`:

- **New source in an existing format** (`cedict`, `fvdp`, `kaikki`, `jmdict`, `krdict`):
  1. Add an entry to `sources` in `dictionaries/dictionary-registry.json`.
  2. Add a download entry to `dictionaries/sources.json` if a direct public URL exists.
- **New language pair**:
  1. Add an entry to `pairs` in `dictionaries/dictionary-registry.json` referencing existing source keys in priority order.
  2. Confirm licence compatibility across all combined sources.
- **New dump format**:
  1. Implement `IDictionarySourceAdapter` in `dictionaries/src/Mersly.DictionaryBuilder/`.
  2. Register it in `IDictionarySourceAdapter.cs`.
  3. Add unit tests and minimal fixture files under `dictionaries/tests/Mersly.DictionaryBuilder.Tests/`.

Validate locally before opening a PR:

```bash
dotnet test Mersly.Resources.slnx
dotnet run --project dictionaries/src/Mersly.DictionaryBuilder -- validate-registry
dotnet run --project dictionaries/src/Mersly.DictionaryBuilder -- list-pairs
```

## 4. Contributing a New TTS Engine Runner

All ONNX TTS runners live in the standalone Kotlin Multiplatform library under `runners/` (`com.mersly.resources:mersly-tts-runners`, package `com.mersly.tts`).

1. Add a new subpackage under `runners/src/commonMain/kotlin/com/mersly/tts/<family>/` implementing `VoiceModel`.
2. Register the family (and optional pack aliases) in `TtsRunnerRegistry.kt`.
3. Add unit tests under `runners/src/commonTest/kotlin/com/mersly/tts/<family>/`.
4. Run `(cd runners && ./gradlew jvmTest)` (and `iosSimulatorArm64Test` on macOS).
5. Publish a new version to GitHub Packages by pushing a `runners-v<version>` tag or triggering `publish-runners.yml`.

In the main Mersly monorepo, `ai/runners` is only a gitignored symlink to `runners/` for convenient navigation and editing; the two repositories build independently. To test local runner changes against `mobile/`, run `(cd runners && ./gradlew publishToMavenLocal)`. CI and external builds pull published Maven artifacts from GitHub Packages.

## Automated CI Checks (GitHub Actions)

Every pull request automatically runs read-only checks on free Ubuntu runners:

- **Voices job**: syntax-checks `voices/scripts/quantize_onnx.py`, runs `Mersly.VoiceBuilder.Tests`, checks `voices/manifest.json` sync, checks HTTP 200 and `Content-Length` for changed models, and downloads/verifies SHA-256 + zip safety + ONNX Runtime CPU loadability (up to 350 MB per file).
- **Dictionaries job**: runs `Mersly.DictionaryBuilder.Tests` and validates `dictionaries/dictionary-registry.json`.
- **Runners job**: runs `./gradlew jvmTest` in `runners/`.
- **Weekly health check**: verifies all voice asset URLs and dictionary source URLs stay reachable.

## Style Note

Please avoid middle dots and long dashes (em-dash/en-dash) in docs, summaries, descriptions, and UI strings. Use plain hyphens (`-`), commas, slashes, or parentheses instead.
