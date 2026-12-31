using System.Globalization;
using System.IO.Compression;
using System.Security.Cryptography;
using Microsoft.Data.Sqlite;

namespace Mersly.DictionaryBuilder;

internal static class SqlitePackBuilder
{
    public static PackMetadata Build(ImportHeader document, IReadOnlyList<BuiltEntry> entries, int version,
        string output, string tag, bool enabled)
    {
        if (entries.Count == 0 || version < 1)
            throw new InvalidDataException("A pack needs entries and a positive version.");
        var pair = $"{document.From}-{document.To}";
        var id = DictionaryPackId.ForPair(document.From, document.To);
        var path = output + ".sqlite.tmp";
        var temp = output + ".tmp";
        try
        {
            File.Delete(path);
            WriteDatabase(path, document, entries, id, version);
            var size = new FileInfo(path).Length;
            if (size > 268_435_456)
                throw new InvalidDataException("SQLite exceeds 256 MiB.");
            using (var archive = new ZipArchive(File.Create(temp), ZipArchiveMode.Create))
            {
                var file = archive.CreateEntry($"{pair}.sqlite", CompressionLevel.Optimal);
                file.LastWriteTime = new DateTimeOffset(2000, 1, 1, 0, 0, 0, TimeSpan.Zero);
                using var stream = file.Open();
                using var input = File.OpenRead(path);
                input.CopyTo(stream);
            }
            var length = new FileInfo(temp).Length;
            if (length > 134_217_728)
                throw new InvalidDataException("ZIP exceeds 128 MiB.");
            string sha;
            using (var stream = File.OpenRead(temp))
                sha = Convert.ToHexStringLower(SHA256.HashData(stream));
            File.Move(temp, output, true);
            return new(id, document.From, document.To, entries.Count, version, "sqlite-v1", true, length, size,
                sha, $"https://github.com/{Manifest.Repo}/releases/download/{tag}/{pair}.zip", DateTimeOffset.UtcNow, enabled);
        }
        finally
        {
            File.Delete(path);
            File.Delete(temp);
        }
    }

