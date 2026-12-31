using System.CommandLine;

namespace Mersly.DictionaryBuilder;

internal static class Program
{
    public static Task<int> Main(string[] args)
    {
        var root = new RootCommand("Build and validate offline reader dictionary import documents for Mersly.");
        root.Subcommands.Add(DictionaryBuildCommand.Create());
        root.Subcommands.Add(DictionaryBuildCommand.Create(pack: true));
        root.Subcommands.Add(ReleaseCatalog.Create(validate: false));
        root.Subcommands.Add(ReleaseCatalog.Create(validate: true));
        root.Subcommands.Add(CreateValidateRegistryCommand());
        root.Subcommands.Add(CreateListPairsCommand());
        root.Subcommands.Add(CreateFetchSourcesCommand());
        root.Subcommands.Add(CreateCheckUrlsCommand());
        return root.Parse(args).InvokeAsync();
    }

    private static Command CreateValidateRegistryCommand()
    {
        var command = new Command("validate-registry", "Validate dictionary-registry.json and print a summary.");
        var registryOption = new Option<FileInfo?>("--registry")
        {
            Description = "Path to a dictionary-registry.json file; defaults to the embedded registry."
        };
        command.Options.Add(registryOption);
        command.SetAction(async (result, _) =>
        {
            var config = result.InvocationConfiguration;
            try
            {
                var registry = await LoadRegistryAsync(result.GetValue(registryOption));
                config.Output.WriteLine(
                    $"OK: {registry.Languages.Count} language(s), {registry.Sources.Count} source(s), {registry.Pairs.Count} pair(s).");
                return 0;
            }
            catch (Exception exception) when (exception is DictionaryRegistryException or IOException or UnauthorizedAccessException)
            {
                config.Error.WriteLine($"validate-registry: {exception.Message}");
                return 1;
            }
        });
        return command;
    }

    private static Command CreateListPairsCommand()
    {
        var command = new Command("list-pairs", "List configured language pairs, sources, and licences.");
        var registryOption = new Option<FileInfo?>("--registry")
        {
            Description = "Path to a dictionary-registry.json file; defaults to the embedded registry."
        };
        command.Options.Add(registryOption);
        command.SetAction(async (result, _) =>
        {
            var config = result.InvocationConfiguration;
            try
            {
                var registry = await LoadRegistryAsync(result.GetValue(registryOption));
                foreach (var pair in registry.Pairs)
                {
                    config.Output.WriteLine(
                        $"{pair.From}-{pair.To}\tsources={string.Join(",", pair.Sources)}\tlicence={pair.Licence}");
                }
                return 0;
            }
            catch (Exception exception) when (exception is DictionaryRegistryException or IOException or UnauthorizedAccessException)
            {
                config.Error.WriteLine($"list-pairs: {exception.Message}");
                return 1;
            }
        });
        return command;
    }

