package run.halo.sitemap;

import java.time.Instant;

record SitemapBuildFailure(Instant occurredAt, String message) {}
