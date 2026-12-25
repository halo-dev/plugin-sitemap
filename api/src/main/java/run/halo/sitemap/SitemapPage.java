package run.halo.sitemap;

import java.util.List;

/**
 * One page of entries returned by a {@link SitemapSource}.
 *
 * @param entries entries in this page, may be empty
 * @param hasNext whether more pages are available after this page
 */
public record SitemapPage(List<SitemapEntry> entries, boolean hasNext) {

    /** Creates a page and makes a defensive copy of the entries. */
    public SitemapPage {
        entries = entries == null ? List.of() : List.copyOf(entries);
    }

    /**
     * Creates an empty final page.
     *
     * @return an empty page without next page
     */
    public static SitemapPage empty() {
        return new SitemapPage(List.of(), false);
    }
}
