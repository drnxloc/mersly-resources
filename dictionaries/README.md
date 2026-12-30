# Mersly Dictionaries

Offline dictionary builder (`Mersly.DictionaryBuilder`), source fetcher, language/source registry, and public dump recipes for Mersly reader dictionary packs. 100% C# (.NET 11).

## Layout

- `dictionary-registry.json`: languages, sources, adapters, licences, and language pairs.
- `sources.json`: public download URLs used by `mersly-dict fetch-sources` and GitHub Actions.
- `schemas/dictionary-registry.schema.json`: JSON Schema for validating editor edits to `dictionary-registry.json`.
- `src/Mersly.DictionaryBuilder/`: standalone .NET 11 CLI (`mersly-dict`) with `build`, `fetch-sources`, `check-urls`, `validate-registry`, and `list-pairs`.
- `tests/Mersly.DictionaryBuilder.Tests/`: xUnit unit tests and fixtures for all adapters, inflectors, registry rules, source fetcher, and deterministic output.

## Commands

Run from the repository root:

```bash
# Run unit tests
dotnet test dictionaries/Mersly.DictionaryBuilder.slnx

# Validate registry and list pairs
dotnet run --project dictionaries/src/Mersly.DictionaryBuilder -- validate-registry
dotnet run --project dictionaries/src/Mersly.DictionaryBuilder -- list-pairs

# Check source dump URLs
dotnet run --project dictionaries/src/Mersly.DictionaryBuilder -- check-urls

# Download dumps and build a pair locally (example: zh-vi)
dotnet run --project dictionaries/src/Mersly.DictionaryBuilder -- fetch-sources --pair zh-vi --out-dir /tmp/dict-dumps --map-out /tmp/dict-dumps/map.json
dotnet run --project dictionaries/src/Mersly.DictionaryBuilder -- build \
  --pair zh-vi \
  --source cvdict=/tmp/dict-dumps/CVDICT.u8 --snapshot cvdict=2026-12-30 \
  --source cc-cedict=/tmp/dict-dumps/cedict_ts.u8.gz --snapshot cc-cedict=2026-12-30 \
  --out /tmp/zh-vi.jsonl.gz
```

The generated `.jsonl.gz` is uploaded to the Mersly API with:

```bash
just cli dictionary import --file /tmp/zh-vi.jsonl.gz --api-url https://<api-origin>
```

## Licences and Attribution

Every source keeps its original licence and attribution inside the built import document header and the resulting SQLite pack's `source` table. Confirm that all sources combined in a pair are licence-compatible with the pair's declared `licence` before submitting a PR.
