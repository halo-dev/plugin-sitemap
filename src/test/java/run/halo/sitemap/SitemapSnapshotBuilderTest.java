package run.halo.sitemap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.MalformedURLException;
import java.net.URL;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import run.halo.app.plugin.extensionpoint.ExtensionGetter;

class SitemapSnapshotBuilderTest {

    private ExtensionGetter extensionGetter;
    private SitemapSnapshotBuilder builder;
    private SitemapGeneratorOptions options;

    @BeforeEach
    void setUp() throws MalformedURLException {
        extensionGetter = mock(ExtensionGetter.class);
        builder = new SitemapSnapshotBuilder(extensionGetter);
        options = SitemapGeneratorOptions.builder()
                .siteUrl(new URL("https://halo.run"))
                .build();
    }

    @Test
    void buildsIndexAndChildPagesFromSources() {
        var postModified = Instant.parse("2024-05-06T07:17:15Z");
        var momentModified = Instant.parse("2024-05-07T08:00:00Z");
        when(extensionGetter.getEnabledExtensions(SitemapSource.class))
                .thenReturn(Flux.just(
                        source(
                                "posts",
                                Flux.just(
                                        new SitemapEntry("/posts/a?x=1&y=2", postModified),
                                        new SitemapEntry("/posts/b"),
                                        new SitemapEntry("/shared"))),
                        source(
                                "moments",
                                Flux.just(
                                        new SitemapEntry("/moments/1", momentModified),
                                        new SitemapEntry("/shared", momentModified))),
                        source("broken", Flux.error(new IllegalStateException("boom"))),
                        source("invalid_name", Flux.just(new SitemapEntry("/ignored")))));

        var snapshot = builder.build(options).block();

        assertNotBlank(snapshot);
        assertTrue(snapshot.indexXml().contains("<loc>https://halo.run/sitemaps/moments-1.xml</loc>"));
        assertTrue(snapshot.indexXml().contains("<loc>https://halo.run/sitemaps/posts-1.xml</loc>"));
        assertFalse(snapshot.indexXml().contains("broken"));
        assertFalse(snapshot.indexXml().contains("invalid_name"));

        var postsXml = snapshot.pageXml("posts-1.xml").orElseThrow();
        assertTrue(postsXml.contains("<loc>https://halo.run/posts/a?x=1&amp;y=2</loc>"));
        assertTrue(postsXml.contains("<loc>https://halo.run/posts/b</loc>"));
        assertFalse(postsXml.contains("/shared"));
        assertTrue(postsXml.contains(W3cDatetimeFormat.format(postModified)));

        var momentsXml = snapshot.pageXml("moments-1.xml").orElseThrow();
        assertTrue(momentsXml.contains("<loc>https://halo.run/moments/1</loc>"));
        assertTrue(momentsXml.contains("<loc>https://halo.run/shared</loc>"));
        assertTrue(snapshot.pageXml("invalid_name-1.xml").isEmpty());
        assertTrue(snapshot.pageXml("broken-1.xml").isEmpty());
    }

    @Test
    void splitsSourceAcrossPagesAtUrlLimit() {
        var entries = Flux.range(0, SitemapSnapshotBuilder.MAX_URLS_PER_SITEMAP + 1)
                .map(index -> new SitemapEntry("/p/" + index));
        when(extensionGetter.getEnabledExtensions(SitemapSource.class)).thenReturn(Flux.just(source("bulk", entries)));

        var snapshot = builder.build(options).block();

        assertNotBlank(snapshot);
        assertEquals(2, snapshot.pageXmlByFilename().size());
        var firstPage = snapshot.pageXml("bulk-1.xml").orElseThrow();
        var secondPage = snapshot.pageXml("bulk-2.xml").orElseThrow();
        assertTrue(firstPage.contains("<loc>https://halo.run/p/0</loc>"));
        assertTrue(firstPage.contains("<loc>https://halo.run/p/49999</loc>"));
        assertFalse(firstPage.contains("<loc>https://halo.run/p/50000</loc>"));
        assertTrue(secondPage.contains("<loc>https://halo.run/p/50000</loc>"));
        assertTrue(snapshot.indexXml().contains("<loc>https://halo.run/sitemaps/bulk-1.xml</loc>"));
        assertTrue(snapshot.indexXml().contains("<loc>https://halo.run/sitemaps/bulk-2.xml</loc>"));
    }

    @Test
    void returnsEmptySnapshotWhenNoEntries() {
        when(extensionGetter.getEnabledExtensions(SitemapSource.class)).thenReturn(Flux.empty());

        var snapshot = builder.build(options).block();

        assertTrue(snapshot.isEmpty());
        assertEquals("", snapshot.indexXml());
        assertTrue(snapshot.pageXml("posts-1.xml").isEmpty());
    }

    @Test
    void keepsFirstSourceWhenNamesConflict() {
        when(extensionGetter.getEnabledExtensions(SitemapSource.class))
                .thenReturn(Flux.just(
                        source("posts", Flux.just(new SitemapEntry("/first"))),
                        source("posts", Flux.just(new SitemapEntry("/second")))));

        var snapshot = builder.build(options).block();

        assertNotBlank(snapshot);
        var postsXml = snapshot.pageXml("posts-1.xml").orElseThrow();
        assertTrue(postsXml.contains("<loc>https://halo.run/first</loc>"));
        assertFalse(postsXml.contains("/second"));
    }

    @Test
    void skipsTimedOutSourceAndKeepsOthers() {
        when(extensionGetter.getEnabledExtensions(SitemapSource.class))
                .thenReturn(Flux.just(
                        source("stuck", Flux.never()), source("healthy", Flux.just(new SitemapEntry("/healthy")))));

        StepVerifier.withVirtualTime(() -> builder.build(options))
                .thenAwait(Duration.ofSeconds(11))
                .assertNext(snapshot -> {
                    assertNotBlank(snapshot);
                    assertTrue(snapshot.pageXmlByFilename().containsKey("healthy-1.xml"));
                    assertTrue(snapshot.pageXml("healthy-1.xml")
                            .orElseThrow()
                            .contains("<loc>https://halo.run/healthy</loc>"));
                    assertFalse(snapshot.pageXmlByFilename().containsKey("stuck-1.xml"));
                })
                .verifyComplete();
    }

    private SitemapSource source(String name, Flux<SitemapEntry> entries) {
        return new SitemapSource() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public Flux<SitemapEntry> list() {
                return entries;
            }
        };
    }

    private static void assertNotBlank(SitemapSnapshot snapshot) {
        assertFalse(snapshot.isEmpty());
        assertFalse(snapshot.indexXml().isBlank());
    }
}
