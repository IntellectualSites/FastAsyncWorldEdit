package com.fastasyncworldedit.core.util;

import com.fastasyncworldedit.core.Fawe;
import com.fastasyncworldedit.core.configuration.Caption;
import com.fastasyncworldedit.core.configuration.Settings;
import com.fastasyncworldedit.core.history.changeset.FaweStreamChangeSet;
import com.fastasyncworldedit.core.internal.exception.FaweException;
import com.fastasyncworldedit.core.internal.io.AbstractDelegateOutputStream;
import com.fastasyncworldedit.core.internal.io.FaweInputStream;
import com.fastasyncworldedit.core.internal.io.FaweOutputStream;
import com.fastasyncworldedit.core.regions.RegionWrapper;
import com.github.luben.zstd.ZstdInputStream;
import com.github.luben.zstd.ZstdOutputStream;
import com.sk89q.jnbt.CompoundTag;
import com.sk89q.jnbt.DoubleTag;
import com.sk89q.jnbt.IntTag;
import com.sk89q.jnbt.ListTag;
import com.sk89q.jnbt.StringTag;
import com.sk89q.jnbt.Tag;
import com.sk89q.worldedit.entity.Entity;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormat;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormats;
import com.sk89q.worldedit.history.changeset.ChangeSet;
import com.sk89q.worldedit.internal.util.LogManagerCompat;
import com.sk89q.worldedit.util.Location;
import com.sk89q.worldedit.util.formatting.text.Component;
import it.unimi.dsi.fastutil.io.FastBufferedInputStream;
import it.unimi.dsi.fastutil.io.FastBufferedOutputStream;
import net.jpountz.lz4.LZ4BlockInputStream;
import net.jpountz.lz4.LZ4BlockOutputStream;
import net.jpountz.lz4.LZ4Compressor;
import net.jpountz.lz4.LZ4Factory;
import net.jpountz.lz4.LZ4FastDecompressor;
import net.jpountz.xxhash.XXHashFactory;
import org.apache.logging.log4j.Logger;
import org.enginehub.linbus.tree.LinCompoundTag;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.lang.reflect.Array;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Scanner;
import java.util.UUID;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static java.lang.System.arraycopy;

public class MainUtil {

    private static final Logger LOGGER = LogManagerCompat.getLogger();
    private static final String CURL_USER_AGENT = "curl/8.1.1";
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private static final int LZ4_DEFAULT_SEED = 0x9747b28c;

    public static List<String> filter(String prefix, List<String> suggestions) {
        if (prefix.isEmpty()) {
            return suggestions;
        }
        if (suggestions.getClass() != ArrayList.class) {
            suggestions = new ArrayList<>(suggestions);
        }
        suggestions.removeIf(s -> !s.startsWith(prefix));
        return suggestions;
    }

    public static long getTotalSize(Path path) {
        final AtomicLong size = new AtomicLong(0);
        traverse(path, (path1, attrs) -> size.addAndGet(attrs.size()));
        return size.get();
    }

