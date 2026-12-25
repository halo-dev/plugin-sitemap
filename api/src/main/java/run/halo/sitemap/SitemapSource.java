package run.halo.sitemap;

import org.pf4j.ExtensionPoint;
import reactor.core.publisher.Mono;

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
     * Lists one page of publicly accessible canonical URLs of this source.
     *
     * <p>Pages are numbered from {@code 1}. The sitemap plugin calls this method repeatedly until
     * {@link SitemapPage#hasNext()} returns {@code false}. An implementation must not return more than {@code size}
     * entries in one page, and should use {@code size} as its query page size instead of loading all data at once. A
     * page may be empty while {@code hasNext} is {@code true} when entries are filtered after querying, but avoid long
     * runs of empty pages.
     *
     * <p>Prefer root-relative paths such as {@code /moments/hello}. The sitemap plugin resolves them against the
     * current site URL and handles XML escaping, deduplication and splitting. Only return public, canonical URLs;
     * exclude drafts, private, deleted or redirected pages.
     *
     * @param page 1-based page number
     * @param size maximum number of entries requested for this page
     * @return one page of URLs contributed by this source
     */
    Mono<SitemapPage> list(int page, int size);
}
