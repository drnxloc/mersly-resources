using System.CommandLine;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text.RegularExpressions;

namespace Mersly.DictionaryBuilder;

internal static partial class DictionaryBuildCommand
{
    [GeneratedRegex("^[A-Za-z0-9._-]{1,40}$")]
    private static partial Regex SnapshotLabel();

    public static Command Create(bool pack = false)
    {
        var command = new Command(
            pack ? "build-pack" : "build",
            pack ? "Build a SQLite release archive." : "Build a debug dictionary document.");
        var tag = new Option<string>("--tag") { Required = true };
        if (pack)
            command.Options.Add(tag);
        var pair = new Option<string>("--pair") { Description = "Language pair as <from>-<to>, for example zh-vi.", Required = true };
        var sources = new Option<string[]>("--source")
        {
            Description = "A pair source and its dump file as <key>=<path>; repeat for every source of the pair. A .gz path is read through gzip.",
            Arity = ArgumentArity.OneOrMore,
            AllowMultipleArgumentsPerToken = false
        };
        var snapshots = new Option<string[]>("--snapshot")
        {
            Description = "A label for the dump's snapshot as <key>=<label>; repeat for every source.",
            Arity = ArgumentArity.OneOrMore,
            AllowMultipleArgumentsPerToken = false
        };
        var output = new Option<string>("--out") { Description = pack ? "Output path ending in .zip." : "Output path ending in .jsonl.gz.", Required = true };
        var registryPath = new Option<FileInfo?>("--registry") { Description = "Registry JSON file; defaults to the built-in registry." };
        command.Options.Add(pair);
        command.Options.Add(sources);
        command.Options.Add(snapshots);
        command.Options.Add(output);
        command.Options.Add(registryPath);
        command.SetAction(async (result, cancellationToken) =>
        {
            var configuration = result.InvocationConfiguration;
            try
            {
                var line = await RunAsync(
                    result.GetValue(pair)!,
                    result.GetValue(sources) ?? [],
                    result.GetValue(snapshots) ?? [],
                    result.GetValue(output)!,
                    result.GetValue(registryPath),
                    pack ? result.GetValue(tag) : null,
                    configuration.Output,
                    cancellationToken);
                configuration.Output.WriteLine(line);
                return 0;
            }
            catch (Exception exception) when (exception is DictionaryRegistryException or DictionaryBuildException or InvalidDataException or IOException or UnauthorizedAccessException)
            {
                configuration.Error.WriteLine($"dictionary build: {exception.Message}");
                return 1;
            }
        });
        return command;
    }

    private static readonly string[] ZipDumpExtensions = [".xml", ".txt", ".u8", ".jsonl", ".dict"];

    internal static async Task ReadSourceFileAsync(
        string path,
        IDictionarySourceAdapter adapter,
        SourceSettings settings,
        SourceReport report,
        List<BuildEntry> entries,
        CancellationToken cancellationToken)
    {
        if (path.EndsWith(".zip", StringComparison.OrdinalIgnoreCase))
        {
            using var archive = ZipFile.OpenRead(path);
            var zipEntries = archive.Entries
                .Where(e => !string.IsNullOrEmpty(e.Name)
                    && ZipDumpExtensions.Any(ext => e.Name.EndsWith(ext, StringComparison.OrdinalIgnoreCase)))
                .OrderBy(e => e.FullName, StringComparer.Ordinal)
                .ToArray();
            if (zipEntries.Length == 0)
                throw new InvalidDataException($"The zip source {Path.GetFileName(path)} contains no readable dump files.");

            foreach (var zipEntry in zipEntries)
            {
                await using var entryStream = zipEntry.Open();
                await foreach (var entry in adapter.ReadAsync(entryStream, settings, report, cancellationToken))
                    entries.Add(entry);
            }

            return;
        }

        await using var file = File.OpenRead(path);
        await using Stream stream = path.EndsWith(".gz", StringComparison.OrdinalIgnoreCase)
            ? new GZipStream(file, CompressionMode.Decompress)
            : file;
        await foreach (var entry in adapter.ReadAsync(stream, settings, report, cancellationToken))
            entries.Add(entry);
    }

