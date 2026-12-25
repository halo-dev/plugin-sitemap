package run.halo.sitemap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Mono;

class SitemapConsoleServiceTest {

    @TempDir
    private Path cacheRoot;

    private SitemapSnapshotStore snapshotStore;
    private SitemapSnapshotService snapshotService;
    private SitemapSettingsProvider settingsProvider;
    private SitemapConsoleService consoleService;
    private URL siteUrl;
    private URL otherSiteUrl;
    private SitemapGeneratorOptions options;

    @BeforeEach
    void setUp() throws MalformedURLException {
        snapshotStore = new SitemapSnapshotStore(cacheRoot);
        snapshotService = mock(SitemapSnapshotService.class);
        settingsProvider = mock(SitemapSettingsProvider.class);
        consoleService = new SitemapConsoleService(snapshotService, snapshotStore, settingsProvider);
        siteUrl = new URL("https://halo.run");
        otherSiteUrl = new URL("https://other.halo.run");
        options = SitemapGeneratorOptions.builder().siteUrl(siteUrl).build();
        when(settingsProvider.getRefreshInterval()).thenReturn(Mono.just(Duration.ofHours(6)));
    }

    @Test
    void returnsEmptyStatusWhenNoSnapshotIsCached() {
        var status = consoleService.getStatus(options).block();

        assertNotNull(status);
        assertFalse(status.cached());
        assertFalse(status.refreshing());
        assertEquals("https://halo.run", status.siteUrl());
        assertEquals("https://halo.run/sitemap.xml", status.sitemapUrl());
        assertNull(status.generatedAt());
        assertNull(status.expiresAt());
        assertFalse(status.expired());
        assertEquals(6, status.refreshIntervalHours());
        assertEquals(0, status.urlCount());
        assertEquals(0, status.pageCount());
        assertEquals(0, status.totalSizeBytes());
        assertTrue(status.files().isEmpty());
        assertNull(status.lastFailure());
    }

    @Test
    void returnsSnapshotStatusWithSortedFilesAndFailure() throws IOException {
        var generatedAt = Instant.parse("2026-12-24T01:00:00Z");
        var pageXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                  <url>
                    <loc>https://halo.run/posts/one</loc>
                    <lastmod>2026-12-23T10:00:00Z</lastmod>
                  </url>
                  <url>
                    <loc>https://halo.run/posts/two</loc>
                  </url>
                </urlset>
                """;
        publish(siteUrl, """
                <?xml version="1.0" encoding="UTF-8"?>
                <sitemapindex xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                  <sitemap><loc>https://halo.run/sitemaps/posts-1.xml</loc></sitemap>
                  <sitemap><loc>https://halo.run/sitemaps/pages-1.xml</loc></sitemap>
                </sitemapindex>
                """, Map.of("posts-1.xml", pageXml, "pages-1.xml", pageXml), 4, generatedAt);
        when(snapshotService.isRefreshing(options)).thenReturn(true);
        when(snapshotService.isExpired(any(), eq(Duration.ofHours(6)))).thenReturn(true);
        when(snapshotService.getLastFailure(options))
                .thenReturn(Optional.of(new SitemapBuildFailure(Instant.parse("2026-12-25T00:00:00Z"), "数据源超时")));

        var status = consoleService.getStatus(options).block();

        assertNotNull(status);
        assertTrue(status.cached());
        assertTrue(status.refreshing());
        assertTrue(status.expired());
        assertEquals(generatedAt.toString(), status.generatedAt());
        assertEquals("2026-12-24T07:00:00Z", status.expiresAt());
        assertEquals(4, status.urlCount());
        assertEquals(2, status.pageCount());
        assertEquals(3, status.files().size());
        assertEquals(List.of("sitemap.xml", "pages-1.xml", "posts-1.xml"), filenames(status));

        var index = status.files().getFirst();
        assertEquals("/sitemap.xml", index.path());
        assertEquals("https://halo.run/sitemap.xml", index.url());
        assertEquals("index", index.source());
        assertTrue(index.index());

        var pages = status.files().get(1);
        assertEquals("pages-1.xml", pages.filename());
        assertEquals("/sitemaps/pages-1.xml", pages.path());
        assertEquals("https://halo.run/sitemaps/pages-1.xml", pages.url());
        assertEquals("pages", pages.source());
        assertFalse(pages.index());
        assertTrue(pages.sizeBytes() > 0);
        assertTrue(status.totalSizeBytes() >= pages.sizeBytes());
        assertNotNull(status.lastFailure());
        assertEquals("2026-12-25T00:00:00Z", status.lastFailure().occurredAt());
        assertEquals("数据源超时", status.lastFailure().message());
    }

    @Test
    void readsSitemapFileContentWithPagination() throws IOException {
        var xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                  <url><loc>https://halo.run/one</loc><lastmod>2026-12-01</lastmod></url>
                  <url><loc>https://halo.run/two</loc></url>
                  <url><loc>https://halo.run/three</loc><lastmod>2026-12-03</lastmod></url>
                  <url><loc>https://halo.run/four</loc></url>
                </urlset>
                """;
        publish(siteUrl, "<sitemapindex/>", Map.of("posts-1.xml", xml), 4, Instant.now());

        var content =
                consoleService.getFile(options, "posts-1.xml", 1, 2).block().orElseThrow();

        assertEquals("posts-1.xml", content.file().filename());
        assertEquals("posts", content.file().source());
        assertEquals(4, content.totalEntries());
        assertEquals(1, content.offset());
        assertEquals(2, content.limit());
        assertTrue(content.hasMore());
        assertEquals(
                List.of(
                        new SitemapUrlEntry("https://halo.run/two", null),
                        new SitemapUrlEntry("https://halo.run/three", "2026-12-03")),
                content.entries());

        var lastPage =
                consoleService.getFile(options, "posts-1.xml", 2, 2).block().orElseThrow();
        assertFalse(lastPage.hasMore());
        assertEquals(2, lastPage.entries().size());

        var beyondEnd =
                consoleService.getFile(options, "posts-1.xml", 10, 2).block().orElseThrow();
        assertTrue(beyondEnd.entries().isEmpty());
        assertFalse(beyondEnd.hasMore());
    }

