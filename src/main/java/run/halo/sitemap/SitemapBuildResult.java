package run.halo.sitemap;

import java.util.List;

record SitemapBuildResult(List<String> pageFiles, int urlCount) {

    SitemapBuildResult {
        pageFiles = List.copyOf(pageFiles);
    }

    boolean isEmpty() {
        return pageFiles.isEmpty();
    }
}
