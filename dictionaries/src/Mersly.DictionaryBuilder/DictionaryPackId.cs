using System.Security.Cryptography;
using System.Text;

namespace Mersly.DictionaryBuilder;

internal static class DictionaryPackId
{
    private static readonly Guid NamespaceId = new("6f8c3a50-9d2e-4f1b-8a4c-2e7d5b9f1c3a");

    public static Guid ForPair(string from, string to)
    {
        var name = Encoding.UTF8.GetBytes($"{from}-{to}".ToLowerInvariant());
        // RFC 4122 v5 uses SHA-1 over the network-order namespace and name.
        var hash = SHA1.HashData((byte[])[.. NamespaceId.ToByteArray(bigEndian: true), .. name]);
        hash[6] = (byte)((hash[6] & 0x0f) | 0x50);
        hash[8] = (byte)((hash[8] & 0x3f) | 0x80);
        return new Guid(hash.AsSpan(0, 16), bigEndian: true);
    }
}
