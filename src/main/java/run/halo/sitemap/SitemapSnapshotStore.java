package run.halo.sitemap;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;
import run.halo.app.plugin.PluginsRootGetter;

@Slf4j
@Component
public class SitemapSnapshotStore {

    static final String INDEX_FILENAME = "sitemap.xml";
    private static final String CACHE_DIR = "sitemap-cache";
    private static final String MANIFEST_FILENAME = "manifest.json";
    private static final String CURRENT_FILENAME = "current";
    private static final String GENERATIONS_DIR = "generations";
    private static final String STAGING_DIR = "staging";
    private static final Pattern PAGE_FILE_PATTERN = Pattern.compile("[a-z0-9][a-z0-9-]*-\\d+\\.xml");
    private static final Pattern GENERATION_ID_PATTERN =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Path cacheRoot;

    @Autowired
    public SitemapSnapshotStore(PluginsRootGetter pluginsRootGetter) {
        this(pluginsRootGetter.get().resolve(CACHE_DIR));
    }

    SitemapSnapshotStore(Path cacheRoot) {
        this.cacheRoot = cacheRoot.toAbsolutePath().normalize();
    }

    public void deleteAll() {
        deleteRecursivelyQuietly(cacheRoot);
    }

    void deleteSite(URL siteUrl) {
        deleteRecursivelyQuietly(siteDirectory(siteUrl));
    }

