package run.halo.sitemap;

import org.pf4j.ExtensionPoint;
import reactor.core.publisher.Flux;

/**
 * A source of URLs that will be included in the site's sitemap.
 *
 * <p>Implementations are contributed by plugins and discovered through Halo's extension point mechanism.
 */
public interface SitemapSource extends ExtensionPoint {

    /**
     * Stable, globally unique identifier of this source.
     *
     * <p>Only lowercase letters, digits and hyphens are allowed, for example {@code posts} or {@code moments}. It is
     * used as part of the child sitemap file name.
     *
     * @return stable and globally unique source name
     */
    String name();

    /**
     * Lists publicly accessible canonical URLs of this source.
     *
     * <p>Prefer root-relative paths such as {@code /moments/hello}. The sitemap plugin resolves them against the
     * current site URL and handles XML escaping, deduplication and splitting.
     *
     * @return URLs contributed by this source
     */
    Flux<SitemapEntry> list();
}
