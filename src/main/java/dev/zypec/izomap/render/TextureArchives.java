package dev.zypec.izomap.render;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * The archives block textures are read from: the game's client jar and any resource
 * packs laid over it.
 *
 * <p><b>Why they are not in the plugin.</b> The textures are Mojang's, and a plugin that
 * ships them redistributes the game. So the client jar is fetched once from Mojang's own
 * servers, the same file from the same place a launcher takes it, checked against the
 * hash the manifest gives, and kept in {@code cache/} on the machine the server runs on.
 * The version is the server's own, so the textures are the ones its players see; a
 * version the manifest does not list falls back to the latest release.</p>
 */
public final class TextureArchives {

    /**
     * What {@code photo.textures.source} is set to for the client jar to be fetched.
     */
    public static final String DOWNLOAD = "download";

    private static final String MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";

    /**
     * Bigger than any client jar has been, and small enough that a wrong address cannot
     * fill a disk.
     */
    private static final long MOST_BYTES = 256L * 1024 * 1024;
    private static final int TIMEOUT_MILLIS = 20_000;

    private TextureArchives() {
    }

    /**
     * The base archive then the packs, in the order they are laid. Downloads, so never on
     * the main thread.
     *
     * @param downloading told the version before a download starts, so the log can say
     *                    why the first start takes a while
     */
    public static List<File> resolve(String source, List<String> packs, String version, File folder,
                                     Consumer<String> downloading) throws IOException {
        var archives = new ArrayList<File>();
        archives.add(source.trim().equalsIgnoreCase(DOWNLOAD)
                ? client(version, new File(folder, "cache"), downloading)
                : existing(source.trim(), folder));
        for (var pack : packs)
            archives.add(existing(pack.trim(), folder));
        return archives;
    }

    private static File existing(String path, File folder) throws IOException {
        var file = new File(path);
        if (!file.isAbsolute())
            file = new File(folder, path);
        if (!file.isFile())
            throw new IOException("not a file: " + path);
        return file;
    }

    /**
     * The client jar of {@code version}, fetched once. Written beside its final name and
     * moved into place, so an interrupted download never looks like a finished one.
     */
    private static File client(String version, File cache, Consumer<String> downloading) throws IOException {
        var cached = new File(cache, "client-" + safe(version) + ".jar");
        if (cached.isFile())
            return cached;

        var manifest = JsonParser.parseString(text(MANIFEST)).getAsJsonObject();
        var entry = find(manifest, version);
        var id = version;
        if (entry == null) {
            id = manifest.getAsJsonObject("latest").get("release").getAsString();
            entry = find(manifest, id);
            cached = new File(cache, "client-" + safe(id) + ".jar");
            if (cached.isFile())
                return cached;
        }
        if (entry == null)
            throw new IOException("Mojang's manifest lists neither " + version + " nor its latest release");

        var described = JsonParser.parseString(text(entry.get("url").getAsString())).getAsJsonObject();
        var client = described.getAsJsonObject("downloads").getAsJsonObject("client");
        var sha1 = client.get("sha1").getAsString();

        if (!cache.isDirectory() && !cache.mkdirs())
            throw new IOException("could not make " + cache);
        downloading.accept(id);
        var part = new File(cache, cached.getName() + ".part");
        var digest = copy(client.get("url").getAsString(), part);
        if (!digest.equalsIgnoreCase(sha1)) {
            Files.deleteIfExists(part.toPath());
            throw new IOException("the downloaded client jar does not match its hash");
        }
        Files.move(part.toPath(), cached.toPath(), StandardCopyOption.REPLACE_EXISTING);
        return cached;
    }

    private static JsonObject find(JsonObject manifest, String id) {
        for (var version : manifest.getAsJsonArray("versions")) {
            var body = version.getAsJsonObject();
            if (body.get("id").getAsString().equals(id))
                return body;
        }
        return null;
    }

    private static String safe(String version) {
        return version.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String text(String address) throws IOException {
        try (var stream = open(address)) {
            return new String(stream.readNBytes(8 * 1024 * 1024), StandardCharsets.UTF_8);
        }
    }

    /**
     * Copies the address into the file and answers the SHA-1 of what was written.
     */
    private static String copy(String address, File into) throws IOException {
        MessageDigest sha1;
        try {
            sha1 = MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException ex) {
            throw new IOException(ex);
        }
        try (var stream = open(address); var out = Files.newOutputStream(into.toPath())) {
            var buffer = new byte[64 * 1024];
            var written = 0L;
            for (int read; (read = stream.read(buffer)) > 0; ) {
                written += read;
                if (written > MOST_BYTES) {
                    out.close();
                    Files.deleteIfExists(into.toPath());
                    throw new IOException("that is larger than a client jar has ever been");
                }
                sha1.update(buffer, 0, read);
                out.write(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(sha1.digest());
    }

    private static InputStream open(String address) throws IOException {
        var url = URI.create(address).toURL();
        if (!"https".equals(url.getProtocol().toLowerCase(Locale.ROOT)))
            throw new IOException("only https: " + address);

        var connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(TIMEOUT_MILLIS);
        connection.setReadTimeout(TIMEOUT_MILLIS);
        connection.setRequestProperty("User-Agent", "Izomap");
        if (connection.getResponseCode() / 100 != 2)
            throw new IOException(address + " answered " + connection.getResponseCode());
        return connection.getInputStream();
    }
}
