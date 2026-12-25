package run.halo.sitemap;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link SitemapBuilder}.
 *
 * @author guqing
 * @since 1.0.0
 */
class SitemapBuilderTest {

    @Test
    void buildSitemapXml() {
        var lastModified = Instant.parse("2022-11-12T05:57:43Z");
        List<SitemapXmlEntry> entries = List.of(
                new SitemapXmlEntry("https://halo.run/about", lastModified),
                new SitemapXmlEntry("https://halo.run/categories", lastModified));
        String s = new SitemapBuilder().buildSitemapXml(entries);
        var lastmod = W3cDatetimeFormat.format(lastModified);
        assertEquals("""
            <?xml version="1.0" encoding="UTF-8"?>
            <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9"
                    xmlns:news="http://www.google.com/schemas/sitemap-news/0.9"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                    xsi:schemaLocation="http://www.sitemaps.org/schemas/sitemap/0.9 http://www.sitemaps.org/schemas/sitemap/0.9/sitemap.xsd"
                    xmlns:mobile="http://www.google.com/schemas/sitemap-mobile/1.0"
                    xmlns:image="http://www.google.com/schemas/sitemap-image/1.1"
                    xmlns:video="http://www.google.com/schemas/sitemap-video/1.1">
            <url><loc>https://halo.run/about</loc>
            <lastmod>%s</lastmod>
            </url>
            <url><loc>https://halo.run/categories</loc>
            <lastmod>%s</lastmod>
            </url>

            </urlset>
            """.formatted(lastmod, lastmod), s);
    }

    @Test
    void buildSitemapIndexXml() {
        var lastModified = Instant.parse("2024-05-06T07:17:15Z");
        var entries = List.of(
                new SitemapXmlEntry("https://halo.run/sitemaps/posts-1.xml", lastModified),
                new SitemapXmlEntry("https://halo.run/sitemaps/tags-1.xml", null));
        String xml = new SitemapBuilder().buildSitemapIndexXml(entries);
        assertEquals("""
            <?xml version="1.0" encoding="UTF-8"?>
            <sitemapindex xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
            <sitemap><loc>https://halo.run/sitemaps/posts-1.xml</loc><lastmod>%s</lastmod></sitemap>
            <sitemap><loc>https://halo.run/sitemaps/tags-1.xml</loc></sitemap>
            </sitemapindex>
            """.formatted(W3cDatetimeFormat.format(lastModified)), xml);
    }
}
