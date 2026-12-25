package run.halo.sitemap;

import java.util.List;

public record SitemapFileContent(
        SitemapFileInfo file, int totalEntries, int offset, int limit, boolean hasMore, List<SitemapUrlEntry> entries) {

    public SitemapFileContent {
        entries = entries == null ? List.of() : List.copyOf(entries);
    }
}
