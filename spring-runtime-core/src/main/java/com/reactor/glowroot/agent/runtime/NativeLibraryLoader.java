package com.reactor.glowroot.agent.runtime;

import java.io.IOException;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

final class NativeLibraryLoader {

    private static final String PATH_PROPERTY = "reactor.glowroot.native.path";
    private static final String EXTRACT_PROPERTY = "reactor.glowroot.native.extract-dir";
    private static final String EXTRACT_ENV = "REACTOR_GLOWROOT_NATIVE_EXTRACT_DIR";
    static final Function<String, String> DEFAULT_PROPERTIES = new DefaultProperties();
    private static final AtomicLong TEMP_SEQUENCE = new AtomicLong();
    private static boolean loaded;

    private NativeLibraryLoader() {}

    static synchronized void load() {
        load(DEFAULT_PROPERTIES);
    }

    static synchronized void load(Function<String, String> properties) {
        if (loaded) return;
        String explicitPath = property(properties, PATH_PROPERTY);
        if (explicitPath != null) {
            Path library = Path.of(explicitPath).toAbsolutePath().normalize();
            if (!Files.isRegularFile(library)) {
                throw new IllegalStateException("Glowroot native library does not exist: " + library);
            }
            System.load(library.toString());
            loaded = true;
            return;
        }
        if (tryExistingNativeRuntime()) {
            loaded = true;
            return;
        }

        String resource = platformResource();
        String hashKey = resource.contains("windows-x64") ? "windows-x64.sha256" : "linux-x64.sha256";
        Properties provenance = loadProvenance(resource);
        require(provenance, "schema", "1");
        require(provenance, "glowroot.abi", Integer.toString(NativeTelemetry.EXPECTED_GLOWROOT_ABI));
        String expectedHash = required(provenance, hashKey);
        Path directory = extractionRoot(properties).resolve(expectedHash.substring(0, 16));
        String fileName = resource.substring(resource.lastIndexOf('/') + 1);
        Path library = directory.resolve(fileName);
        try {
            Files.createDirectories(directory);
            if (!Files.isRegularFile(library) || !expectedHash.equalsIgnoreCase(sha256(library))) {
                extractVerified(resource, expectedHash, directory, library, fileName);
            }
            System.load(library.toAbsolutePath().toString());
            loaded = true;
        } catch (IOException error) {
            throw new IllegalStateException("Cannot extract the packaged Glowroot native library", error);
        }
    }

    private static boolean tryExistingNativeRuntime() {
        for (String candidate : new String[] {
                "com.reactor.rust.bridge.NativeBridge",
                "com.reactor.rust.cache.internal.nativebridge.NativeRedisBridge"
        }) {
            try {
                Class.forName(candidate, true, NativeLibraryLoader.class.getClassLoader());
                int abi = NativeTelemetry.nativeGlowrootAbiVersion();
                if (abi != NativeTelemetry.EXPECTED_GLOWROOT_ABI) {
                    throw new IllegalStateException(
                            "The coordinated native runtime exposes Glowroot ABI " + abi
                                    + " but Java expects " + NativeTelemetry.EXPECTED_GLOWROOT_ABI
                    );
                }
                return true;
            } catch (ClassNotFoundException ignored) {
                // The standalone binary is used when no coordinated native runtime is present.
            } catch (UnsatisfiedLinkError error) {
                throw new IllegalStateException(
                        "The coordinated native runtime does not expose the Glowroot JNI adapter. "
                                + "Upgrade the framework/cache native package together with the agent.",
                        error
                );
            } catch (LinkageError error) {
                throw new IllegalStateException(
                        "A coordinated Rust native runtime was found but could not be initialized: " + candidate,
                        error
                );
            }
        }
        return false;
    }

