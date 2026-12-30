## Summary

Describe what you are adding or updating.

## Contribution Type

- [ ] New voice model (`voices/catalog/models/<id>.json`)
- [ ] Optional voice added to an existing model
- [ ] Declarative voice build recipe / `Mersly.VoiceBuilder` change
- [ ] Dictionary source or language pair (`dictionaries/dictionary-registry.json`)
- [ ] Dictionary builder adapter / code change (`dictionaries/src/Mersly.DictionaryBuilder/`)
- [ ] Documentation or CI workflow update

## Checklist

### Voices (if applicable)
- [ ] `upstream` points to the original open-source GitHub or Hugging Face repository
- [ ] Both `summary` (short app label, <= 200 chars) and `description` (full text with upstream origin, <= 1000 chars) are filled
- [ ] Download URLs use HTTPS on an allowlisted host (GitHub Releases / Hugging Face)
- [ ] `sizeBytes` and 64-char `sha256` match the hosted asset exactly
- [ ] Ran `dotnet run --project voices/src/Mersly.VoiceBuilder -- build-manifest` and committed updated `voices/manifest.json`
- [ ] Ran `dotnet run --project voices/src/Mersly.VoiceBuilder -- validate --check-sync --verify-urls`

### Dictionaries (if applicable)
- [ ] Upstream source, URL, licence, and attribution are accurate and licence-compatible for the pair
- [ ] Ran `dotnet test dictionaries/Mersly.DictionaryBuilder.slnx`
- [ ] Ran `dotnet run --project dictionaries/src/Mersly.DictionaryBuilder -- validate-registry`

### General
- [ ] No large binary artifacts (`.onnx`, `.zip`, `.wav`, `.jsonl.gz`, `.sqlite`) committed to git