    private static Command CreateFetchSourcesCommand()
    {
        var command = new Command("fetch-sources", "Download public dictionary dumps for a language pair from sources.json.");
        var pairOption = new Option<string>("--pair")
        {
            Description = "Language pair to fetch (for example zh-vi).",
            Required = true
        };
        var registryOption = new Option<FileInfo?>("--registry")
        {
            Description = "Path to dictionary-registry.json; defaults to the embedded registry."
        };
        var sourcesOption = new Option<string>("--sources")
        {
            Description = "Path to sources.json.",
            DefaultValueFactory = _ => ResolveDefaultSourcesPath()
        };
        var outDirOption = new Option<string>("--out-dir")
        {
            Description = "Output directory for downloaded dumps.",
            DefaultValueFactory = _ => Path.Combine(Path.GetTempPath(), "dict-dumps")
        };
        var mapOutOption = new Option<string?>("--map-out")
        {
            Description = "Optional JSON output path mapping <sourceKey> -> <localFilePath>."
        };
        var overrideOption = new Option<string[]?>("--url-override")
        {
            Description = "Override dump URL as <key>=<url> (repeatable, comma or newline separated).",
            AllowMultipleArgumentsPerToken = false
        };

        command.Options.Add(pairOption);
        command.Options.Add(registryOption);
        command.Options.Add(sourcesOption);
        command.Options.Add(outDirOption);
        command.Options.Add(mapOutOption);
        command.Options.Add(overrideOption);

        command.SetAction(async (result, cancellationToken) =>
        {
            var config = result.InvocationConfiguration;
            try
            {
                var registry = await LoadRegistryAsync(result.GetValue(registryOption));
                var sourcesCfg = await SourceFetcher.LoadSourcesAsync(result.GetValue(sourcesOption)!, cancellationToken);
                var overrides = SourceFetcher.ParseOverrides(result.GetValue(overrideOption));
                using var httpClient = new HttpClient { Timeout = TimeSpan.FromMinutes(10) };

                await SourceFetcher.FetchPairAsync(
                    registry,
                    sourcesCfg,
                    result.GetValue(pairOption)!,
                    result.GetValue(outDirOption)!,
                    result.GetValue(mapOutOption),
                    overrides,
                    httpClient,
                    config.Output,
                    cancellationToken);
                return 0;
            }
            catch (Exception exception) when (exception is DictionaryRegistryException or InvalidOperationException or ArgumentException or IOException or InvalidDataException or HttpRequestException)
            {
                config.Error.WriteLine($"fetch-sources: {exception.Message}");
                return 1;
            }
        });
        return command;
    }

    private static Command CreateCheckUrlsCommand()
    {
        var command = new Command("check-urls", "Check reachability of public dictionary source URLs in sources.json.");
        var sourcesOption = new Option<string>("--sources")
        {
            Description = "Path to sources.json.",
            DefaultValueFactory = _ => ResolveDefaultSourcesPath()
        };
        var summaryOption = new Option<string?>("--summary-file")
        {
            Description = "Optional file to append a Markdown report."
        };
        command.Options.Add(sourcesOption);
        command.Options.Add(summaryOption);

        command.SetAction(async (result, cancellationToken) =>
        {
            var config = result.InvocationConfiguration;
            try
            {
                var sourcesCfg = await SourceFetcher.LoadSourcesAsync(result.GetValue(sourcesOption)!, cancellationToken);
                using var httpClient = new HttpClient { Timeout = TimeSpan.FromSeconds(30) };
                await SourceFetcher.CheckUrlsAsync(
                    sourcesCfg,
                    httpClient,
                    result.GetValue(summaryOption),
                    config.Output,
                    cancellationToken);
                return 0;
            }
            catch (Exception exception) when (exception is IOException or InvalidDataException or HttpRequestException)
            {
                config.Error.WriteLine($"check-urls: {exception.Message}");
                return 1;
            }
        });
        return command;
    }

    private static string ResolveDefaultSourcesPath()
    {
        var dir = new DirectoryInfo(Directory.GetCurrentDirectory());
        while (dir is not null)
        {
            var candidate1 = Path.Combine(dir.FullName, "dictionaries", "sources.json");
            if (File.Exists(candidate1))
                return candidate1;
            var candidate2 = Path.Combine(dir.FullName, "sources.json");
            if (File.Exists(candidate2))
                return candidate2;
            dir = dir.Parent;
        }

        return Path.Combine(Directory.GetCurrentDirectory(), "dictionaries", "sources.json");
    }

    private static async Task<DictionaryRegistry> LoadRegistryAsync(FileInfo? registryFile)
    {
        if (registryFile is null)
            return DictionaryRegistry.LoadEmbedded();
        if (!registryFile.Exists)
            throw new IOException($"Registry file does not exist: {registryFile.FullName}");
        await using var stream = registryFile.OpenRead();
        return DictionaryRegistry.Load(stream);
    }
}
