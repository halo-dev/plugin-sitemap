package run.halo.sitemap;

import java.util.Map;
import java.util.Optional;

public record SitemapSnapshot(String indexXml, Map<String, String> pageXmlByFilename) {

    public SitemapSnapshot {
        pageXmlByFilename = Map.copyOf(pageXmlByFilename);
    }

    public boolean isEmpty() {
        return pageXmlByFilename.isEmpty();
    }

    public Optional<String> pageXml(String filename) {
        return Optional.ofNullable(pageXmlByFilename.get(filename));
    }
}
