package run.halo.sitemap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

class SitemapSnapshotServiceTest {

    @TempDir
    private Path cacheRoot;

    private SitemapSnapshotBuilder snapshotBuilder;
    private SitemapSettingsProvider settingsProvider;
    private SitemapSnapshotStore store;
    private SitemapSnapshotService service;
    private MutableClock clock;
    private URL siteUrl;
    private SitemapGeneratorOptions options;

    @BeforeEach
    void setUp() throws MalformedURLException {
        snapshotBuilder = mock(SitemapSnapshotBuilder.class);
        settingsProvider = mock(SitemapSettingsProvider.class);
        store = new SitemapSnapshotStore(cacheRoot);
        clock = new MutableClock(Instant.parse("2026-12-24T12:00:00Z"));
        when(settingsProvider.getRefreshInterval()).thenReturn(Mono.just(Duration.ofHours(6)));
        service = new SitemapSnapshotService(snapshotBuilder, store, settingsProvider, clock);
        siteUrl = new URL("https://halo.run");
        options = SitemapGeneratorOptions.builder().siteUrl(siteUrl).build();
    }

    @Test
    void buildsOnColdStartAndReusesPersistedSnapshot() throws IOException {
        when(snapshotBuilder.build(any(), any())).thenAnswer(invocation -> {
            Path staging = invocation.getArgument(1);
            writeSnapshotFiles(staging, List.of("posts-1.xml"));
            return Mono.just(new SitemapBuildResult(List.of("posts-1.xml"), 1));
        });

        var first = service.getIndex(options).block();
        var second = service.getIndex(options).block();
        var reloaded = new SitemapSnapshotService(snapshotBuilder, store, settingsProvider, clock)
                .getIndex(options)
                .block();

        assertNotNull(first);
        assertEquals(first.generationId(), second.generationId());
        assertEquals(first.generationId(), reloaded.generationId());
        assertEquals(1, reloaded.urlCount());
        assertTrue(Files.isRegularFile(reloaded.indexFile()));
        assertTrue(reloaded.pageFile("posts-1.xml").isPresent());
        verify(snapshotBuilder, times(1)).build(any(), any());
    }

    @Test
    void servesCurrentAndPreviousChildSitemaps() throws IOException {
        publish(List.of("posts-1.xml"), clock.instant().minus(Duration.ofHours(7)));
        publish(List.of("moments-1.xml"), clock.instant().minus(Duration.ofHours(1)));

        assertTrue(service.getPage(options, "moments-1.xml")
                .block()
                .orElseThrow()
                .toString()
                .endsWith("moments-1.xml"));
        assertTrue(service.getPage(options, "posts-1.xml")
                .block()
                .orElseThrow()
                .toString()
                .endsWith("posts-1.xml"));
        assertTrue(service.getPage(options, "../sitemap.xml").block().isEmpty());
        verifyNoInteractions(snapshotBuilder);
    }

    @Test
    void buildsSnapshotWhenChildSitemapIsRequestedOnColdStart() throws IOException {
        when(snapshotBuilder.build(any(), any())).thenAnswer(invocation -> {
            Path staging = invocation.getArgument(1);
            writeSnapshotFiles(staging, List.of("posts-1.xml"));
            return Mono.just(new SitemapBuildResult(List.of("posts-1.xml"), 1));
        });

        var page = service.getPage(options, "posts-1.xml").block();

        assertTrue(page.isPresent());
        assertTrue(Files.isRegularFile(page.get()));
        verify(snapshotBuilder, times(1)).build(any(), any());

        assertTrue(service.getPage(options, "missing-1.xml").block().isEmpty());
        verify(snapshotBuilder, times(1)).build(any(), any());
    }

