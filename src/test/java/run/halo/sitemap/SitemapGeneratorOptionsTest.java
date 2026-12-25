package run.halo.sitemap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.MalformedURLException;
import java.net.URL;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link SitemapGeneratorOptions}.
 *
 * @author guqing
 * @since 1.0.0
 */
class SitemapGeneratorOptionsTest {

    @Test
    void transform() throws MalformedURLException {
        SitemapGeneratorOptions options = SitemapGeneratorOptions.builder()
                .siteUrl(new URL("https://halo.run"))
                .build();

        SitemapXmlEntry entry = options.transform(new SitemapEntry("/about"));
        assertEquals("https://halo.run/about", entry.loc());
        assertNull(entry.lastModifiedTime());

        entry = options.transform(new SitemapEntry("/archives"));
        assertEquals("https://halo.run/archives", entry.loc());
        assertNull(entry.lastModifiedTime());

        entry = options.transform(new SitemapEntry("/categories/ümlat/>&>中"));
        assertEquals("https://halo.run/categories/%C3%BCmlat/&gt;&amp;&gt;%E4%B8%AD", entry.loc());
        assertNull(entry.lastModifiedTime());

        entry = options.transform(new SitemapEntry("https://guqing.xyz/hello-中国<>&"));
        assertEquals("https://guqing.xyz/hello-%E4%B8%AD%E5%9B%BD&lt;&gt;&amp;", entry.loc());
        assertNull(entry.lastModifiedTime());

        var lastModified = Instant.parse("2024-05-06T07:17:15Z");
        entry = options.transform(new SitemapEntry("/about", lastModified));
        assertEquals(lastModified, entry.lastModifiedTime());
    }

    @Test
    void transformRejectsUnsupportedScheme() throws MalformedURLException {
        SitemapGeneratorOptions options = SitemapGeneratorOptions.builder()
                .siteUrl(new URL("https://halo.run"))
                .build();
        assertThrows(IllegalArgumentException.class, () -> options.transform(new SitemapEntry("javascript:alert(1)")));
    }
}
