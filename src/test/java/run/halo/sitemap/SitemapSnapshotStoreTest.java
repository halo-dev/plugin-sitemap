package run.halo.sitemap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SitemapSnapshotStoreTest {

    @TempDir
    private Path cacheRoot;

    private SitemapSnapshotStore store;
    private URL siteUrl;

    @BeforeEach
    void setUp() throws MalformedURLException {
        store = new SitemapSnapshotStore(cacheRoot);
        siteUrl = new URL("https://halo.run");
    }

    @Test
    void publishesAndReloadsSnapshotFromDisk() throws IOException {
        var generatedAt = Instant.parse("2026-12-24T01:02:03Z");
        publish(siteUrl, List.of("posts-1.xml"), generatedAt);

        var snapshot = store.loadCurrent(siteUrl).orElseThrow();
        assertNotNull(snapshot.generationId());
        assertEquals(generatedAt, snapshot.generatedAt());
        assertEquals(1, snapshot.urlCount());
        assertFalse(snapshot.isEmpty());
        assertTrue(Files.isRegularFile(snapshot.indexFile()));
        assertTrue(snapshot.pageFile("posts-1.xml").isPresent());
        assertTrue(Files.isRegularFile(snapshot.pageFile("posts-1.xml").orElseThrow()));
        assertTrue(snapshot.pageFile("../sitemap.xml").isEmpty());

        var reloadedStore = new SitemapSnapshotStore(cacheRoot);
        var reloaded = reloadedStore.loadCurrent(siteUrl).orElseThrow();
        assertEquals(snapshot.generationId(), reloaded.generationId());
        assertEquals(generatedAt, reloaded.generatedAt());
        assertEquals(1, reloaded.pageFiles().size());
    }

    @Test
    void isolatesSnapshotsBySiteAndHandlesEmptySnapshot() throws IOException {
        publish(siteUrl, List.of(), Instant.parse("2026-12-24T01:02:03Z"));

        var snapshot = store.loadCurrent(siteUrl).orElseThrow();
        assertTrue(snapshot.isEmpty());
        assertTrue(snapshot.pageFiles().isEmpty());
        assertTrue(store.loadCurrent(new URL("https://other.halo.run")).isEmpty());
    }

    @Test
    void keepsCurrentAndPreviousGenerationsAndCleansOlderOnes() throws IOException {
        var first = publish(siteUrl, List.of("posts-1.xml"), Instant.parse("2026-12-24T01:00:00Z"));
        var second = publish(siteUrl, List.of("moments-1.xml"), Instant.parse("2026-12-24T02:00:00Z"));

        assertEquals(
                second.generationId(), store.loadCurrent(siteUrl).orElseThrow().generationId());
        assertEquals(
                first.generationId(), store.loadPrevious(siteUrl).orElseThrow().generationId());
        assertTrue(Files.isDirectory(first.directory()));

        var third = publish(siteUrl, List.of("posts-2.xml"), Instant.parse("2026-12-24T03:00:00Z"));

        assertEquals(
                third.generationId(), store.loadCurrent(siteUrl).orElseThrow().generationId());
        assertEquals(
                second.generationId(), store.loadPrevious(siteUrl).orElseThrow().generationId());
        assertFalse(Files.exists(first.directory()));
    }

    @Test
    void rejectsSnapshotWhenChildPageIsMissing() throws IOException {
        var snapshot = publish(siteUrl, List.of("posts-1.xml"), Instant.parse("2026-12-24T01:00:00Z"));

        Files.delete(snapshot.pageFile("posts-1.xml").orElseThrow());

        assertTrue(store.loadCurrent(siteUrl).isEmpty());
    }

    @Test
    void cleansStaleStagingDirectoriesOnPublish() throws IOException {
        var orphan = store.createStagingDirectory(siteUrl);
        Files.writeString(orphan.resolve("orphan.xml"), "<urlset/>");

        publish(siteUrl, List.of("posts-1.xml"), Instant.parse("2026-12-24T01:00:00Z"));

        assertFalse(Files.exists(orphan));
    }

    @Test
    void deleteAllRemovesEveryCachedSnapshot() throws IOException {
        publish(siteUrl, List.of("posts-1.xml"), Instant.parse("2026-12-24T01:00:00Z"));
        assertTrue(store.loadCurrent(siteUrl).isPresent());

        store.deleteAll();

        assertFalse(Files.exists(cacheRoot));
        assertTrue(store.loadCurrent(siteUrl).isEmpty());
    }

    private SitemapSnapshot publish(URL targetSite, List<String> pages, Instant generatedAt) throws IOException {
        var staging = store.createStagingDirectory(targetSite);
        if (!pages.isEmpty()) {
            Files.writeString(staging.resolve(SitemapSnapshotStore.INDEX_FILENAME), "<sitemapindex/>");
        }
        for (var page : pages) {
            Files.writeString(staging.resolve(page), "<urlset/>");
        }
        store.publish(targetSite, staging, new SitemapBuildResult(pages, pages.size()), generatedAt);
        return store.loadCurrent(targetSite).orElseThrow();
    }
}
