package run.halo.sitemap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import run.halo.app.plugin.extensionpoint.ExtensionGetter;

class SitemapSnapshotBuilderTest {

    @TempDir
    private Path directory;

    private ExtensionGetter extensionGetter;
    private SitemapSettingsProvider settings;
    private SitemapSnapshotBuilder builder;
    private SitemapGeneratorOptions options;

    @BeforeEach
    void setUp() throws MalformedURLException {
        extensionGetter = mock(ExtensionGetter.class);
        settings = mock(SitemapSettingsProvider.class);
        when(settings.getQuerySuffixes()).thenReturn(Mono.just(List.of()));
        builder = new SitemapSnapshotBuilder(extensionGetter, settings);
        options = SitemapGeneratorOptions.builder()
                .siteUrl(new URL("https://halo.run"))
                .build();
    }

    @Test
    void addsQueryVariantsBeforeFragmentsWithoutRepeatingParametersOrUrls() throws IOException {
        when(settings.getQuerySuffixes()).thenReturn(Mono.just(List.of("?lang=en")));
        when(extensionGetter.getEnabledExtensions(SitemapSource.class))
                .thenReturn(Flux.just(pagedSource(
                        "posts",
                        List.of(
                                new SitemapEntry("/a"),
                                new SitemapEntry("/a?lang=en"),
                                new SitemapEntry("/b?page=1#intro"),
                                new SitemapEntry("/c?lang=fr")))));

        var result = builder.build(options, directory).block();

        assertEquals(5, result.urlCount());
        var xml = Files.readString(directory.resolve("posts-1.xml"));
        assertTrue(xml.contains("<loc>https://halo.run/a</loc>"));
        assertTrue(xml.contains("<loc>https://halo.run/a?lang=en</loc>"));
        assertTrue(xml.contains("<loc>https://halo.run/b?page=1&amp;lang=en#intro</loc>"));
    }

    @Test
    void buildsIndexAndChildPagesFromSources() throws IOException {
        var postModified = Instant.parse("2024-05-06T07:17:15Z");
        var momentModified = Instant.parse("2024-05-07T08:00:00Z");
        when(extensionGetter.getEnabledExtensions(SitemapSource.class))
                .thenReturn(Flux.just(
                        pagedSource(
                                "posts",
                                List.of(
                                        new SitemapEntry("/posts/a?x=1&y=2", postModified),
                                        new SitemapEntry("/posts/b"),
                                        new SitemapEntry("/shared"),
                                        new SitemapEntry("/shared"))),
                        pagedSource(
                                "moments",
                                List.of(
                                        new SitemapEntry("/moments/1", momentModified),
                                        new SitemapEntry("/shared", momentModified))),
                        failingSource("broken"),
                        pagedSource("invalid_name", List.of(new SitemapEntry("/ignored")))));

        var result = builder.build(options, directory).block();

        assertFalse(result.isEmpty());
        assertEquals(List.of("moments-1.xml", "posts-1.xml"), result.pageFiles());
        assertEquals(4, result.urlCount());

        var indexXml = Files.readString(directory.resolve("sitemap.xml"));
        assertTrue(indexXml.contains("<loc>https://halo.run/sitemaps/moments-1.xml</loc>"));
        assertTrue(indexXml.contains("<loc>https://halo.run/sitemaps/posts-1.xml</loc>"));
        assertFalse(indexXml.contains("broken"));
        assertFalse(indexXml.contains("invalid_name"));

        var postsXml = Files.readString(directory.resolve("posts-1.xml"));
        assertTrue(postsXml.contains("<loc>https://halo.run/posts/a?x=1&amp;y=2</loc>"));
        assertTrue(postsXml.contains("<loc>https://halo.run/posts/b</loc>"));
        assertFalse(postsXml.contains("<loc>https://halo.run/shared</loc>"));
        assertTrue(postsXml.contains(W3cDatetimeFormat.format(postModified)));

        var momentsXml = Files.readString(directory.resolve("moments-1.xml"));
        assertTrue(momentsXml.contains("<loc>https://halo.run/moments/1</loc>"));
        assertEquals(1, countOccurrences(momentsXml, "<loc>https://halo.run/shared</loc>"));
        assertFalse(Files.exists(directory.resolve("broken-1.xml")));
        assertFalse(Files.exists(directory.resolve("invalid_name-1.xml")));
    }