    private static void extractVerified(
            String resource,
            String expectedHash,
            Path directory,
            Path library,
            String fileName) throws IOException {
        Path temporary = null;
        OutputStream output = null;
        long pid = ProcessHandle.current().pid();
        for (int attempt = 0; attempt < 32; attempt++) {
            StringBuilder tempName = new StringBuilder(fileName.length() + 48);
            tempName.append(fileName).append('.').append(pid).append('.')
                    .append(System.nanoTime()).append('.').append(TEMP_SEQUENCE.incrementAndGet()).append(".tmp");
            Path candidate = directory.resolve(tempName.toString());
            try {
                output = Files.newOutputStream(candidate, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                temporary = candidate;
                break;
            } catch (FileAlreadyExistsException collision) {
                if (attempt == 31) throw collision;
            }
        }
        try {
            PureSha256 digest = new PureSha256();
            try (InputStream input = resource(resource); OutputStream out = output) {
                byte[] buffer = new byte[16 * 1024];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    if (read == 0) continue;
                    digest.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                }
            }
            String actualHash = digest.digestHex();
            if (!expectedHash.equalsIgnoreCase(actualHash)) {
                throw new IllegalStateException(
                        "Packaged Glowroot native hash mismatch: expected " + expectedHash
                                + " but found " + actualHash
                );
            }
            try {
                Files.move(temporary, library, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, library, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            if (temporary != null) Files.deleteIfExists(temporary);
        }
    }

    private static Path extractionRoot(Function<String, String> properties) {
        String configured = property(properties, EXTRACT_PROPERTY);
        if (configured != null) return Path.of(configured);
        String home = System.getProperty("user.home");
        if (home == null || home.isBlank()) {
            throw new IllegalStateException(
                    "user.home is not set; configure " + EXTRACT_PROPERTY + " or " + EXTRACT_ENV
            );
        }
        return Path.of(home, ".java-rust-glowroot-agent", "native");
    }

    private static String configured(String property, String environment) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) value = System.getenv(environment);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String property(Function<String, String> properties, String key) {
        String value = properties.apply(key);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String platformResource() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (!arch.equals("amd64") && !arch.equals("x86_64")) {
            throw new IllegalStateException("Packaged Glowroot native supports x86-64 only: " + arch);
        }
        if (os.contains("win")) return "native/windows-x64/rust_glowroot_agent.dll";
        if (os.contains("linux")) return "native/linux-x64/librust_glowroot_agent.so";
        throw new IllegalStateException("Unsupported Glowroot native platform: " + os + "/" + arch);
    }

    private static Properties loadProvenance(String binary) {
        java.net.URL selected = NativeLibraryLoader.class.getClassLoader().getResource(binary);
        if (selected == null) throw new IllegalStateException("Missing packaged resource: " + binary);
        return provenanceFor(selected);
    }

    static Properties provenanceFor(java.net.URL selected) {
        try {
            try {
                return readProvenance(new java.net.URL(selected, "native-provenance.properties"));
            } catch (FileNotFoundException missingPlatformManifest) {
                return readProvenance(new java.net.URL(selected, "../native-provenance.properties"));
            }
        } catch (IOException error) {
            throw new IllegalStateException("Cannot read packaged Glowroot native provenance", error);
        }
    }

    private static Properties readProvenance(java.net.URL resource) throws IOException {
        try (InputStream input = openProvenance(resource)) {
            Properties properties = new Properties();
            properties.load(input);
            return properties;
        }
    }

    private static InputStream openProvenance(java.net.URL resource) throws IOException {
        if ("file".equals(resource.getProtocol())) {
            try {
                return Files.newInputStream(Path.of(resource.toURI()));
            } catch (java.nio.file.NoSuchFileException missing) {
                throw new FileNotFoundException(resource.toString());
            } catch (java.net.URISyntaxException malformed) {
                throw new IOException("Invalid native manifest URI", malformed);
            }
        }
        var connection = resource.openConnection();
        connection.setUseCaches(false);
        return connection.getInputStream();
    }

    private static InputStream resource(String name) {
        InputStream input = NativeLibraryLoader.class.getClassLoader().getResourceAsStream(name);
        if (input == null) throw new IllegalStateException("Missing packaged resource: " + name);
        return input;
    }

    static String sha256(Path path) throws IOException {
        PureSha256 digest = new PureSha256();
        try (InputStream input = Files.newInputStream(path)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) digest.update(buffer, 0, read);
            }
        }
        return digest.digestHex();
    }

    private static final class DefaultProperties implements Function<String, String> {
        @Override
        public String apply(String key) {
            return configured(key, key.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_'));
        }
    }

    /**
     * Minimal RFC 6234 / FIPS 180-4 SHA-256 for startup native provenance verification.
     * Avoids initializing {@code java.security.MessageDigest} / JCE providers on OpenJ9.
     */
    static final class PureSha256 {
        private static final int[] K = {
                0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
                0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
                0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
                0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
                0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
                0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
                0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
                0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
        };
        private static final char[] HEX = "0123456789abcdef".toCharArray();

        private final int[] state = {
                0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
                0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19
        };
        private final byte[] block = new byte[64];
        private final int[] w = new int[64];
        private int blockPos;
        private long totalBytes;

        void update(byte[] input, int offset, int length) {
            totalBytes += length;
            int pos = offset;
            int end = offset + length;
            if (blockPos > 0) {
                int take = Math.min(64 - blockPos, end - pos);
                System.arraycopy(input, pos, block, blockPos, take);
                blockPos += take;
                pos += take;
                if (blockPos == 64) {
                    compress(block, 0);
                    blockPos = 0;
                }
            }
            while (end - pos >= 64) {
                compress(input, pos);
                pos += 64;
            }
            if (pos < end) {
                int rem = end - pos;
                System.arraycopy(input, pos, block, 0, rem);
                blockPos = rem;
            }
        }

        String digestHex() {
            long bitLength = totalBytes << 3;
            block[blockPos++] = (byte) 0x80;
            if (blockPos > 56) {
                while (blockPos < 64) block[blockPos++] = 0;
                compress(block, 0);
                blockPos = 0;
            }
            while (blockPos < 56) block[blockPos++] = 0;
            for (int shift = 56; shift >= 0; shift -= 8) {
                block[blockPos++] = (byte) (bitLength >>> shift);
            }
            compress(block, 0);
            char[] hex = new char[64];
            for (int i = 0; i < 8; i++) {
                int v = state[i];
                int base = i << 3;
                hex[base] = HEX[(v >>> 28) & 0xF];
                hex[base + 1] = HEX[(v >>> 24) & 0xF];
                hex[base + 2] = HEX[(v >>> 20) & 0xF];
                hex[base + 3] = HEX[(v >>> 16) & 0xF];
                hex[base + 4] = HEX[(v >>> 12) & 0xF];
                hex[base + 5] = HEX[(v >>> 8) & 0xF];
                hex[base + 6] = HEX[(v >>> 4) & 0xF];
                hex[base + 7] = HEX[v & 0xF];
            }
            return new String(hex);
        }

        private void compress(byte[] buf, int off) {
            int[] w = this.w;
            for (int i = 0; i < 16; i++) {
                int j = off + (i << 2);
                w[i] = ((buf[j] & 0xFF) << 24)
                        | ((buf[j + 1] & 0xFF) << 16)
                        | ((buf[j + 2] & 0xFF) << 8)
                        | (buf[j + 3] & 0xFF);
            }
            for (int i = 16; i < 64; i++) {
                int v0 = w[i - 15];
                int s0 = Integer.rotateRight(v0, 7) ^ Integer.rotateRight(v0, 18) ^ (v0 >>> 3);
                int v1 = w[i - 2];
                int s1 = Integer.rotateRight(v1, 17) ^ Integer.rotateRight(v1, 19) ^ (v1 >>> 10);
                w[i] = w[i - 16] + s0 + w[i - 7] + s1;
            }
            int a = state[0], b = state[1], c = state[2], d = state[3];
            int e = state[4], f = state[5], g = state[6], h = state[7];
            for (int i = 0; i < 64; i++) {
                int s1 = Integer.rotateRight(e, 6) ^ Integer.rotateRight(e, 11) ^ Integer.rotateRight(e, 25);
                int ch = (e & f) ^ (~e & g);
                int temp1 = h + s1 + ch + K[i] + w[i];
                int s0 = Integer.rotateRight(a, 2) ^ Integer.rotateRight(a, 13) ^ Integer.rotateRight(a, 22);
                int maj = (a & b) ^ (a & c) ^ (b & c);
                int temp2 = s0 + maj;
                h = g; g = f; f = e; e = d + temp1;
                d = c; c = b; b = a; a = temp1 + temp2;
            }
            state[0] += a; state[1] += b; state[2] += c; state[3] += d;
            state[4] += e; state[5] += f; state[6] += g; state[7] += h;
        }
    }

    private static void require(Properties properties, String key, String expected) {
        String actual = required(properties, key);
        if (!expected.equals(actual)) {
            throw new IllegalStateException(
                    "Native provenance field " + key + " must be " + expected + " but was " + actual
            );
        }
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Native provenance field is missing: " + key);
        }
        return value.trim();
    }
}
