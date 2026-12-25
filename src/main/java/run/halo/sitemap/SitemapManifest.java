package run.halo.sitemap;

import java.time.Instant;
import java.util.List;

record SitemapManifest(
        int schemaVersion,
        Instant generatedAt,
        String siteUrl,
        String indexFile,
        List<String> pageFiles,
        int urlCount) {

    static final int CURRENT_SCHEMA_VERSION = 1;

    SitemapManifest {
        pageFiles = pageFiles == null ? List.of() : List.copyOf(pageFiles);
    }
}
