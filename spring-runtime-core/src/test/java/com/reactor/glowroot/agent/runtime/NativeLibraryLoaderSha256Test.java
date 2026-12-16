package com.reactor.glowroot.agent.runtime;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NativeLibraryLoaderSha256Test {

    @Test
    void pureSha256MatchesFips1804VectorsAndChunkBoundaries(@TempDir Path tempDir) throws Exception {
        assertVector("", "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        assertVector("abc", "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertVector(
                "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq",
                "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1");
        assertVector(
                "a".repeat(1_000_000),
                "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0");

        MessageDigest jdk = MessageDigest.getInstance("SHA-256");
        for (int len : new int[] {0, 1, 55, 56, 57, 63, 64, 65, 119, 120, 127, 128, 129, 16384, 32769}) {
            byte[] payload = new byte[len];
            for (int i = 0; i < len; i++) {
                payload[i] = (byte) ((i * 31 + 7) & 0xFF);
            }
            Path file = tempDir.resolve("vec-" + len + ".bin");
            Files.write(file, payload);
            String expected = HexFormat.of().formatHex(jdk.digest(payload));
            assertEquals(expected, NativeLibraryLoader.sha256(file), "mismatch at length " + len);
        }
    }

    private static void assertVector(String text, String expectedHex) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        NativeLibraryLoader.PureSha256 sha = new NativeLibraryLoader.PureSha256();
        // Feed in uneven chunks to exercise partial block buffering.
        int offset = 0;
        int step = 13;
        while (offset < bytes.length) {
            int count = Math.min(step, bytes.length - offset);
            sha.update(bytes, offset, count);
            offset += count;
            step = step == 13 ? 71 : 13;
        }
        assertEquals(expectedHex, sha.digestHex());
    }
}