    String siteKey(URL siteUrl) {
        try {
            var digest = MessageDigest.getInstance("SHA-256")
                    .digest(siteUrl.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    Path createStagingDirectory(URL siteUrl) {
        var stagingRoot = siteDirectory(siteUrl).resolve(STAGING_DIR);
        try {
            Files.createDirectories(stagingRoot);
            return Files.createDirectory(stagingRoot.resolve(UUID.randomUUID().toString()));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to create sitemap staging directory for " + siteUrl, e);
        }
    }

    void publish(URL siteUrl, Path stagingDirectory, SitemapBuildResult result, Instant generatedAt) {
        var siteDirectory = siteDirectory(siteUrl);
        var generationId = UUID.randomUUID().toString();
        var manifest = new SitemapManifest(
                SitemapManifest.CURRENT_SCHEMA_VERSION,
                generatedAt,
                siteUrl.toString(),
                result.isEmpty() ? null : INDEX_FILENAME,
                result.pageFiles(),
                result.urlCount());
        try {
            writeManifest(stagingDirectory.resolve(MANIFEST_FILENAME), manifest);
            var generationsDirectory = siteDirectory.resolve(GENERATIONS_DIR);
            Files.createDirectories(generationsDirectory);
            var generationDirectory = generationsDirectory.resolve(generationId);
            moveAtomically(stagingDirectory, generationDirectory, false);
            var previousGeneration =
                    readPointer(siteDirectory).map(GenerationPointer::current).orElse(null);
            writePointer(siteDirectory, new GenerationPointer(generationId, previousGeneration));
            cleanupGenerations(generationsDirectory, generationId, previousGeneration);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to publish sitemap snapshot for " + siteUrl, e);
        }
        cleanupStaging(siteDirectory);
    }

    Optional<SitemapSnapshot> loadCurrent(URL siteUrl) {
        var siteDirectory = siteDirectory(siteUrl);
        return readPointer(siteDirectory)
                .map(GenerationPointer::current)
                .flatMap(generationId -> loadGeneration(siteDirectory, generationId, siteUrl));
    }

    Optional<SitemapSnapshot> loadPrevious(URL siteUrl) {
        var siteDirectory = siteDirectory(siteUrl);
        return readPointer(siteDirectory)
                .map(GenerationPointer::previous)
                .flatMap(generationId -> loadGeneration(siteDirectory, generationId, siteUrl));
    }

    void discard(Path stagingDirectory) {
        deleteRecursivelyQuietly(stagingDirectory);
    }

    private Path siteDirectory(URL siteUrl) {
        return cacheRoot.resolve(siteKey(siteUrl));
    }

    private Optional<SitemapSnapshot> loadGeneration(Path siteDirectory, String generationId, URL siteUrl) {
        if (generationId == null || !GENERATION_ID_PATTERN.matcher(generationId).matches()) {
            log.warn("Skip sitemap snapshot with invalid generation id [{}]", generationId);
            return Optional.empty();
        }
        var directory = siteDirectory.resolve(GENERATIONS_DIR).resolve(generationId);
        var manifestPath = directory.resolve(MANIFEST_FILENAME);
        if (!Files.isRegularFile(manifestPath)) {
            log.warn("Sitemap snapshot manifest [{}] is missing", manifestPath);
            return Optional.empty();
        }
        try {
            var manifest = readManifest(manifestPath);
            if (manifest.schemaVersion() != SitemapManifest.CURRENT_SCHEMA_VERSION) {
                log.warn(
                        "Skip sitemap snapshot [{}] with unsupported schema version [{}]",
                        directory,
                        manifest.schemaVersion());
                return Optional.empty();
            }
            if (!siteUrl.toString().equals(manifest.siteUrl())) {
                log.warn("Skip sitemap snapshot [{}] generated for another site [{}]", directory, manifest.siteUrl());
                return Optional.empty();
            }
            Path indexPath = null;
            if (manifest.indexFile() != null) {
                if (!INDEX_FILENAME.equals(manifest.indexFile())) {
                    log.warn(
                            "Skip sitemap snapshot [{}] with invalid index file [{}]", directory, manifest.indexFile());
                    return Optional.empty();
                }
                indexPath = directory.resolve(INDEX_FILENAME);
                if (!Files.isRegularFile(indexPath)) {
                    log.warn("Sitemap snapshot index [{}] is missing", indexPath);
                    return Optional.empty();
                }
            }

            var pageFiles = new LinkedHashMap<String, Path>();
            for (var pageFile : manifest.pageFiles()) {
                if (!PAGE_FILE_PATTERN.matcher(pageFile).matches()) {
                    log.warn("Skip sitemap snapshot [{}] with invalid page [{}]", directory, pageFile);
                    return Optional.empty();
                }
                var pagePath = directory.resolve(pageFile);
                if (!Files.isRegularFile(pagePath)) {
                    log.warn("Sitemap page [{}] is missing in snapshot [{}]", pageFile, directory);
                    return Optional.empty();
                }
                pageFiles.put(pageFile, pagePath);
            }
            if (pageFiles.size() != manifest.pageFiles().size() || (indexPath == null) != pageFiles.isEmpty()) {
                log.warn("Skip sitemap snapshot [{}] because its manifest is inconsistent", directory);
                return Optional.empty();
            }
            return Optional.of(new SitemapSnapshot(
                    generationId, directory, manifest.generatedAt(), indexPath, pageFiles, manifest.urlCount()));
        } catch (IOException | RuntimeException e) {
            log.warn("Failed to load sitemap snapshot [{}]", directory, e);
            return Optional.empty();
        }
    }

    private void writeManifest(Path path, SitemapManifest manifest) throws IOException {
        var root = MAPPER.createObjectNode();
        root.put("schemaVersion", manifest.schemaVersion());
        root.put("generatedAt", manifest.generatedAt().toString());
        root.put("siteUrl", manifest.siteUrl());
        if (manifest.indexFile() == null) {
            root.putNull("indexFile");
        } else {
            root.put("indexFile", manifest.indexFile());
        }
        ArrayNode pages = root.putArray("pages");
        manifest.pageFiles().forEach(pages::add);
        root.put("urlCount", manifest.urlCount());
        Files.writeString(
                path,
                MAPPER.writeValueAsString(root),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
    }

    private SitemapManifest readManifest(Path path) throws IOException {
        JsonNode root = MAPPER.readTree(path.toFile());
        var pages = new ArrayList<String>();
        var pagesNode = root.path("pages");
        if (pagesNode.isArray()) {
            pagesNode.forEach(node -> pages.add(node.asText()));
        }
        var indexNode = root.get("indexFile");
        var indexFile = indexNode == null || indexNode.isNull() ? null : indexNode.asText();
        return new SitemapManifest(
                root.path("schemaVersion").asInt(),
                Instant.parse(root.path("generatedAt").asText()),
                root.path("siteUrl").asText(),
                indexFile,
                pages,
                root.path("urlCount").asInt());
    }

    private void writePointer(Path siteDirectory, GenerationPointer pointer) throws IOException {
        var temp = siteDirectory.resolve(CURRENT_FILENAME + ".tmp");
        var content = pointer.current() + "\n" + (pointer.previous() == null ? "" : pointer.previous()) + "\n";
        Files.writeString(
                temp,
                content,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
        moveAtomically(temp, siteDirectory.resolve(CURRENT_FILENAME), true);
    }

    private Optional<GenerationPointer> readPointer(Path siteDirectory) {
        var path = siteDirectory.resolve(CURRENT_FILENAME);
        if (!Files.isRegularFile(path)) {
            return Optional.empty();
        }
        try {
            var lines = Files.readAllLines(path, StandardCharsets.UTF_8);
            if (lines.isEmpty()) {
                return Optional.empty();
            }
            var current = lines.getFirst().trim();
            if (!GENERATION_ID_PATTERN.matcher(current).matches()) {
                log.warn("Skip sitemap snapshot with invalid current generation [{}]", current);
                return Optional.empty();
            }
            String previous = null;
            if (lines.size() > 1 && !lines.get(1).isBlank()) {
                previous = lines.get(1).trim();
                if (!GENERATION_ID_PATTERN.matcher(previous).matches()) {
                    log.warn("Skip sitemap snapshot with invalid previous generation [{}]", previous);
                    previous = null;
                }
            }
            return Optional.of(new GenerationPointer(current, previous));
        } catch (IOException e) {
            log.warn("Failed to read sitemap snapshot pointer [{}]", path, e);
            return Optional.empty();
        }
    }

    private void cleanupGenerations(Path generationsDirectory, String current, String previous) {
        try (Stream<Path> children = Files.list(generationsDirectory)) {
            children.filter(Files::isDirectory)
                    .filter(path -> {
                        var name = path.getFileName().toString();
                        return !name.equals(current) && !name.equals(previous);
                    })
                    .forEach(this::deleteRecursivelyQuietly);
        } catch (IOException e) {
            log.warn("Failed to clean old sitemap generations in [{}]", generationsDirectory, e);
        }
    }

    private void cleanupStaging(Path siteDirectory) {
        var stagingDirectory = siteDirectory.resolve(STAGING_DIR);
        if (!Files.isDirectory(stagingDirectory)) {
            return;
        }
        try (Stream<Path> children = Files.list(stagingDirectory)) {
            children.forEach(this::deleteRecursivelyQuietly);
        } catch (IOException e) {
            log.warn("Failed to clean stale sitemap staging directories in [{}]", stagingDirectory, e);
        }
    }

    private static void moveAtomically(Path source, Path target, boolean replaceExisting) throws IOException {
        CopyOption[] atomicOptions = replaceExisting
                ? new CopyOption[] {StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING}
                : new CopyOption[] {StandardCopyOption.ATOMIC_MOVE};
        try {
            Files.move(source, target, atomicOptions);
        } catch (AtomicMoveNotSupportedException e) {
            if (replaceExisting) {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.move(source, target);
            }
        }
    }

    private void deleteRecursivelyQuietly(Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try {
            FileSystemUtils.deleteRecursively(path);
        } catch (IOException e) {
            log.warn("Failed to delete sitemap cache path [{}]", path, e);
        }
    }

    private record GenerationPointer(String current, String previous) {}
}
