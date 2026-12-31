using System.CommandLine;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Mersly.DictionaryBuilder;

internal static class ReleaseCatalog
{
    private sealed record Definition(string Pair, int Version, bool Enabled);
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web)
    {
        WriteIndented = true,
        RespectRequiredConstructorParameters = true,
        RespectNullableAnnotations = true
    };

    private static string Root()
    {
        for (var dir = new DirectoryInfo(AppContext.BaseDirectory); dir != null; dir = dir.Parent)
            if (File.Exists(Path.Combine(dir.FullName, "dictionary-registry.json")))
                return dir.FullName;
        return Path.GetFullPath("dictionaries");
    }

    private static T Read<T>(string path) =>
        JsonSerializer.Deserialize<T>(File.ReadAllText(path), Json) ?? throw new InvalidDataException(path);

    private static Definition Config(string pair)
    {
        if (!DictionaryRegistry.LoadEmbedded().Pairs.Any(p => $"{p.From}-{p.To}" == pair))
            throw new InvalidDataException("Unknown language pair.");
        var definition = Read<Definition>(Path.Combine(Root(), "catalog", "packs", pair + ".json"));
        if (definition.Pair != pair || definition.Version <= 0)
            throw new InvalidDataException($"Invalid metadata for {pair}.");
        return definition;
    }

    private static void CheckTag(string tag)
    {
        if (!Regex.IsMatch(tag, @"\Adict-v[0-9]+(?:\.[0-9]+)*\z"))
            throw new InvalidDataException("Expected a dict-v release tag.");
    }

    public static PackMetadata Build(ImportHeader header, IReadOnlyList<BuiltEntry> entries, string tag, string path)
    {
        CheckTag(tag);
        var config = Config($"{header.From}-{header.To}");
        var item = SqlitePackBuilder.Build(header, entries, config.Version, path, tag, config.Enabled);
        File.WriteAllText(path + ".sha256", $"{item.Sha256}  {Path.GetFileName(path)}\n");
        File.WriteAllText(path + ".json", JsonSerializer.Serialize(item, Json) + "\n");
        return item;
    }

    public static Command Create(bool validate)
    {
        var command = new Command(validate ? "validate" : "build-manifest");
        var file = new Option<string>(validate ? "--file" : "--out");
        var dir = new Option<string>("--dir") { Required = !validate };
        var tag = new Option<string>("--tag") { Required = true };
        command.Options.Add(file);
        command.Options.Add(dir);
        if (!validate)
            command.Options.Add(tag);
        command.SetAction(result =>
        {
            try
            {
                var path = result.GetValue(file) ?? Path.Combine(Root(), "manifest.json");
                var folder = result.GetValue(dir);
                foreach (var pair in DictionaryRegistry.LoadEmbedded().Pairs)
                    Config($"{pair.From}-{pair.To}");
                if (validate && !File.Exists(path) && result.GetValue(file) is null && folder is null)
                {
                    Console.WriteLine("Validated pair definitions. No compiled release manifest yet.");
                    return 0;
                }
                var manifest = validate ? Read<Manifest>(path) :
                    new Manifest(1, result.GetValue(tag)!, Manifest.Repo, Directory.GetFiles(folder!, "*.zip.json")
                        .Order(StringComparer.Ordinal).Select(Read<PackMetadata>).ToArray());
                Verify(manifest, folder);
                if (!validate)
                    File.WriteAllText(path, JsonSerializer.Serialize(manifest, Json) + "\n");
                Console.WriteLine($"Verified {manifest.Packs.Length} packs for {manifest.Tag}.");
                return 0;
            }
            catch (Exception ex) when (ex is InvalidDataException or IOException or JsonException)
            {
                Console.Error.WriteLine(ex.Message);
                return 1;
            }
        });
        return command;
    }

    private static void Verify(Manifest manifest, string? folder)
    {
        CheckTag(manifest.Tag);
        if (manifest.SchemaVersion != 1 || manifest.Repository != Manifest.Repo || manifest.Packs.Length == 0)
            throw new InvalidDataException("Invalid manifest header or empty catalog.");
        var seen = new HashSet<Guid>();
        foreach (var item in manifest.Packs)
        {
            var pair = $"{item.From}-{item.To}";
            var definition = Config(pair);
            if (item.Id != DictionaryPackId.ForPair(item.From, item.To) || !seen.Add(item.Id) ||
                item.Version != definition.Version || item.Enabled != definition.Enabled || item.Entries < 1 ||
                item.Format != "sqlite-v1" || !item.Archive || item.SizeBytes is <= 0 or > 134_217_728 ||
                item.UncompressedSizeBytes < item.SizeBytes || item.UncompressedSizeBytes > 268_435_456 ||
                !Regex.IsMatch(item.Sha256, @"\A[0-9a-f]{64}\z") ||
                item.Url != $"https://github.com/{Manifest.Repo}/releases/download/{manifest.Tag}/{pair}.zip")
                throw new InvalidDataException($"Invalid metadata for {pair}.");
            if (folder is null)
                continue;
            using var file = File.OpenRead(Path.Combine(folder, pair + ".zip"));
            if (file.Length != item.SizeBytes || Convert.ToHexStringLower(SHA256.HashData(file)) != item.Sha256)
                throw new InvalidDataException($"Size or checksum mismatch for {pair}.");
        }
    }
}