    @Test
    void paginatesSourceUntilHasNextIsFalse() throws IOException {
        var entries = new ArrayList<SitemapEntry>();
        for (int i = 0; i < 2_500; i++) {
            entries.add(new SitemapEntry("/p/" + i));
        }
        var requestedPages = new ArrayList<Integer>();
        when(extensionGetter.getEnabledExtensions(SitemapSource.class))
                .thenReturn(Flux.just(pagedSource("bulk", entries, requestedPages)));

        var result = builder.build(options, directory).block();

        assertEquals(List.of(1, 2, 3), requestedPages);
        assertEquals(List.of("bulk-1.xml"), result.pageFiles());
        assertEquals(2_500, result.urlCount());
        var pageXml = Files.readString(directory.resolve("bulk-1.xml"));
        assertEquals(2_500, countOccurrences(pageXml, "<url>"));
    }

    @Test
    void handlesManySourcePagesWithoutStackOverflow() {
        var totalPages = 5_000;
        when(extensionGetter.getEnabledExtensions(SitemapSource.class)).thenReturn(Flux.just(new SitemapSource() {
            @Override
            public String name() {
                return "many";
            }

            @Override
            public Mono<SitemapPage> list(int page, int size) {
                return Mono.just(new SitemapPage(List.of(new SitemapEntry("/many/" + page)), page < totalPages));
            }
        }));

        var result = builder.build(options, directory).block();

        assertEquals(totalPages, result.urlCount());
        assertEquals(List.of("many-1.xml"), result.pageFiles());
    }

    @Test
    void splitsSourceAcrossPagesAtUrlLimit() throws IOException {
        var entries = new ArrayList<SitemapEntry>();
        for (int i = 0; i < SitemapSnapshotBuilder.MAX_URLS_PER_SITEMAP + 1; i++) {
            entries.add(new SitemapEntry("/p/" + i));
        }
        when(extensionGetter.getEnabledExtensions(SitemapSource.class))
                .thenReturn(Flux.just(pagedSource("bulk", entries)));

        var result = builder.build(options, directory).block();

        assertEquals(List.of("bulk-1.xml", "bulk-2.xml"), result.pageFiles());
        assertEquals(SitemapSnapshotBuilder.MAX_URLS_PER_SITEMAP + 1, result.urlCount());

        var firstPage = Files.readString(directory.resolve("bulk-1.xml"));
        var secondPage = Files.readString(directory.resolve("bulk-2.xml"));
        assertTrue(firstPage.contains("<loc>https://halo.run/p/0</loc>"));
        assertTrue(firstPage.contains("<loc>https://halo.run/p/49999</loc>"));
        assertFalse(firstPage.contains("<loc>https://halo.run/p/50000</loc>"));
        assertTrue(secondPage.contains("<loc>https://halo.run/p/50000</loc>"));

        var indexXml = Files.readString(directory.resolve("sitemap.xml"));
        assertTrue(indexXml.contains("<loc>https://halo.run/sitemaps/bulk-1.xml</loc>"));
        assertTrue(indexXml.contains("<loc>https://halo.run/sitemaps/bulk-2.xml</loc>"));
    }

    @Test
    void returnsEmptySnapshotWhenNoEntries() {
        when(extensionGetter.getEnabledExtensions(SitemapSource.class)).thenReturn(Flux.empty());

        var result = builder.build(options, directory).block();

        assertTrue(result.isEmpty());
        assertEquals(0, result.urlCount());
        assertFalse(Files.exists(directory.resolve("sitemap.xml")));
    }

