using System.CommandLine;

namespace Mersly.VoiceBuilder;

internal static class Program
{
    public static Task<int> Main(string[] args)
    {
        var root = new RootCommand("Build, compile, and validate Mersly offline TTS voice model catalogs.");
        root.Subcommands.Add(CreateBuildManifestCommand());
        root.Subcommands.Add(CreateValidateCommand());
        root.Subcommands.Add(CreateBuildCommand());
        root.Subcommands.Add(CreateListModelsCommand());
        root.Subcommands.Add(CreateCheckUpdatesCommand());
        return root.Parse(args).InvokeAsync();
    }

    private static Command CreateBuildManifestCommand()
    {
        var command = new Command("build-manifest", "Compile voices/manifest.json from voices/catalog/models/*.json.");
        var voicesRootOption = VoicesRootOption();
        var checkOption = new Option<bool>("--check") { Description = "Verify manifest.json is in sync without modifying it." };
        var summaryOption = new Option<string?>("--update-from-summary") { Description = "Update matching model JSONs from a build summary.json." };
        var tagOption = new Option<string?>("--tag") { Description = "Release tag to apply with --update-from-summary." };

        command.Options.Add(voicesRootOption);
        command.Options.Add(checkOption);
        command.Options.Add(summaryOption);
        command.Options.Add(tagOption);

        command.SetAction((result, _) =>
        {
            var cfg = result.InvocationConfiguration;
            try
            {
                var root = VoicePaths.ResolveVoicesRoot(result.GetValue(voicesRootOption));
                var summaryPath = result.GetValue(summaryOption);
                var tag = result.GetValue(tagOption);
                var check = result.GetValue(checkOption);

                if (!string.IsNullOrWhiteSpace(summaryPath))
                {
                    if (check)
                        throw new InvalidOperationException("--check cannot be combined with --update-from-summary.");
                    if (string.IsNullOrWhiteSpace(tag))
                        throw new InvalidOperationException("--tag is required with --update-from-summary.");

                    var updated = ManifestCompiler.UpdateFromSummary(root, summaryPath, tag.Trim());
                    cfg.Output.WriteLine($"Updated {updated.Count} model(s) for tag '{tag.Trim()}': {string.Join(", ", updated)}");
                    return Task.FromResult(0);
                }

                if (check)
                {
                    if (!ManifestCompiler.CheckSync(root, out var message))
                    {
                        cfg.Error.WriteLine($"Error: {message}");
                        return Task.FromResult(1);
                    }

                    cfg.Output.WriteLine(message);
                    return Task.FromResult(0);
                }

                var outPath = ManifestCompiler.WriteManifest(root);
                var (_, models) = ManifestCompiler.LoadCatalog(root);
                cfg.Output.WriteLine($"Wrote {outPath} with {models.Count} model(s).");
                return Task.FromResult(0);
            }
            catch (Exception ex)
            {
                cfg.Error.WriteLine($"build-manifest: {ex.Message}");
                return Task.FromResult(1);
            }
        });
        return command;
    }

    private static Command CreateValidateCommand()
    {
        var command = new Command("validate", "Validate voice model catalog schema, manifest sync, URLs, and ONNX graphs.");
        var voicesRootOption = VoicesRootOption();
        var checkSyncOption = new Option<bool>("--check-sync") { Description = "Verify manifest.json matches catalog/models/*.json." };
        var verifyUrlsOption = new Option<bool>("--verify-urls") { Description = "Verify HTTP reachability and Content-Length." };
        var verifyOnnxOption = new Option<bool>("--verify-onnx") { Description = "Download, verify SHA-256, zip safety, and load ONNX graphs in ORT." };
        var maxDownloadMbOption = new Option<int>("--max-download-mb")
        {
            Description = "Max asset size (MB) to download for --verify-onnx.",
            DefaultValueFactory = _ => 350
        };
        var modelsOption = new Option<string[]?>("--models")
        {
            Description = "Restrict remote checks to specific model IDs.",
            AllowMultipleArgumentsPerToken = true
        };
        var filesOption = new Option<string[]?>("--files")
        {
            Description = "Restrict remote checks to changed catalog/models/*.json file paths.",
            AllowMultipleArgumentsPerToken = true
        };
        var allowNewFamilyOption = new Option<bool>("--allow-new-family") { Description = "Allow unknown engine families as warnings." };
        var summaryFileOption = new Option<string?>("--summary-file") { Description = "Append Markdown report to this file." };

        command.Options.Add(voicesRootOption);
        command.Options.Add(checkSyncOption);
        command.Options.Add(verifyUrlsOption);
        command.Options.Add(verifyOnnxOption);
        command.Options.Add(maxDownloadMbOption);
        command.Options.Add(modelsOption);
        command.Options.Add(filesOption);
        command.Options.Add(allowNewFamilyOption);
        command.Options.Add(summaryFileOption);

        command.SetAction(async (result, cancellationToken) =>
        {
            var cfg = result.InvocationConfiguration;
            try
            {
                var root = VoicePaths.ResolveVoicesRoot(result.GetValue(voicesRootOption));
                using var httpClient = new HttpClient { Timeout = TimeSpan.FromMinutes(5) };

                var outcome = await VoiceCatalogValidator.ValidateCatalogAsync(
                    root,
                    result.GetValue(checkSyncOption),
                    result.GetValue(verifyUrlsOption),
                    result.GetValue(verifyOnnxOption),
                    result.GetValue(maxDownloadMbOption),
                    result.GetValue(modelsOption),
                    result.GetValue(filesOption),
                    result.GetValue(allowNewFamilyOption),
                    result.GetValue(summaryFileOption),
                    httpClient,
                    cfg.Output,
                    cancellationToken);

                foreach (var w in outcome.Warnings)
                    cfg.Error.WriteLine($"WARNING: {w}");
                foreach (var e in outcome.Errors)
                    cfg.Error.WriteLine($"ERROR: {e}");

                if (outcome.Errors.Count > 0)
                    return 1;

                cfg.Output.WriteLine($"OK: validated {outcome.ModelCount} model(s) with 0 error(s) and {outcome.Warnings.Count} warning(s).");
                return 0;
            }
            catch (Exception ex)
            {
                cfg.Error.WriteLine($"validate: {ex.Message}");
                return 1;
            }
        });
        return command;
    }

