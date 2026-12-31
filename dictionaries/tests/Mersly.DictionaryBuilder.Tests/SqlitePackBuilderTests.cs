using System.IO.Compression;
using System.Security.Cryptography;
using Microsoft.Data.Sqlite;

namespace Mersly.DictionaryBuilder.Tests;

public class SqlitePackBuilderTests
{
    [Fact]
    public void ArchiveMatchesTheCatalogAndPreservesInflections()
    {
        var folder = Directory.CreateTempSubdirectory();
        try
        {
            var header = new ImportHeader("en", "vi", "CC", "https://example.org", DictionaryRegistry.LoadEmbedded().Language("en"),
                [new(1, "test", "Test", "", "", "", "", "", "")]);
            var word = BuildEntry.Create("think");
            word.Forms.Add(new("thought", "inflection"));
            word.Groups.Add(new("verb", [new("nghĩ", "vi", [])]));
            var zip = Path.Combine(folder.FullName, "en-vi.zip");
            var pack = SqlitePackBuilder.Build(header, [new(word, 1)], 3, zip, "dict-v1", true);
            Assert.Equal(new Guid("0fa69d94-da6a-5412-8fb0-e8a02562ec88"), pack.Id);
            Assert.Equal(pack.Id, DictionaryPackId.ForPair("EN", "VI"));
            Assert.Equal(Convert.ToHexStringLower(SHA256.HashData(File.ReadAllBytes(zip))), pack.Sha256);
            Assert.Equal(new FileInfo(zip).Length, pack.SizeBytes);
            using var archive = ZipFile.OpenRead(zip);
            var file = Assert.Single(archive.Entries);
            Assert.Equal("en-vi.sqlite", file.FullName);
            Assert.Equal(pack.UncompressedSizeBytes, file.Length);
            var path = Path.Combine(folder.FullName, file.Name);
            file.ExtractToFile(path);
            using var db = new SqliteConnection($"Data Source={path};Pooling=False;Mode=ReadOnly");
            db.Open();
            using var query = db.CreateCommand();
            query.CommandText = "SELECT value FROM meta WHERE key='pack_id'";
            Assert.Equal(pack.Id.ToString(), query.ExecuteScalar());
            query.CommandText = "SELECT kind FROM lookup_key WHERE norm='thought'";
            Assert.Equal(2L, query.ExecuteScalar());
        }
        finally
        {
            folder.Delete(true);
        }
    }
}