    @Test
    void failsBuildWhenAllSourcesFailAndCleansPartialPages() {
        when(extensionGetter.getEnabledExtensions(SitemapSource.class))
                .thenReturn(Flux.just(failingSource("broken"), new SitemapSource() {
                    @Override
                    public String name() {
                        return "flaky";
                    }

                    @Override
                    public Mono<SitemapPage> list(int page, int size) {
                        if (page == 1) {
                            return Mono.just(new SitemapPage(List.of(new SitemapEntry("/flaky/1")), true));
                        }
                        return Mono.error(new IllegalStateException("boom"));
                    }
                }));

        StepVerifier.create(builder.build(options, directory))
                .verifyErrorMatches(error -> error instanceof IllegalStateException
                        && "All 2 sitemap source(s) failed".equals(error.getMessage()));

        assertFalse(Files.exists(directory.resolve("sitemap.xml")));
        assertFalse(Files.exists(directory.resolve("flaky-1.xml")));
    }

    @Test
    void allowsEmptySnapshotWhenOneSourceSucceedsWithoutEntries() {
        when(extensionGetter.getEnabledExtensions(SitemapSource.class))
                .thenReturn(Flux.just(failingSource("broken"), pagedSource("healthy", List.of())));

        var result = builder.build(options, directory).block();

        assertNotNull(result);
        assertTrue(result.isEmpty());
        assertEquals(0, result.urlCount());
    }

    @Test
    void skipsSourceWhoseNameThrows() {
        when(extensionGetter.getEnabledExtensions(SitemapSource.class))
                .thenReturn(Flux.just(
                        new SitemapSource() {
                            @Override
                            public String name() {
                                throw new IllegalStateException("bad name");
                            }

                            @Override
                            public Mono<SitemapPage> list(int page, int size) {
                                return Mono.just(new SitemapPage(List.of(new SitemapEntry("/ignored")), false));
                            }
                        },
                        pagedSource("healthy", List.of(new SitemapEntry("/healthy")))));

        var result = builder.build(options, directory).block();

        assertNotNull(result);
        assertEquals(List.of("healthy-1.xml"), result.pageFiles());
        assertEquals(1, result.urlCount());
    }

    @Test
    void keepsFirstSourceWhenNamesConflict() throws IOException {
        when(extensionGetter.getEnabledExtensions(SitemapSource.class))
                .thenReturn(Flux.just(
                        pagedSource("posts", List.of(new SitemapEntry("/first"))),
                        pagedSource("posts", List.of(new SitemapEntry("/second")))));

        var result = builder.build(options, directory).block();

        assertEquals(List.of("posts-1.xml"), result.pageFiles());
        var postsXml = Files.readString(directory.resolve("posts-1.xml"));
        assertTrue(postsXml.contains("<loc>https://halo.run/first</loc>"));
        assertFalse(postsXml.contains("/second"));
    }

    @Test
    void skipsSourceWhenLaterPageFailsAndDeletesPartialPages() throws IOException {
        when(extensionGetter.getEnabledExtensions(SitemapSource.class))
                .thenReturn(Flux.just(
                        new SitemapSource() {
                            @Override
                            public String name() {
                                return "flaky";
                            }

                            @Override
                            public Mono<SitemapPage> list(int page, int size) {
                                if (page == 1) {
                                    return Mono.just(new SitemapPage(
                                            List.of(new SitemapEntry("/flaky/1"), new SitemapEntry("/flaky/2")), true));
                                }
                                return Mono.error(new IllegalStateException("boom"));
                            }
                        },
                        pagedSource("healthy", List.of(new SitemapEntry("/healthy")))));

        var result = builder.build(options, directory).block();

        assertEquals(List.of("healthy-1.xml"), result.pageFiles());
        assertEquals(1, result.urlCount());
        assertFalse(Files.exists(directory.resolve("flaky-1.xml")));
        var healthyXml = Files.readString(directory.resolve("healthy-1.xml"));
        assertTrue(healthyXml.contains("<loc>https://halo.run/healthy</loc>"));
    }

