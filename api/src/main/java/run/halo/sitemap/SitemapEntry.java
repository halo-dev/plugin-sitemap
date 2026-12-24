package run.halo.sitemap;

import java.time.Instant;

/**
 * An entry contributed by a {@link SitemapSource}.
 *
 * @param loc raw URL or root-relative path, without XML escaping
 * @param lastModifiedTime last modification time, may be {@code null}
 */
public record SitemapEntry(String loc, Instant lastModifiedTime) {

    /**
     * Creates an entry without a last modification time.
     *
     * @param loc raw URL or root-relative path
     */
    public SitemapEntry(String loc) {
        this(loc, null);
    }
}