    private static void WriteDatabase(string path, ImportHeader document, IReadOnlyList<BuiltEntry> entries, Guid id, int version)
    {
        using var connection = new SqliteConnection(new SqliteConnectionStringBuilder
        {
            DataSource = path,
            Mode = SqliteOpenMode.ReadWriteCreate,
            Pooling = false
        }.ToString());
        connection.Open();

        SqliteTransaction? transaction = null;
        Execute("PRAGMA journal_mode=DELETE; PRAGMA page_size=4096; PRAGMA user_version=1;");
        using var scope = connection.BeginTransaction();
        transaction = scope;
        Execute("""
            CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID;
            CREATE TABLE source(id INTEGER PRIMARY KEY, key TEXT NOT NULL, name TEXT NOT NULL, url TEXT NOT NULL,
              licence TEXT NOT NULL, licence_url TEXT NOT NULL, attribution TEXT NOT NULL, snapshot TEXT NOT NULL,
              file_sha256 TEXT NOT NULL);
            CREATE TABLE entry(id INTEGER PRIMARY KEY, headword TEXT NOT NULL, source_id INTEGER NOT NULL, body TEXT NOT NULL);
            CREATE TABLE lookup_key(norm TEXT NOT NULL, kind INTEGER NOT NULL, entry_id INTEGER NOT NULL);
            """);

        WriteMeta("format", "sqlite-v1");
        WriteMeta("pack_id", id.ToString("D"));
        WriteMeta("from", document.From);
        WriteMeta("to", document.To);
        WriteMeta("version", version.ToString(CultureInfo.InvariantCulture));
        WriteMeta("licence", document.Licence);
        WriteMeta("licence_url", document.LicenceUrl);
        WriteMeta("segmentation", document.FromLanguage.Segmentation);
        WriteMeta("max_window", document.FromLanguage.MaxWindow.ToString(CultureInfo.InvariantCulture));
        WriteMeta("fold_diacritics", document.FromLanguage.FoldDiacritics ? "1" : "0");
        WriteMeta("from_aliases", string.Join(',', document.FromLanguage.Aliases));

        foreach (var source in document.Sources)
        {
            using var command = connection.CreateCommand();
            command.Transaction = transaction;
            command.CommandText = """
                INSERT INTO source(id, key, name, url, licence, licence_url, attribution, snapshot, file_sha256)
                VALUES($id, $key, $name, $url, $licence, $licenceUrl, $attribution, $snapshot, $sha)
                """;
            command.Parameters.AddWithValue("$id", source.Id);
            command.Parameters.AddWithValue("$key", source.Key);
            command.Parameters.AddWithValue("$name", source.Name);
            command.Parameters.AddWithValue("$url", source.Url);
            command.Parameters.AddWithValue("$licence", source.Licence);
            command.Parameters.AddWithValue("$licenceUrl", source.LicenceUrl);
            command.Parameters.AddWithValue("$attribution", source.Attribution);
            command.Parameters.AddWithValue("$snapshot", source.Snapshot);
            command.Parameters.AddWithValue("$sha", source.FileSha256);
            command.ExecuteNonQuery();
        }

        using var insertEntry = connection.CreateCommand();
        insertEntry.Transaction = transaction;
        insertEntry.CommandText = "INSERT INTO entry(id, headword, source_id, body) VALUES($id, $headword, $source, $body)";
        insertEntry.Parameters.Add("$id", SqliteType.Integer);
        insertEntry.Parameters.Add("$headword", SqliteType.Text);
        insertEntry.Parameters.Add("$source", SqliteType.Integer);
        insertEntry.Parameters.Add("$body", SqliteType.Text);
        insertEntry.Prepare();

        using var insertKey = connection.CreateCommand();
        insertKey.Transaction = transaction;
        insertKey.CommandText = "INSERT INTO lookup_key(norm, kind, entry_id) VALUES($norm, $kind, $entry)";
        insertKey.Parameters.Add("$norm", SqliteType.Text);
        insertKey.Parameters.Add("$kind", SqliteType.Integer);
        insertKey.Parameters.Add("$entry", SqliteType.Integer);
        insertKey.Prepare();
        long entryId = 0;
        foreach (var built in entries)
        {
            var entry = built.Entry;
            entryId++;
            insertEntry.Parameters["$id"].Value = entryId;
            insertEntry.Parameters["$headword"].Value = entry.Headword;
            insertEntry.Parameters["$source"].Value = built.Source;
            insertEntry.Parameters["$body"].Value = ImportDocumentWriter.Body(built);
            insertEntry.ExecuteNonQuery();

            foreach (var key in DictionaryLookupKeys.For(entry, document.FromLanguage.FoldDiacritics))
            {
                insertKey.Parameters["$norm"].Value = key.Norm;
                insertKey.Parameters["$kind"].Value = key.Kind;
                insertKey.Parameters["$entry"].Value = entryId;
                insertKey.ExecuteNonQuery();
            }
        }

        WriteMeta("entry_count", entryId.ToString(CultureInfo.InvariantCulture));
        Execute("CREATE INDEX lookup_key_norm ON lookup_key(norm, kind);");
        scope.Commit();
        transaction = null;
        Execute("VACUUM;");

        void Execute(string sql)
        {
            using var command = connection.CreateCommand();
            command.Transaction = transaction;
            command.CommandText = sql;
            command.ExecuteNonQuery();
        }

        void WriteMeta(string key, string value)
        {
            using var command = connection.CreateCommand();
            command.Transaction = transaction;
            command.CommandText = "INSERT INTO meta(key, value) VALUES($key, $value)";
            command.Parameters.AddWithValue("$key", key);
            command.Parameters.AddWithValue("$value", value);
            command.ExecuteNonQuery();
        }
    }
}