    @Test
    void continuesAfterEmptyIntermediatePage() throws IOException {
        when(extensionGetter.getEnabledExtensions(SitemapSource.class)).thenReturn(Flux.just(new SitemapSource() {
            @Override
            public String name() {
                return "empty-page";
            }

            @Override
            public Mono<SitemapPage> list(int page, int size) {
                if (page == 1) {
                    return Mono.just(new SitemapPage(List.of(new SitemapEntry("/first")), true));
                }
                if (page == 2) {
                    return Mono.just(new SitemapPage(List.of(), true));
                }
                return Mono.just(new SitemapPage(List.of(new SitemapEntry("/third")), false));
            }
        }));

        var result = builder.build(options, directory).block();

        assertEquals(List.of("empty-page-1.xml"), result.pageFiles());
        assertEquals(2, result.urlCount());
        var pageXml = Files.readString(directory.resolve("empty-page-1.xml"));
        assertTrue(pageXml.contains("<loc>https://halo.run/first</loc>"));
        assertTrue(pageXml.contains("<loc>https://halo.run/third</loc>"));
    }

    @Test
    void stopsAfterConsecutivePagesWithoutNewUrls() {
        var calls = new AtomicInteger();
        when(extensionGetter.getEnabledExtensions(SitemapSource.class)).thenReturn(Flux.just(new SitemapSource() {
            @Override
            public String name() {
                return "duplicate";
            }

            @Override
            public Mono<SitemapPage> list(int page, int size) {
                calls.incrementAndGet();
                return Mono.just(new SitemapPage(List.of(new SitemapEntry("/same")), true));
            }
        }));

        var result = builder.build(options, directory).block();

        assertEquals(1, result.urlCount());
        assertEquals(1 + SitemapSnapshotBuilder.MAX_CONSECUTIVE_EMPTY_PAGES, calls.get());
    }

    @Test
    void skipsTimedOutSourceAndKeepsOthers() {
        when(extensionGetter.getEnabledExtensions(SitemapSource.class))
                .thenReturn(Flux.just(
                        new SitemapSource() {
                            @Override
                            public String name() {
                                return "stuck";
                            }

                            @Override
                            public Mono<SitemapPage> list(int page, int size) {
                                return Mono.never();
                            }
                        },
                        pagedSource("healthy", List.of(new SitemapEntry("/healthy")))));

        StepVerifier.withVirtualTime(() -> builder.build(options, directory))
                .thenAwait(Duration.ofSeconds(11))
                .assertNext(result -> {
                    assertEquals(List.of("healthy-1.xml"), result.pageFiles());
                    assertFalse(Files.exists(directory.resolve("stuck-1.xml")));
                })
                .verifyComplete();
    }

    private static SitemapSource pagedSource(String name, List<SitemapEntry> entries) {
        return pagedSource(name, entries, new ArrayList<>());
    }

    private static SitemapSource pagedSource(String name, List<SitemapEntry> entries, List<Integer> requestedPages) {
        return new SitemapSource() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public Mono<SitemapPage> list(int page, int size) {
                requestedPages.add(page);
                int from = Math.min((page - 1) * size, entries.size());
                int to = Math.min(from + size, entries.size());
                return Mono.just(new SitemapPage(entries.subList(from, to), to < entries.size()));
            }
        };
    }

    private static SitemapSource failingSource(String name) {
        return new SitemapSource() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public Mono<SitemapPage> list(int page, int size) {
                return Mono.error(new IllegalStateException("boom"));
            }
        };
    }

    private static int countOccurrences(String content, String token) {
        var count = 0;
        var index = 0;
        while ((index = content.indexOf(token, index)) >= 0) {
            count++;
            index += token.length();
        }
        return count;
    }
}