    @Test
    void returnsStaleSnapshotWhileRefreshingInBackground() throws Exception {
        var old = publish(List.of("posts-1.xml"), clock.instant().minus(Duration.ofHours(7)));
        var buildGate = Sinks.<SitemapBuildResult>one();
        var buildStarted = new CountDownLatch(1);
        var stagingRef = new AtomicReference<Path>();
        when(snapshotBuilder.build(any(), any())).thenAnswer(invocation -> {
            stagingRef.set(invocation.getArgument(1));
            buildStarted.countDown();
            return buildGate.asMono();
        });

        var served = service.getIndex(options).block();

        assertNotNull(served);
        assertEquals(old.generationId(), served.generationId());
        assertTrue(buildStarted.await(2, TimeUnit.SECONDS));
        assertEquals(old.generationId(), service.getIndex(options).block().generationId());

        writeSnapshotFiles(stagingRef.get(), List.of("posts-2.xml"));
        buildGate.tryEmitValue(new SitemapBuildResult(List.of("posts-2.xml"), 1));
        awaitUntil(() -> store.loadCurrent(siteUrl)
                .map(snapshot -> !snapshot.generationId().equals(old.generationId()))
                .orElse(false));

        var refreshed = service.getIndex(options).block();
        assertNotNull(refreshed);
        assertEquals(
                List.of("posts-2.xml"), refreshed.pageFiles().keySet().stream().toList());
        assertEquals(clock.instant(), refreshed.generatedAt());
        verify(snapshotBuilder, times(1)).build(any(), any());
    }

    @Test
    void retainsSnapshotAndBacksOffAfterRefreshFailure() throws Exception {
        var old = publish(List.of("posts-1.xml"), clock.instant().minus(Duration.ofHours(7)));
        when(snapshotBuilder.build(any(), any())).thenReturn(Mono.error(new IllegalStateException("failed")));

        StepVerifier.create(service.refresh(options)).verifyError(IllegalStateException.class);

        assertEquals(
                old.generationId(), store.loadCurrent(siteUrl).orElseThrow().generationId());

        var servedDuringBackoff = service.getIndex(options).block();
        assertNotNull(servedDuringBackoff);
        assertEquals(old.generationId(), servedDuringBackoff.generationId());
        verify(snapshotBuilder, times(1)).build(any(), any());

        clock.advance(SitemapSnapshotService.REFRESH_RETRY_DELAY.plusSeconds(1));
        when(snapshotBuilder.build(any(), any())).thenAnswer(invocation -> {
            Path staging = invocation.getArgument(1);
            writeSnapshotFiles(staging, List.of("posts-3.xml"));
            return Mono.just(new SitemapBuildResult(List.of("posts-3.xml"), 1));
        });

        var servedBeforeRetry = service.getIndex(options).block();
        assertNotNull(servedBeforeRetry);
        assertEquals(old.generationId(), servedBeforeRetry.generationId());
        awaitUntil(() -> store.loadCurrent(siteUrl)
                .map(snapshot -> snapshot.pageFile("posts-3.xml").isPresent())
                .orElse(false));
        verify(snapshotBuilder, times(2)).build(any(), any());
    }

    @Test
    void backsOffColdStartBuildsAfterFailure() {
        when(snapshotBuilder.build(any(), any())).thenReturn(Mono.error(new IllegalStateException("failed")));

        StepVerifier.create(service.getIndex(options)).verifyError(IllegalStateException.class);
        StepVerifier.create(service.getIndex(options)).verifyError(IllegalStateException.class);

        verify(snapshotBuilder, times(1)).build(any(), any());

        clock.advance(SitemapSnapshotService.REFRESH_RETRY_DELAY.plusSeconds(1));
        when(snapshotBuilder.build(any(), any())).thenAnswer(invocation -> {
            Path staging = invocation.getArgument(1);
            writeSnapshotFiles(staging, List.of("posts-1.xml"));
            return Mono.just(new SitemapBuildResult(List.of("posts-1.xml"), 1));
        });

        assertNotNull(service.getIndex(options).block());
        verify(snapshotBuilder, times(2)).build(any(), any());
    }

    @Test
    void tracksAndClearsBuildFailure() {
        when(snapshotBuilder.build(any(), any())).thenReturn(Mono.error(new IllegalStateException("failed")));

        StepVerifier.create(service.refresh(options)).verifyError(IllegalStateException.class);

        var failure = service.getLastFailure(options).orElseThrow();
        assertEquals(clock.instant(), failure.occurredAt());
        assertEquals("failed", failure.message());

        service.clearFailureState(options);
        assertTrue(service.getLastFailure(options).isEmpty());

        when(snapshotBuilder.build(any(), any())).thenAnswer(invocation -> {
            Path staging = invocation.getArgument(1);
            writeSnapshotFiles(staging, List.of("posts-1.xml"));
            return Mono.just(new SitemapBuildResult(List.of("posts-1.xml"), 1));
        });
        assertNotNull(service.getIndex(options).block());
        verify(snapshotBuilder, times(2)).build(any(), any());
    }