    public static void traverse(Path path, final BiConsumer<Path, BasicFileAttributes> onEach) {
        try {
            Files.walkFileTree(path, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult
                visitFile(Path file, BasicFileAttributes attrs) {
                    onEach.accept(file, attrs);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult
                visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult
                postVisitDirectory(Path dir, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new AssertionError("walkFileTree will not throw IOException if the FileVisitor does not");
        }
    }

    /**
     * Resolves the given path as-is if it exists, otherwise strips any {@code ..} segments from it.
     *
     * @param path the path to resolve
     * @return the path itself if it exists, otherwise the normalized path
     * @since 3.0.0
     */
    public static Path resolveRelative(Path path) {
        return Files.exists(path) ? path : path.normalize();
    }

    /**
     * Gets the next free numeric id for entries in a folder, i.e. the highest numeric name (ignoring extensions) plus one.
     *
     * @param folder the folder to scan; a missing or unreadable folder yields {@code 1}
     * @return the highest numeric entry name in the folder plus one
     * @since 3.0.0
     */
    public static int getMaxFileId(Path folder) {
        int max = 0;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                Integer val = null;
                if (Files.isDirectory(entry)) {
                    val = StringMan.toInteger(name, 0, name.length());
                } else {
                    int i = name.lastIndexOf('.');
                    if (i != -1) {
                        val = StringMan.toInteger(name, 0, i);
                    }
                }
                if (val != null && val > max) {
                    max = val;
                }
            }
        } catch (IOException | DirectoryIteratorException ignored) {
            // Missing/unreadable folder: behave as an empty folder
        }
        return max + 1;
    }

    /**
     * Resolves {@code path} against {@code base}, unless {@code path} is absolute.
     *
     * @param base the base directory
     * @param path the (relative or absolute) path
     * @return the resolved path
     * @since 3.0.0
     */
    public static Path getFile(Path base, String path) {
        Path resolved = Path.of(path);
        if (resolved.isAbsolute()) {
            return resolved;
        }
        return base.resolve(resolved);
    }

    /**
     * Resolves {@code path} against {@code base}, appending {@code extension} if it is not already present.
     *
     * @param base      the base directory
     * @param path      the (relative or absolute) path
     * @param extension the extension, without leading dot
     * @return the resolved path
     * @since 3.0.0
     */
    public static Path getFile(Path base, String path, String extension) {
        return getFile(base, path.endsWith("." + extension) ? path : path + "." + extension);
    }

    public static long getSize(ChangeSet changeSet) {
        if (changeSet instanceof FaweStreamChangeSet fscs) {
            return fscs.getSizeOnDisk() + fscs.getSizeInMemory();
//        } else if (changeSet instanceof CPUOptimizedChangeSet) {
//            return changeSet.size() + 32;
        } else if (changeSet != null) {
            return changeSet.longSize() * 128; // Approx
        } else {
            return 0;
        }
    }

    public static FaweOutputStream getCompressedOS(OutputStream os, int amount) throws IOException {
        return getCompressedOS(os, amount, Settings.settings().history().bufferSize());
    }

    private static final LZ4Factory FACTORY = LZ4Factory.fastestInstance();
    private static final LZ4Compressor COMPRESSOR = FACTORY.fastCompressor();
    private static final LZ4FastDecompressor DECOMPRESSOR = FACTORY.fastDecompressor();

    public static int getMaxCompressedLength(int size) {
        return COMPRESSOR.maxCompressedLength(size);
    }

    public static int compress(byte[] bytes, int length, byte[] buffer, OutputStream out, Deflater deflate) throws IOException {
        if (buffer == null) {
            buffer = new byte[8192];
        }
        if (deflate == null) {
            deflate = new Deflater(1, false);
        } else {
            deflate.reset();
        }
        deflate.setInput(bytes, 0, length);
        deflate.finish();
        int written = 0;
        while (!deflate.finished()) {
            int n = deflate.deflate(buffer);
            if (n != 0) {
                written += n;
                out.write(buffer, 0, n);
            }
        }
        return written;
    }

    public static byte[] compress(byte[] bytes, byte[] buffer, int level) {
        if (level == 0) {
            return bytes;
        }
        LZ4Compressor compressor = level == 1 ? COMPRESSOR : FACTORY.highCompressor(level);
        int decompressedLength = bytes.length;
        if (buffer == null) {
            int maxCompressedLength = compressor.maxCompressedLength(decompressedLength);
            buffer = new byte[maxCompressedLength];
        }
        int compressLen = compressor.compress(bytes, 0, decompressedLength, buffer, 0, buffer.length);
        return Arrays.copyOf(buffer, compressLen);
    }

    public static byte[] decompress(byte[] bytes, byte[] buffer, int length, int level) {
        if (level == 0) {
            return bytes;
        }
        if (buffer == null) {
            buffer = new byte[length];
        }
        DECOMPRESSOR.decompress(bytes, buffer);
        return buffer;
    }

    /**
     * Note: The returned stream is not thread safe.
     */
    public static FaweOutputStream getCompressedOS(OutputStream os, int amount, int buffer) throws IOException {
        os.write((byte) 10 + amount);
        os = new FastBufferedOutputStream(os, buffer);
        if (amount == 0) {
            return new FaweOutputStream(os);
        }
        int gzipAmount = amount > 6 ? 1 : 0;
        for (int i = 0; i < gzipAmount; i++) {
            os = new ZstdOutputStream(os, 22);
        }
        LZ4Factory factory = LZ4Factory.fastestInstance();
        int fastAmount = 1 + ((amount - 1) % 3);
        for (int i = 0; i < fastAmount; i++) {
            // (syncFlush can't be provided without providing explicit Checksum instance)
            //noinspection resource - default LZ4 implementation doesn't close Checksum
            os = new LZ4BlockOutputStream(
                    os, buffer, factory.fastCompressor(),
                    XXHashFactory.fastestInstance().newStreamingHash32(LZ4_DEFAULT_SEED).asChecksum(), true
            );
        }
        int highAmount = amount > 3 ? 1 : 0;
        for (int i = 0; i < highAmount; i++) {
            if (amount == 9) {
                //noinspection resource - default LZ4 implementation doesn't close Checksum
                os = new LZ4BlockOutputStream(
                        os, buffer, factory.highCompressor(17),
                        XXHashFactory.fastestInstance().newStreamingHash32(LZ4_DEFAULT_SEED).asChecksum(), true
                );
            } else {
                //noinspection resource - default LZ4 implementation doesn't close Checksum
                os = new LZ4BlockOutputStream(
                        os, buffer, factory.highCompressor(),
                        XXHashFactory.fastestInstance().newStreamingHash32(LZ4_DEFAULT_SEED).asChecksum(), true
                );
            }
        }
        os = new FastBufferedOutputStream(os, buffer);
        return new FaweOutputStream(os);
    }

    public static FaweInputStream getCompressedIS(InputStream is) throws IOException {
        return getCompressedIS(is, Settings.settings().history().bufferSize());
    }

    public static FaweInputStream getCompressedIS(InputStream is, int buffer) throws IOException {
        int mode = (byte) is.read();
        is = new FastBufferedInputStream(is, buffer);
        if (mode == 0) {
            return new FaweInputStream(is);
        }
        if (mode >= 10) {
            mode = -mode + 10;
        }
        if (mode == 0) {
            return new FaweInputStream(is);
        }
        int amountAbs = Math.abs(mode);
        if (amountAbs > 6) {
            if (mode > 0) {
                is = new FastBufferedInputStream(new GZIPInputStream(is, buffer));
            } else {
                is = new ZstdInputStream(is);
            }
        }
        amountAbs = (1 + ((amountAbs - 1) % 3)) + (amountAbs > 3 ? 1 : 0);
        for (int i = 0; i < amountAbs; i++) {
            is = new LZ4BlockInputStream(is);
        }
        return new FaweInputStream(new FastBufferedInputStream(is));
    }

    /**
     * Uploads a file to the configured web interface, using {@code Settings.settings().web().url()} as the
     * destination and delegating the actual write to {@code writeTask}.
     *
     * @param uuid      the identifier to upload under; a random one is generated if {@code null}, and
     *                  {@code null} also selects the "upload" endpoint rather than "save"
     * @param file      the base filename to report to the server, without extension; defaults to {@code "plot"}
     * @param extension the file extension to report to the server, may be {@code null}
     * @param writeTask callback that writes the file content to the stream it is given
     * @return the resulting download URL if the upload succeeded, otherwise {@code null}
     * @since 3.0.0
     */
    public static URL upload(UUID uuid, String file, String extension, @Nonnull final Consumer<OutputStream> writeTask) {
        return upload(Settings.settings().web().url(), uuid != null, uuid != null ? uuid.toString() : null, file, extension, writeTask);
    }

    /**
     * Uploads a file to a web interface as a multipart/form-data POST request.
     *
     * @param urlStr    the base URL of the web interface; {@code "upload.php"} or {@code "save.php"} is appended
     *                  depending on {@code save}
     * @param save      if {@code true}, POSTs to the "save" endpoint instead of "upload"
     * @param uuid      the identifier to upload under; a random one is generated if {@code null}
     * @param file      the base filename to report to the server, without extension; defaults to {@code "plot"}
     * @param extension the file extension to report to the server, may be {@code null}
     * @param writeTask callback that writes the file content to the multipart body; the stream it receives must
     *                  not be closed by the callback, as it is reused to close out the multipart request
     *                  afterward
     * @return the resulting download URL if the server responded {@code 200}, otherwise {@code null}
     * @since 3.0.0
     */
    public static URL upload(
            String urlStr,
            boolean save,
            String uuid,
            String file,
            String extension,
            @Nonnull final Consumer<OutputStream> writeTask
    ) {
        String filename = (file == null ? "plot" : file) + (extension != null ? "." + extension : "");
        uuid = uuid == null ? UUID.randomUUID().toString() : uuid;
        final String website;
        if (!save) {
            website = urlStr + "upload.php?" + uuid;

        } else {
            website = urlStr + "save.php?" + uuid;
        }
        final URL url;
        try {
            url = URI.create(urlStr + "?key=" + uuid + "&type=" + "" + extension).toURL();
            String boundary = Long.toHexString(System.currentTimeMillis());
            URLConnection con = URI.create(website).toURL().openConnection();
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            try (OutputStream output = con.getOutputStream(); PrintWriter writer = new PrintWriter(new OutputStreamWriter(
                    output,
                    StandardCharsets.UTF_8
            ), true)) {
                String crlf = "\r\n";
                writer.append("--").append(boundary).append(crlf);
                writer.append("Content-Disposition: form-data; name=\"param\"").append(crlf);
                writer.append("Content-Type: text/plain; charset=").append(StandardCharsets.UTF_8.displayName()).append(crlf);
                String param = "value";
                writer.append(crlf).append(param).append(crlf).flush();
                writer.append("--").append(boundary).append(crlf);
                writer.append("Content-Disposition: form-data; name=\"schematicFile\"; filename=\"").append(filename).append(String.valueOf('"'))
                        .append(crlf);
                writer.append("Content-Type: ").append(URLConnection.guessContentTypeFromName(filename)).append(crlf);
                writer.append("Content-Transfer-Encoding: binary").append(crlf);
                writer.append(crlf).flush();
                OutputStream nonClosable = new AbstractDelegateOutputStream(new BufferedOutputStream(output)) {
                    @Override
                    public void close() {
                    } // Don't close
                };
                writeTask.accept(nonClosable);
                nonClosable.flush();
                writer.append(crlf).flush();
                writer.append("--").append(boundary).append("--").append(crlf).flush();
            }
            int responseCode = ((HttpURLConnection) con).getResponseCode();
            String content;
            try (Scanner scanner = new Scanner(con.getInputStream()).useDelimiter("\\A")) {
                content = scanner.next().trim();
            }
            if (!content.startsWith("<")) {
                LOGGER.info(content);
            }
            if (responseCode == 200) {
                return url;
            }
            return null;
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }
    }

    /**
     * Create a copy of the tag and modify the (x, y, z) coordinates
     *
     * @param tag Tag to copy
     * @param x   New X coordinate
     * @param y   New Y coordinate
     * @param z   New Z coordinate
     * @return New tag
     * @deprecated use {@link NbtUtils#withPosition} instead
     */
    @Nonnull
    @Deprecated(forRemoval = true, since = "2.11.2")
    public static CompoundTag setPosition(@Nonnull CompoundTag tag, int x, int y, int z) {
        Map<String, Tag<?, ?>> value = new HashMap<>(tag.getValue());
        value.put("x", new IntTag(x));
        value.put("y", new IntTag(y));
        value.put("z", new IntTag(z));
        return new CompoundTag(value);
    }

    /**
     * Create a copy of the tag and modify the entity inf
     *
     * @param tag    Tag to copy
     * @param entity Entity
     * @return New tag
     * @deprecated use {@link NbtUtils#withEntityInfo(LinCompoundTag, Entity)} instead
     */
    @Nonnull
    @Deprecated(forRemoval = true, since = "2.11.2")
    public static CompoundTag setEntityInfo(@Nonnull CompoundTag tag, @Nonnull Entity entity) {
        Map<String, Tag<?, ?>> map = new HashMap<>(tag.getValue());
        map.put("Id", new StringTag(entity.getState().getType().id()));
        ListTag pos = (ListTag) map.get("Pos");
        if (pos != null) {
            Location loc = entity.getLocation();
            // Create a copy, because the list is immutable...
            List<Tag> posList = new ArrayList<>(pos.getValue());
            posList.set(0, new DoubleTag(loc.x()));
            posList.set(1, new DoubleTag(loc.y()));
            posList.set(2, new DoubleTag(loc.z()));
            map.put("Pos", new ListTag(pos.getType(), posList));
        }
        return new CompoundTag(map);
    }

    public static String getText(String url) throws IOException {
        try (Scanner scanner = new Scanner(URI.create(url).toURL().openStream(), StandardCharsets.UTF_8)) {
            return scanner.useDelimiter("\\A").next();
        }
    }

    /**
     * Downloads {@code url} to {@code out} via a temporary file, unless {@code out} already exists.
     *
     * @param url the URL to download
     * @param out the destination file
     * @throws IOException if the download or file operations fail
     * @since 3.0.0
     */
    public static void download(URL url, Path out) throws IOException {
        if (Files.exists(out)) {
            return;
        }
        Path parent = out.getParent();
        Path tempFile;
        if (parent != null) {
            Files.createDirectories(parent);
            tempFile = Files.createTempFile(parent, UUID.randomUUID().toString(), ".tmp");
        } else {
            tempFile = Files.createTempFile(UUID.randomUUID().toString(), ".tmp");
        }
        try {
            try (InputStream is = url.openStream()) {
                Files.copy(is, tempFile, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.move(tempFile, out, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    public static Path getJarFile() {
        try {
            return getJarFile(Fawe.class);
        } catch (MalformedURLException | URISyntaxException | IllegalArgumentException | FileSystemNotFoundException
                 | SecurityException e) {
            return Fawe.platform().getPath().resolveSibling("FastAsyncWorldEdit.jar");
        }
    }

    public static Path getJarFile(Class<?> clazz) throws URISyntaxException, MalformedURLException {
        URL url = clazz.getProtectionDomain().getCodeSource().getLocation();
        return Path.of(URI.create(url.toURI().toString().split("\\!")[0].replaceAll("jar:file", "file")).toURL().toURI());
    }

    public static Thread[] getThreads() {
        ThreadGroup rootGroup = Thread.currentThread().getThreadGroup();
        ThreadGroup parentGroup;
        while ((parentGroup = rootGroup.getParent()) != null) {
            rootGroup = parentGroup;
        }
        Thread[] threads = new Thread[rootGroup.activeCount()];
        if (threads.length != 0) {
            while (rootGroup.enumerate(threads, true) == threads.length) {
                threads = new Thread[threads.length * 2];
            }
        }
        return threads;
    }

    /**
     * Copies a file, creating parent directories of the destination and replacing it if it exists.
     *
     * @param sourceFile the file to copy
     * @param destFile   the destination
     * @return the destination
     * @throws IOException if the copy fails
     * @since 3.0.0
     */
    public static Path copyFile(Path sourceFile, Path destFile) throws IOException {
        Path parent = destFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.copy(sourceFile, destFile, StandardCopyOption.REPLACE_EXISTING);
        return destFile;
    }

    public static BufferedImage readImage(InputStream stream) throws IOException {
        final ImageInputStream imageStream = ImageIO.createImageInputStream(stream);
        if (imageStream == null) {
            throw new IOException("Can't find suitable ImageInputStream");
        }
        Iterator<ImageReader> iter = ImageIO.getImageReaders(imageStream);
        if (!iter.hasNext()) {
            throw new IOException("Could not get image reader from stream.");
        }
        ImageReader reader = iter.next();
        ImageReadParam param = reader.getDefaultReadParam();
        reader.setInput(imageStream, true, true);
        BufferedImage bi;
        try {
            bi = reader.read(0, param);
        } finally {
            reader.dispose();
            stream.close();
            imageStream.close();
        }
        return MainUtil.toRGB(bi);
    }

    public static BufferedImage readImage(URL url) throws IOException {
        try (final InputStream stream = readImageStream(url.toURI())) {
            return readImage(stream);
        } catch (URISyntaxException e) {
            throw new IOException("failed to parse url to uri reference", e);
        }
    }

    public static InputStream readImageStream(final URI uri) throws IOException {
        try {
            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder(uri).GET();

            if (uri.getHost().equalsIgnoreCase("i.imgur.com")) {
                requestBuilder = requestBuilder.setHeader("User-Agent", CURL_USER_AGENT);
            }

            final HttpResponse<InputStream> response = HTTP_CLIENT.send(
                    requestBuilder.build(),
                    HttpResponse.BodyHandlers.ofInputStream()
            );
            final InputStream body = response.body();
            if (response.statusCode() > 299) {
                throw new IOException("Expected 2xx as response code, but received " + response.statusCode());
            }
            return body;
        } catch (InterruptedException e) {
            throw new IOException("request was interrupted", e);
        }
    }

    /**
     * @since 3.0.0
     */
    public static BufferedImage readImage(Path path) throws IOException {
        return readImage(Files.newInputStream(path));
    }

    public static void checkImageHost(URI uri) throws IOException {
        if (Settings.settings().web().allowedImageHosts().contains("*")) {
            return;
        }
        String host = uri.getHost();
        if (Settings.settings().web().allowedImageHosts().stream().anyMatch(host::equalsIgnoreCase)) {
            return;
        }
        throw new IOException(String.format(
                "Host `%s` not allowed! Whitelisted image hosts are: %s",
                host,
                StringMan.join(Settings.settings().web().allowedImageHosts(), ", ")
        ));
    }

    public static BufferedImage toRGB(BufferedImage src) {
        if (src == null) {
            return src;
        } else if ((long) src.getWidth() * src.getHeight() > Settings.settings().web().maxImageSize()) {
            throw new FaweException(Caption.of("fawe.web.image.load.size.too-large", Settings.settings().web().maxImageSize()));
        }
        BufferedImage img = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2d = img.createGraphics();
        g2d.drawImage(src, 0, 0, null);
        g2d.dispose();
        return img;
    }

    /**
     * Copies a bundled resource out of the jar into {@code output}, unless it already exists there.
     *
     * @param jar      the jar to fall back to reading if the resource is not on the classpath
     * @param resource the resource name
     * @param output   the output directory; the platform directory if {@code null}
     * @return the resulting file, or {@code null} if saving failed
     * @since 3.0.0
     */
    public static Path copyFile(Path jar, String resource, @Nullable Path output) {
        return copyFile(jar, resource, output, resource);
    }

    /**
     * Copies a bundled resource out of the jar into {@code output} under {@code fileName}, unless it already exists there.
     *
     * @param jar      the jar to fall back to reading if the resource is not on the classpath
     * @param resource the resource name
     * @param output   the output directory; the platform directory if {@code null}
     * @param fileName the name of the file to create within {@code output}
     * @return the resulting file, or {@code null} if saving failed
     * @since 3.0.0
     */
    public static Path copyFile(Path jar, String resource, @Nullable Path output, String fileName) {
        try {
            if (output == null) {
                output = Fawe.platform().getPath();
            }
            Files.createDirectories(output);
            Path newFile = output.resolve(fileName);
            if (Files.exists(newFile)) {
                return newFile;
            }
            try (InputStream stream = Fawe.class.getResourceAsStream(resource.startsWith("/") ? resource : "/" + resource)) {
                if (stream == null) {
                    try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(jar))) {
                        ZipEntry ze;
                        while ((ze = zis.getNextEntry()) != null) {
                            if (ze.getName().equals(resource)) {
                                Files.copy(zis, newFile);
                                break;
                            }
                        }
                    }
                    return newFile;
                }
                Path parent = newFile.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.copy(stream, newFile);
                return newFile;
            }
        } catch (IOException e) {
            LOGGER.error("Could not save {}, {}", resource, e);
        }
        return null;
    }

    public static int[] regionNameToCoords(String fileName) {
        int[] res = new int[2];
        int len = fileName.length() - 4;
        int val = 0;
        boolean reading = false;
        int index = 1;
        int numIndex = 1;
        for (int i = len; i >= 2; i--) {
            char c = fileName.charAt(i);
            if (!reading) {
                reading = (c == '.');
                continue;
            }
            switch (c) {
                case '-' -> val = -val;
                case '.' -> {
                    res[index--] = val;
                    if (index == -1) {
                        return res;
                    }
                    val = 0;
                    numIndex = 1;
                }
                default -> {
                    val = val + (c - 48) * numIndex;
                    numIndex *= 10;
                }
            }
        }
        res[index] = val;
        return res;
    }

    /**
     * Resolves a user-supplied file name within a directory, trying the known clipboard format extensions if needed.
     *
     * @param dir      the directory to resolve in
     * @param filename the user-supplied file name
     * @param format   the format to force the extension of, or {@code null} to probe
     * @param allowDir whether a matching directory is an acceptable result
     * @return the resolved path, or {@code null} if nothing matched or the name is not a valid path
     * @since 3.0.0
     */
    @Nullable
    public static Path resolve(Path dir, String filename, @Nullable ClipboardFormat format, boolean allowDir) {
        try {
            if (format != null) {
                if (!filename.matches(".*\\.\\w.*")) {
                    filename = filename + "." + format.getPrimaryFileExtension();
                }
                return MainUtil.resolveRelative(dir.resolve(filename));
            }
            if (allowDir) {
                Path file = MainUtil.resolveRelative(dir.resolve(filename));
                if (Files.isDirectory(file)) {
                    return file;
                }
            }
            if (filename.matches(".*\\.\\w.*")) {
                Path file = MainUtil.resolveRelative(dir.resolve(filename));
                if (Files.exists(file)) {
                    return file;
                }
            }
            for (ClipboardFormat f : ClipboardFormats.getAll()) {
                Path file = MainUtil.resolveRelative(dir.resolve(filename + "." + f.getPrimaryFileExtension()));
                if (Files.exists(file)) {
                    return file;
                }
            }
        } catch (InvalidPathException ignored) {
            // File.exists() reports false for names the file system can't represent; mirror that
        }
        return null;
    }

    /**
     * @deprecated use {@link #resolve(Path, String, ClipboardFormat, boolean)} instead
     */
    @Deprecated(forRemoval = true, since = "3.0.0")
    public static File resolve(File dir, String filename, @Nullable ClipboardFormat format, boolean allowDir) {
        Path result = resolve(dir.toPath(), filename, format, allowDir);
        return result == null ? null : result.toFile();
    }

    /**
     * Checks whether {@code file} is {@code dir} or located beneath it, after resolving symbolic links and {@code ..}
     * segments (also for paths that do not exist yet).
     *
     * @param dir  the directory
     * @param file the file to check, may be {@code null}
     * @return {@code true} if {@code file} is within {@code dir}
     * @throws IOException if a path cannot be resolved
     * @since 3.0.0
     */
    public static boolean isInSubDirectory(Path dir, @Nullable Path file) throws IOException {
        if (file == null) {
            return false;
        }
        return canonicalize(file).startsWith(canonicalize(dir));
    }

    /**
     * @deprecated use {@link #isInSubDirectory(Path, Path)} instead
     */
    @Deprecated(forRemoval = true, since = "3.0.0")
    public static boolean isInSubDirectory(File dir, File file) throws IOException {
        return file != null && isInSubDirectory(dir.toPath(), file.toPath());
    }

    /**
     * Equivalent of {@link File#getCanonicalFile()}: symlinks are resolved for the part of the path that exists,
     * the remainder is normalized lexically.
     */
    private static Path canonicalize(Path path) throws IOException {
        Path absolute = path.toAbsolutePath().normalize();
        Path existing = absolute;
        while (existing != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        if (existing == null) {
            return absolute;
        }
        return existing.toRealPath().resolve(existing.relativize(absolute)).normalize();
    }

    /**
     * Invokes {@code task} for every non-directory file beneath {@code directory}, following symbolic links.
     * Unreadable entries are skipped.
     *
     * @param directory the directory to walk
     * @param task      callback invoked for each file
     * @since 3.0.0
     */
    public static void iterateFiles(Path directory, Consumer<Path> task) {
        if (!Files.exists(directory)) {
            return;
        }
        try {
            Files.walkFileTree(directory, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    task.accept(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new AssertionError("walkFileTree will not throw IOException if the FileVisitor does not");
        }
    }

    /**
     * Iterates every chunk overlapping a region, invoking {@code task} once per chunk with the chunk's
     * coordinates and the bounds of the region within that chunk.
     *
     * <p>The array passed to {@code task} is populated as
     * {@code [chunkX, chunkZ, pos1x, pos1z, pos2x, pos2z, isEdge]}, where {@code pos1}/{@code pos2} describe the
     * bottom and top corners of the region clipped to the current chunk, and {@code isEdge} is {@code 1} if the
     * chunk is only partially covered by the region.
     *
     * @param region the region to iterate chunks over
     * @param task   callback invoked once per overlapping chunk; the array it receives is reused across calls
     * @since 3.0.0
     */
    public static void chunkTaskSync(RegionWrapper region, final Consumer<int[]> task) {
        final int p1x = region.minX;
        final int p1z = region.minZ;
        final int p2x = region.maxX;
        final int p2z = region.maxZ;
        final int bcx = p1x >> 4;
        final int bcz = p1z >> 4;
        final int tcx = p2x >> 4;
        final int tcz = p2z >> 4;
        final int[] value = new int[7];
        for (int x = bcx; x <= tcx; x++) {
            for (int z = bcz; z <= tcz; z++) {
                value[0] = x;
                value[1] = z;
                value[2] = value[0] << 4;
                value[3] = value[1] << 4;
                value[4] = value[2] + 15;
                value[5] = value[3] + 15;
                value[6] = 0;
                if (value[0] == bcx) {
                    value[2] = p1x;
                    value[6] = 1;
                }
                if (value[0] == tcx) {
                    value[4] = p2x;
                    value[6] = 1;
                }
                if (value[1] == bcz) {
                    value[3] = p1z;
                    value[6] = 1;
                }
                if (value[1] == tcz) {
                    value[5] = p2z;
                    value[6] = 1;
                }
                task.accept(value);
            }
        }
    }

    public static Object copyNd(Object arr) {
        if (arr.getClass().isArray()) {
            int innerArrayLength = Array.getLength(arr);
            Class<?> component = arr.getClass().getComponentType();
            Object newInnerArray = Array.newInstance(component, innerArrayLength);
            if (component.isPrimitive()) {
                arraycopy(arr, 0, newInnerArray, 0, innerArrayLength);
            } else {
                //copy each elem of the array
                for (int i = 0; i < innerArrayLength; i++) {
                    Object elem = copyNd(Array.get(arr, i));
                    Array.set(newInnerArray, i, elem);
                }
            }
            return newInnerArray;
        } else {
            return arr;//can't deep copy an opac object??
        }
    }

    public static String secToTime(long time) {
        StringBuilder toreturn = new StringBuilder();
        if (time >= 33868800) {
            int years = (int) (time / 33868800);
            int time1 = years * 33868800;
            time -= time1;
            toreturn.append(years).append("y ");
        }
        if (time >= 604800) {
            int weeks = (int) (time / 604800);
            time -= weeks * 604800L;
            toreturn.append(weeks).append("w ");
        }
        if (time >= 86400) {
            int days = (int) (time / 86400);
            time -= days * 86400L;
            toreturn.append(days).append("d ");
        }
        if (time >= 3600) {
            int hours = (int) (time / 3600);
            time -= hours * 3600L;
            toreturn.append(hours).append("h ");
        }
        if (time >= 60) {
            int minutes = (int) (time / 60);
            time -= minutes * 60L;
            toreturn.append(minutes).append("m ");
        }
        if (toreturn.equals("") || time > 0) {
            toreturn.append(time).append("s ");
        }
        return toreturn.toString().trim();
    }

    public static long timeToSec(String string) {
        if (MathMan.isInteger(string)) {
            return Long.parseLong(string);
        }
        string = string.toLowerCase(Locale.ROOT).trim().toLowerCase(Locale.ROOT);
        if (string.equalsIgnoreCase("false")) {
            return 0;
        }
        String[] split = string.split(" ");
        long time = 0;
        for (String value : split) {
            int nums = Integer.parseInt(value.replaceAll("[^\\d]", ""));
            String letters = value.replaceAll("[^a-z]", "");
            switch (letters) {
                case "week":
                case "weeks":
                case "wks":
                case "w":

                    time += 604800L * nums;
                case "days":
                case "day":
                case "d":
                    time += 86400L * nums;
                case "hour":
                case "hr":
                case "hrs":
                case "hours":
                case "h":
                    time += 3600L * nums;
                case "minutes":
                case "minute":
                case "mins":
                case "min":
                case "m":
                    time += 60L * nums;
                case "seconds":
                case "second":
                case "secs":
                case "sec":
                case "s":
                    time += nums;
            }
        }
        return time;
    }

    /**
     * Deletes all files beneath {@code directory} that were last modified more than {@code timeDiff} milliseconds ago.
     *
     * @param directory  the directory to clean
     * @param timeDiff   the maximum age in milliseconds
     * @param printDebug whether to log for each deleted file
     * @since 3.0.0
     */
    public static void deleteOlder(Path directory, final long timeDiff, boolean printDebug) {
        final long now = System.currentTimeMillis();
        ForkJoinPool pool = new ForkJoinPool();
        iterateFiles(directory, file -> {
            long age;
            try {
                age = now - Files.getLastModifiedTime(file).toMillis();
            } catch (IOException e) {
                return;
            }
            if (age > timeDiff) {
                pool.submit(() -> {
                    try {
                        Files.deleteIfExists(file);
                    } catch (IOException ignored) {
                        // Best effort, matches File#delete
                    }
                });
                Component msg = Caption.of("worldedit.schematic.delete.deleted");
                if (printDebug) {
                    LOGGER.info(msg.toString());
                }
            }
        });
        pool.shutdown();
        try {
            pool.awaitTermination(Long.MAX_VALUE, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            e.printStackTrace();
        }
    }

}
