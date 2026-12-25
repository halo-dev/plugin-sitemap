package run.halo.sitemap;

import java.time.Instant;

/**
 * Normalized sitemap entry ready to be serialized into XML.
 *
 * @param loc absolute URL, already XML-escaped
 * @param lastModifiedTime last modification time, may be {@code null}
 */
public record SitemapXmlEntry(String loc, Instant lastModifiedTime) {}