    private static async Task<string> RunAsync(
        string pairText,
        string[] sourceArguments,
        string[] snapshotArguments,
        string outputPath,
        FileInfo? registryFile,
        string? tag,
        TextWriter output,
        CancellationToken cancellationToken)
    {
        DictionaryRegistry registry;
        if (registryFile is null)
        {
            registry = DictionaryRegistry.LoadEmbedded();
        }
        else
        {
            if (!registryFile.Exists)
                throw new DictionaryBuildException($"The registry file {registryFile.FullName} does not exist.");
            await using var stream = registryFile.OpenRead();
            registry = DictionaryRegistry.Load(stream);
        }

        var registryPair = registry.Pairs.FirstOrDefault(item => $"{item.From}-{item.To}" == pairText.Trim().ToLowerInvariant())
            ?? throw new DictionaryBuildException(
                $"Unknown pair '{pairText}'. Known pairs: {string.Join(", ", registry.Pairs.Select(item => $"{item.From}-{item.To}"))}.");

        var paths = KeyValues(sourceArguments, "--source");
        var labels = KeyValues(snapshotArguments, "--snapshot");
        foreach (var key in paths.Keys.Concat(labels.Keys).Distinct())
        {
            if (!registryPair.Sources.Contains(key))
                throw new DictionaryBuildException($"'{key}' is not a source of {pairText}. Sources: {string.Join(", ", registryPair.Sources)}.");
        }

        foreach (var key in registryPair.Sources)
        {
            if (!paths.ContainsKey(key))
                throw new DictionaryBuildException($"Missing --source {key}=<path>.");
            if (!labels.TryGetValue(key, out var label))
                throw new DictionaryBuildException($"Missing --snapshot {key}=<label>.");
            if (!SnapshotLabel().IsMatch(label))
                throw new DictionaryBuildException($"The snapshot label '{label}' for {key} must match [A-Za-z0-9._-]{{1,40}}.");
            if (!File.Exists(paths[key]))
                throw new DictionaryBuildException($"The file for source {key} does not exist: {paths[key]}");
        }

        if (tag is not null && Path.GetFileName(outputPath) != $"{registryPair.From}-{registryPair.To}.zip")
            throw new DictionaryBuildException("--out must end in <pair>.zip.");
        if (tag is null && !outputPath.EndsWith(".jsonl.gz", StringComparison.Ordinal))
            throw new DictionaryBuildException("--out must end with .jsonl.gz.");

        var fromLanguage = registry.Language(registryPair.From);
        var builderSources = new List<BuilderSource>();
        foreach (var key in registryPair.Sources)
        {
            var registrySource = registry.Source(key);
            var path = paths[key];
            var hash = await HashAsync(path, cancellationToken);
            var report = new SourceReport();
            var entries = new List<BuildEntry>();
            var settings = new SourceSettings(registryPair.From, registryPair.To, registrySource.Options);
            var adapter = SourceAdapters.All[registrySource.Adapter];
            await ReadSourceFileAsync(path, adapter, settings, report, entries, cancellationToken);

            CheckTolerance(key, report, entries.Count);
            await output.WriteLineAsync($"dictionary build: source={key} read={report.Read} kept={entries.Count} skipped={report.Skipped}");
            builderSources.Add(new BuilderSource(registrySource, labels[key], hash, entries, report));
        }

        var built = PackDocumentBuilder.Build(registryPair, fromLanguage, builderSources);
        var header = new ImportHeader(
            registryPair.From,
            registryPair.To,
            registryPair.Licence,
            registryPair.LicenceUrl,
            fromLanguage,
            built.Sources);

        if (tag is not null)
        {
            var metadata = ReleaseCatalog.Build(header, built.Entries, tag, outputPath);
            return $"Built {metadata.From}-{metadata.To}, entries={metadata.Entries}, sha256={metadata.Sha256}";
        }

        var temporary = outputPath + ".tmp";
        try
        {
            await using (var stream = File.Create(temporary))
                ImportDocumentWriter.Write(stream, header, built.Entries);
            File.Move(temporary, outputPath, overwrite: true);
        }
        finally
        {
            if (File.Exists(temporary))
                File.Delete(temporary);
        }

        var outputHash = await HashAsync(outputPath, cancellationToken);
        return $"dictionary build: pair={registryPair.From}-{registryPair.To} entries={built.Entries.Count} out={outputPath} sha256={outputHash}";
    }

    private static void CheckTolerance(string key, SourceReport report, int kept)
    {
        if (report.Read == 0 || kept == 0)
            throw new DictionaryBuildException($"source {key} yielded no entries.");
        if (report.Skipped * 10 > report.Read)
        {
            throw new DictionaryBuildException(
                $"source {key} skipped {report.Skipped} of {report.Read} records. First reasons: {string.Join(" | ", report.Reasons)}");
        }
    }

    private static Dictionary<string, string> KeyValues(string[] arguments, string option)
    {
        var values = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var argument in arguments)
        {
            var index = argument.IndexOf('=');
            if (index <= 0 || index == argument.Length - 1)
                throw new DictionaryBuildException($"{option} expects <key>=<value>, got '{argument}'.");
            var key = argument[..index];
            if (!values.TryAdd(key, argument[(index + 1)..]))
                throw new DictionaryBuildException($"{option} {key} is given more than once.");
        }

        return values;
    }

    private static async Task<string> HashAsync(string path, CancellationToken cancellationToken)
    {
        await using var stream = File.OpenRead(path);
        return Convert.ToHexStringLower(await SHA256.HashDataAsync(stream, cancellationToken));
    }
}
