package run.halo.sitemap;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Builder class to generate xml for sitemap.
 *
 * @author guqing
 * @since 1.0.0
 */
public class SitemapBuilder {

    private static final String URLSET_HEADER = """
            <?xml version="1.0" encoding="UTF-8"?>
            <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9"
                    xmlns:news="http://www.google.com/schemas/sitemap-news/0.9"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                    xsi:schemaLocation="http://www.sitemaps.org/schemas/sitemap/0.9 http://www.sitemaps.org/schemas/sitemap/0.9/sitemap.xsd"
                    xmlns:mobile="http://www.google.com/schemas/sitemap-mobile/1.0"
                    xmlns:image="http://www.google.com/schemas/sitemap-image/1.1"
                    xmlns:video="http://www.google.com/schemas/sitemap-video/1.1">
            """;

    private static final String URLSET_FOOTER = "\n</urlset>\n";

    private static final String SITEMAP_INDEX_HEADER = """
            <?xml version="1.0" encoding="UTF-8"?>
            <sitemapindex xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
            """;

    private static final String SITEMAP_INDEX_FOOTER = "</sitemapindex>\n";

    private final DateTimeFormatter dateTimeFormatter;

    public SitemapBuilder() {
        this(W3cDatetimeFormat.SECOND_FORMATTER);
    }

    public SitemapBuilder(DateTimeFormatter dateTimeFormatter) {
        this.dateTimeFormatter = dateTimeFormatter;
    }

    public String withXMLTemplate(String content) {
        return URLSET_HEADER + content + URLSET_FOOTER;
    }

    /**
     * Normalize sitemap field keys to stay consistent with <xsd:sequence> order.
     *
     * @see <a href="https://www.w3schools.com/xml/el_sequence.asp">el_sequence</a>
     */
    public LinkedHashMap<String, String> normalizeSitemapEntry(SitemapXmlEntry sitemapEntry) {
        LinkedHashMap<String, String> sitemapEntryMap = new LinkedHashMap<>(2, 1);
        sitemapEntryMap.put("loc", sitemapEntry.loc());
        if (sitemapEntry.lastModifiedTime() != null) {
            sitemapEntryMap.put(
                    "lastmod", W3cDatetimeFormat.format(sitemapEntry.lastModifiedTime(), dateTimeFormatter));
        }
        return sitemapEntryMap;
    }

    String buildUrlEntryXml(SitemapXmlEntry sitemapEntry) {
        LinkedHashMap<String, String> entryMap = normalizeSitemapEntry(sitemapEntry);
        String urlFields = entryMap.entrySet().stream()
                .map(entry -> {
                    String key = entry.getKey();
                    String value = entry.getValue();
                    return """
                    <%s>%s</%s>
                    """.formatted(key, value, key);
                })
                .collect(Collectors.joining(""));
        return """
            <url>%s</url>
            """.formatted(urlFields);
    }

    public String buildSitemapXml(List<SitemapXmlEntry> sitemapEntries) {
        String content = sitemapEntries.stream().map(this::buildUrlEntryXml).collect(Collectors.joining(""));
        return withXMLTemplate(content);
    }

    void writeUrlsetStart(Writer writer) throws IOException {
        writer.write(URLSET_HEADER);
    }

    void writeUrlsetEnd(Writer writer) throws IOException {
        writer.write(URLSET_FOOTER);
    }

    public String buildSitemapIndexXml(List<SitemapXmlEntry> sitemapEntries) {
        String content =
                sitemapEntries.stream().map(this::buildSitemapIndexEntryXml).collect(Collectors.joining(""));
        return SITEMAP_INDEX_HEADER + content + SITEMAP_INDEX_FOOTER;
    }

    void writeSitemapIndexStart(Writer writer) throws IOException {
        writer.write(SITEMAP_INDEX_HEADER);
    }

    void writeSitemapIndexEnd(Writer writer) throws IOException {
        writer.write(SITEMAP_INDEX_FOOTER);
    }

    String buildSitemapIndexEntryXml(SitemapXmlEntry sitemapEntry) {
        LinkedHashMap<String, String> entryMap = normalizeSitemapEntry(sitemapEntry);
        String fields = entryMap.entrySet().stream()
                .map(entry -> "<%s>%s</%s>".formatted(entry.getKey(), entry.getValue(), entry.getKey()))
                .collect(Collectors.joining(""));
        return "<sitemap>%s</sitemap>\n".formatted(fields);
    }

    long emptyUrlsetOverheadBytes() {
        return withXMLTemplate("").getBytes(StandardCharsets.UTF_8).length;
    }

    long emptySitemapIndexOverheadBytes() {
        return (SITEMAP_INDEX_HEADER + SITEMAP_INDEX_FOOTER).getBytes(StandardCharsets.UTF_8).length;
    }
}
