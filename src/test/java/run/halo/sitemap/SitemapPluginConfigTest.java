package run.halo.sitemap;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import run.halo.app.infra.ExternalUrlSupplier;
import run.halo.app.plugin.ReactiveSettingFetcher;

class SitemapPluginConfigTest {

    @TempDir
    private Path directory;

    private SitemapSnapshotService snapshotService;
    private WebTestClient client;

    @BeforeEach
    void setUp() throws IOException {
        var externalUrlSupplier = mock(ExternalUrlSupplier.class);
        when(externalUrlSupplier.getURL(any(HttpRequest.class))).thenReturn(new URL("https://halo.run"));
        snapshotService = mock(SitemapSnapshotService.class);
        var config = new SitemapPluginConfig(externalUrlSupplier, mock(ReactiveSettingFetcher.class));
        client = WebTestClient.bindToRouterFunction(config.sitemapRouterFunction(snapshotService))
                .build();
    }

    @Test
    void servesIndexAndChildSitemapFromDisk() throws IOException {
        var indexFile = Files.writeString(directory.resolve("sitemap.xml"), "<sitemapindex/>");
        var pageFile = Files.writeString(directory.resolve("posts-1.xml"), "<urlset/>");
        var snapshot = new SitemapSnapshot(
                "generation-1",
                directory,
                Instant.parse("2026-12-24T01:00:00Z"),
                indexFile,
                Map.of("posts-1.xml", pageFile),
                1);
        when(snapshotService.getIndex(any())).thenReturn(Mono.just(snapshot));
        when(snapshotService.getPage(any(), org.mockito.ArgumentMatchers.eq("posts-1.xml")))
                .thenReturn(Mono.just(Optional.of(pageFile)));
        when(snapshotService.getPage(any(), org.mockito.ArgumentMatchers.eq("missing.xml")))
                .thenReturn(Mono.just(Optional.empty()));

        client.get()
                .uri("/sitemap.xml")
                .accept(MediaType.TEXT_XML)
                .exchange()
                .expectStatus()
                .isOk()
                .expectHeader()
                .contentType(new MediaType(MediaType.TEXT_XML, java.nio.charset.StandardCharsets.UTF_8))
                .expectBody(String.class)
                .isEqualTo("<sitemapindex/>");

        client.get()
                .uri("/sitemaps/posts-1.xml")
                .accept(MediaType.TEXT_XML)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .isEqualTo("<urlset/>");

        client.get()
                .uri("/sitemaps/missing.xml")
                .accept(MediaType.TEXT_XML)
                .exchange()
                .expectStatus()
                .isNotFound();
    }

    @Test
    void returnsNoContentForEmptySnapshot() {
        when(snapshotService.getIndex(any()))
                .thenReturn(
                        Mono.just(new SitemapSnapshot("generation-1", directory, Instant.now(), null, Map.of(), 0)));

        client.get()
                .uri("/sitemap.xml")
                .accept(MediaType.TEXT_XML)
                .exchange()
                .expectStatus()
                .isNoContent();
    }

    @Test
    void returnsServiceUnavailableWhenSnapshotIsTemporarilyUnavailable() {
        when(snapshotService.getIndex(any())).thenReturn(Mono.error(new IllegalStateException("unavailable")));
        when(snapshotService.getPage(any(), org.mockito.ArgumentMatchers.eq("posts-1.xml")))
                .thenReturn(Mono.error(new IllegalStateException("unavailable")));

        client.get()
                .uri("/sitemap.xml")
                .accept(MediaType.TEXT_XML)
                .exchange()
                .expectStatus()
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                .expectHeader()
                .valueEquals(HttpHeaders.RETRY_AFTER, "60");

        client.get()
                .uri("/sitemaps/posts-1.xml")
                .accept(MediaType.TEXT_XML)
                .exchange()
                .expectStatus()
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                .expectHeader()
                .valueEquals(HttpHeaders.RETRY_AFTER, "60");
    }
}