    private static Command CreateBuildCommand()
    {
        var command = new Command("build", "Build voice model packs from declarative build recipes in catalog/models/*.json.");
        var voicesRootOption = VoicesRootOption();
        var workDirOption = new Option<string>("--work-dir")
        {
            Description = "Working directory for cache, staging, and outputs.",
            DefaultValueFactory = _ => Path.Combine(Path.GetTempPath(), "mersly-voice-build")
        };
        var onlyOption = new Option<string[]?>("--only")
        {
            Description = "Model IDs to build (defaults to all models with a build recipe).",
            AllowMultipleArgumentsPerToken = true
        };

        command.Options.Add(voicesRootOption);
        command.Options.Add(workDirOption);
        command.Options.Add(onlyOption);

        command.SetAction(async (result, cancellationToken) =>
        {
            var cfg = result.InvocationConfiguration;
            try
            {
                var root = VoicePaths.ResolveVoicesRoot(result.GetValue(voicesRootOption));
                using var httpClient = new HttpClient { Timeout = TimeSpan.FromMinutes(10) };
                await GenericVoiceBuilder.BuildAsync(
                    root,
                    result.GetValue(workDirOption)!,
                    result.GetValue(onlyOption),
                    httpClient,
                    cfg.Output,
                    cancellationToken);
                return 0;
            }
            catch (Exception ex)
            {
                cfg.Error.WriteLine($"build: {ex.Message}");
                return 1;
            }
        });
        return command;
    }

    private static Command CreateListModelsCommand()
    {
        var command = new Command("list-models", "List all models in the catalog with upstream sources and build strategies.");
        var voicesRootOption = VoicesRootOption();
        command.Options.Add(voicesRootOption);

        command.SetAction((result, _) =>
        {
            var cfg = result.InvocationConfiguration;
            try
            {
                var root = VoicePaths.ResolveVoicesRoot(result.GetValue(voicesRootOption));
                var (_, models) = ManifestCompiler.LoadCatalog(root);
                foreach (var m in models)
                {
                    var optCount = m.OptionalVoices?.Count ?? 0;
                    var buildLabel = m.Build is null ? "external" : (m.Build.Quantize is null ? "pack" : "quantize");
                    cfg.Output.WriteLine($"{m.Id}\t{m.Name}\t{m.Family}\t{string.Join(",", m.Languages)}\tbuild={buildLabel}\topt={optCount}\tupstream={m.Upstream.Url}");
                }
                return Task.FromResult(0);
            }
            catch (Exception ex)
            {
                cfg.Error.WriteLine($"list-models: {ex.Message}");
                return Task.FromResult(1);
            }
        });
        return command;
    }

    private static Command CreateCheckUpdatesCommand()
    {
        var command = new Command("check-updates", "Check curated upstream repositories for newer revisions.");
        var voicesRootOption = VoicesRootOption();
        var writeSnapshotOption = new Option<bool>("--write-snapshot") { Description = "Update voices/catalog/upstream-snapshot.json." };
        var summaryFileOption = new Option<string?>("--summary-file") { Description = "Write Markdown update report to this file." };
        var jsonOutOption = new Option<string?>("--json-out") { Description = "Write JSON snapshot report to this file." };

        command.Options.Add(voicesRootOption);
        command.Options.Add(writeSnapshotOption);
        command.Options.Add(summaryFileOption);
        command.Options.Add(jsonOutOption);

        command.SetAction(async (result, cancellationToken) =>
        {
            var cfg = result.InvocationConfiguration;
            try
            {
                var root = VoicePaths.ResolveVoicesRoot(result.GetValue(voicesRootOption));
                using var httpClient = new HttpClient { Timeout = TimeSpan.FromMinutes(2) };
                var diff = await UpstreamUpdateChecker.CheckAsync(
                    root,
                    result.GetValue(writeSnapshotOption),
                    result.GetValue(summaryFileOption),
                    result.GetValue(jsonOutOption),
                    httpClient,
                    cfg.Output,
                    cancellationToken);

                foreach (var w in diff.Warnings)
                    cfg.Error.WriteLine($"WARNING: {w}");
                return 0;
            }
            catch (Exception ex)
            {
                cfg.Error.WriteLine($"check-updates: {ex.Message}");
                return 1;
            }
        });
        return command;
    }

    private static Option<string?> VoicesRootOption()
        => new("--voices-root") { Description = "Path to the voices directory (auto-detected from cwd by default)." };
}