    @Test
    void readsIndexEntries() throws IOException {
        var indexXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <sitemapindex xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                  <sitemap>
                    <loc>https://halo.run/sitemaps/posts-1.xml</loc>
                    <lastmod>2026-12-24T01:00:00Z</lastmod>
                  </sitemap>
                </sitemapindex>
                """;
        publish(siteUrl, indexXml, Map.of("posts-1.xml", "<urlset/>"), 1, Instant.now());

        var content =
                consoleService.getFile(options, "sitemap.xml", 0, 200).block().orElseThrow();

        assertTrue(content.file().index());
        assertEquals("index", content.file().source());
        assertEquals(
                List.of(new SitemapUrlEntry("https://halo.run/sitemaps/posts-1.xml", "2026-12-24T01:00:00Z")),
                content.entries());
    }

    @Test
    void returnsEmptyForUnknownOrMissingFiles() throws IOException {
        assertTrue(
                consoleService.getFile(options, "sitemap.xml", 0, 200).block().isEmpty());

        publish(siteUrl, "<sitemapindex/>", Map.of("posts-1.xml", "<urlset/>"), 0, Instant.now());

        assertTrue(
                consoleService.getFile(options, "missing-1.xml", 0, 200).block().isEmpty());
        assertTrue(consoleService
                .getFile(options, "../sitemap.xml", 0, 200)
                .block()
                .isEmpty());
        assertTrue(
                consoleService.getFile(options, "sitemap.xml", 0, 200).block().isPresent());
    }

    @Test
    void clearCacheDeletesOnlyCurrentSiteAndClearsFailure() throws IOException {
        publish(siteUrl, "<sitemapindex/>", Map.of("posts-1.xml", "<urlset/>"), 1, Instant.now());
        publish(otherSiteUrl, "<sitemapindex/>", Map.of("pages-1.xml", "<urlset/>"), 1, Instant.now());

        var status = consoleService.clearCache(options).block();

        assertNotNull(status);
        assertFalse(status.cached());
        assertTrue(snapshotStore.loadCurrent(siteUrl).isEmpty());
        assertTrue(snapshotStore.loadCurrent(otherSiteUrl).isPresent());
        verify(snapshotService).clearFailureState(options);
    }

    @Test
    void clearCacheFailsWhileRefreshing() throws IOException {
        publish(siteUrl, "<sitemapindex/>", Map.of("posts-1.xml", "<urlset/>"), 1, Instant.now());
        when(snapshotService.isRefreshing(options)).thenReturn(true);

        var error = assertThrows(
                IllegalStateException.class,
                () -> consoleService.clearCache(options).block());

        assertTrue(error.getMessage().contains("正在重建"));
        assertTrue(snapshotStore.loadCurrent(siteUrl).isPresent());
    }

    @Test
    void refreshStartsBuildAndReturnsLatestStatus() {
        when(snapshotService.triggerRefresh(options)).thenReturn(Mono.just(true));
        when(snapshotService.isRefreshing(options)).thenReturn(true);

        var status = consoleService.refresh(options).block();

        assertNotNull(status);
        assertTrue(status.refreshing());
        verify(snapshotService).triggerRefresh(options);
    }

    private static List<String> filenames(SitemapStatus status) {
        return status.files().stream().map(SitemapFileInfo::filename).toList();
    }

    private void publish(
            URL targetSite, String indexXml, Map<String, String> pageFiles, int urlCount, Instant generatedAt)
            throws IOException {
        var staging = snapshotStore.createStagingDirectory(targetSite);
        Files.writeString(staging.resolve(SitemapSnapshotStore.INDEX_FILENAME), indexXml);
        pageFiles.forEach((filename, content) -> {
            try {
                Files.writeString(staging.resolve(filename), content);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        snapshotStore.publish(
                targetSite,
                staging,
                new SitemapBuildResult(pageFiles.keySet().stream().sorted().toList(), urlCount),
                generatedAt);
    }
}
