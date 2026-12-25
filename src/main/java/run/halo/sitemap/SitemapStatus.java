package run.halo.sitemap;

import java.util.List;

public record SitemapStatus(
        boolean cached,
        boolean refreshing,
        String siteUrl,
        String sitemapUrl,
        String generatedAt,
        String expiresAt,
        boolean expired,
        int refreshIntervalHours,
        int urlCount,
        int pageCount,
        long totalSizeBytes,
        List<SitemapFileInfo> files,
        SitemapBuildError lastFailure) {

    public SitemapStatus {
        files = files == null ? List.of() : List.copyOf(files);
    }
}