    @Test
    void triggersBackgroundRefreshAndDeduplicatesConcurrentTriggers() throws Exception {
        var started = new CountDownLatch(1);
        var buildGate = Sinks.<SitemapBuildResult>one();
        when(snapshotBuilder.build(any(), any())).thenAnswer(invocation -> {
            Path staging = invocation.getArgument(1);
            writeSnapshotFiles(staging, List.of("posts-1.xml"));
            started.countDown();
            return buildGate.asMono();
        });

        assertTrue(service.triggerRefresh(options).block());
        assertTrue(started.await(2, TimeUnit.SECONDS));
        assertTrue(service.isRefreshing(options));
        assertFalse(service.triggerRefresh(options).block());

        buildGate.tryEmitValue(new SitemapBuildResult(List.of("posts-1.xml"), 1));
        awaitUntil(() -> !service.isRefreshing(options));

        assertTrue(store.loadCurrent(siteUrl)
                .map(snapshot -> snapshot.pageFile("posts-1.xml").isPresent())
                .orElse(false));
        verify(snapshotBuilder, times(1)).build(any(), any());
    }

    @Test
    void deduplicatesConcurrentColdStartBuilds() throws Exception {
        var started = new CountDownLatch(1);
        var buildGate = Sinks.<SitemapBuildResult>one();
        when(snapshotBuilder.build(any(), any())).thenAnswer(invocation -> {
            Path staging = invocation.getArgument(1);
            writeSnapshotFiles(staging, List.of("posts-1.xml"));
            started.countDown();
            return buildGate.asMono().thenReturn(new SitemapBuildResult(List.of("posts-1.xml"), 1));
        });

        var done = new CountDownLatch(10);
        var error = new AtomicReference<Throwable>();
        for (int i = 0; i < 10; i++) {
            service.getIndex(options).subscribe(snapshot -> done.countDown(), throwable -> {
                error.set(throwable);
                done.countDown();
            });
        }

        assertTrue(started.await(2, TimeUnit.SECONDS));
        buildGate.tryEmitValue(new SitemapBuildResult(List.of("posts-1.xml"), 1));
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertNull(error.get());
        assertFalse(store.loadCurrent(siteUrl).isEmpty());
        verify(snapshotBuilder, times(1)).build(any(), any());
    }

    @Test
    void reusesSnapshotWhenColdStartRecheckFindsPublishedSnapshot() throws IOException {
        var published = publish(List.of("posts-1.xml"), clock.instant());
        var firstLoad = new AtomicBoolean(true);
        var staleStore = new SitemapSnapshotStore(cacheRoot) {
            @Override
            Optional<SitemapSnapshot> loadCurrent(URL url) {
                if (firstLoad.compareAndSet(true, false)) {
                    return Optional.empty();
                }
                return super.loadCurrent(url);
            }
        };
        var coldStartService = new SitemapSnapshotService(snapshotBuilder, staleStore, settingsProvider, clock);

        var snapshot = coldStartService.getIndex(options).block();

        assertNotNull(snapshot);
        assertEquals(published.generationId(), snapshot.generationId());
        verifyNoInteractions(snapshotBuilder);
    }

    private SitemapSnapshot publish(List<String> pageFiles, Instant generatedAt) throws IOException {
        var staging = store.createStagingDirectory(siteUrl);
        writeSnapshotFiles(staging, pageFiles);
        store.publish(siteUrl, staging, new SitemapBuildResult(pageFiles, pageFiles.size()), generatedAt);
        return store.loadCurrent(siteUrl).orElseThrow();
    }

    private static void writeSnapshotFiles(Path staging, List<String> pageFiles) throws IOException {
        if (!pageFiles.isEmpty()) {
            Files.writeString(staging.resolve(SitemapSnapshotStore.INDEX_FILENAME), "<sitemapindex/>");
        }
        for (var pageFile : pageFiles) {
            Files.writeString(staging.resolve(pageFile), "<urlset/>");
        }
    }

    private static void awaitUntil(BooleanSupplier condition) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(condition.getAsBoolean(), "condition was not met within timeout");
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        private void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
