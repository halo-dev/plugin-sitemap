package run.halo.sitemap;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import lombok.Builder;
import lombok.Data;
import lombok.NonNull;
import run.halo.app.infra.utils.PathUtils;

/**
 * Sitemap generator options.
 *
 * @author guqing
 * @since 1.0.0
 */
@Data
@Builder
public class SitemapGeneratorOptions {
    /** All URLs in the generated sitemap(s) should appear under this base URL */
    @NonNull
    private URL siteUrl;

    @Builder.Default
    private DateTimeFormatter dateTimeFormatter = W3cDatetimeFormat.SECOND_FORMATTER;

    /**
     * Array of relative paths (wildcard pattern supported) to exclude from listing on sitemap .xml or sitemap-*.xml.
     *
     * <p>e.g.: ['/page-0', '/page-*', '/private/*'].
     */
    private Set<String> exclude;

    public SitemapXmlEntry transform(SitemapEntry entry) {
        String escapedUrl = UrlUtils.escapeSitemapUrl(entry.loc());
        String loc = UrlUtils.toURI(escapedUrl).normalize().toASCIIString();
        if (!PathUtils.isAbsoluteUri(loc)) {
            loc = getSiteUri().resolve(escapedUrl).normalize().toASCIIString();
        }
        var scheme = UrlUtils.toURI(loc).getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("Unsupported sitemap URL scheme: " + scheme);
        }
        return new SitemapXmlEntry(loc, entry.lastModifiedTime());
    }

    private URI getSiteUri() {
        try {
            return siteUrl.toURI();
        } catch (URISyntaxException e) {
            throw new RuntimeException(e);
        }
    }
}
