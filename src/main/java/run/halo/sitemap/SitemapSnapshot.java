package run.halo.sitemap;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

public record SitemapSnapshot(
        String generationId,
        Path directory,
        Instant generatedAt,
        Path indexFile,
        Map<String, Path> pageFiles,
        int urlCount) {

    public SitemapSnapshot {
        pageFiles = Map.copyOf(pageFiles);
    }

    public boolean isEmpty() {
        return indexFile == null;
    }

    public Optional<Path> pageFile(String filename) {
        return Optional.ofNullable(pageFiles.get(filename));
    }
}
