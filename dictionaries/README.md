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

The JSON Lines document is for debugging. Use the same sources with `build-pack --tag dict-v1 --out /tmp/packs/zh-vi.zip` in a dedicated output directory. Set each pair's positive version and enabled flag in `catalog/packs`. Increment the version when the data changes.

```bash
dotnet run --project dictionaries/src/Mersly.DictionaryBuilder -- build-manifest --dir /tmp/packs --tag dict-v1
dotnet run --project dictionaries/src/Mersly.DictionaryBuilder -- validate --dir /tmp/packs
```

For each pair the workflow uploads the archive, checksum and metadata and merges the other pairs on that tag. Run one pair at a time. Supply the licensed KRDict XML export through the source override. After verifying all seven assets, download the release manifest into `dictionaries/manifest.json` and commit it for remote sync. Without release data, plain `validate` checks the definitions only.

## Licences and Attribution

Every source keeps its original licence and attribution inside the built import document header and the resulting SQLite pack's `source` table. Confirm that all sources combined in a pair are licence-compatible with the pair's declared `licence` before submitting a PR.
