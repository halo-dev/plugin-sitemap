package run.halo.sitemap;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.MalformedURLException;
import java.net.URL;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import run.halo.app.infra.ExternalUrlSupplier;

class SitemapConsoleEndpointTest {

    private SitemapConsoleService consoleService;
    private WebTestClient client;
    private URL siteUrl;
    private SitemapGeneratorOptions options;

    @BeforeEach
    void setUp() throws MalformedURLException {
        consoleService = mock(SitemapConsoleService.class);
        var externalUrlSupplier = mock(ExternalUrlSupplier.class);
        siteUrl = new URL("https://halo.run");
        options = SitemapGeneratorOptions.builder().siteUrl(siteUrl).build();
        when(externalUrlSupplier.getURL(any())).thenReturn(siteUrl);
        var endpoint = new SitemapConsoleEndpoint(externalUrlSupplier, consoleService);
        client = WebTestClient.bindToRouterFunction(endpoint.endpoint()).build();
    }

    @Test
    void returnsSitemapStatus() {
        when(consoleService.getStatus(any())).thenReturn(Mono.just(emptyStatus(false)));

        client.get()
                .uri("/status")
                .exchange()
                .expectStatus()
                .isOk()
                .expectHeader()
                .contentType("application/json")
                .expectBody()
                .jsonPath("$.cached")
                .isEqualTo(false)
                .jsonPath("$.refreshIntervalHours")
                .isEqualTo(6);

        verify(consoleService).getStatus(any());
    }

    @Test
    void refreshesSitemapSnapshot() {
        when(consoleService.refresh(any())).thenReturn(Mono.just(cachedStatus(true)));

        client.post()
                .uri("/refresh")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.refreshing")
                .isEqualTo(true);

        verify(consoleService).refresh(any());
    }

    @Test
    void returnsSitemapFileContent() {
        var content = new SitemapFileContent(
                file(), 2, 1, 1, true, List.of(new SitemapUrlEntry("https://halo.run/two", "2026-12-24")));
        when(consoleService.getFile(any(), eq("posts-1.xml"), eq(1), eq(1)))
                .thenReturn(Mono.just(Optional.of(content)));

        client.get()
                .uri("/files/posts-1.xml?offset=1&limit=1")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.totalEntries")
                .isEqualTo(2)
                .jsonPath("$.entries[0].loc")
                .isEqualTo("https://halo.run/two");

        verify(consoleService).getFile(any(), eq("posts-1.xml"), eq(1), eq(1));
    }

    @Test
    void returnsNotFoundForUnknownSitemapFile() {
        when(consoleService.getFile(any(), eq("missing-1.xml"), eq(0), eq(200)))
                .thenReturn(Mono.just(Optional.empty()));

        client.get().uri("/files/missing-1.xml").exchange().expectStatus().isNotFound();
    }

    @Test
    void rejectsInvalidPaginationParameters() {
        client.get()
                .uri("/files/posts-1.xml?offset=-1")
                .exchange()
                .expectStatus()
                .isBadRequest();
        client.get().uri("/files/posts-1.xml?limit=0").exchange().expectStatus().isBadRequest();
        client.get()
                .uri("/files/posts-1.xml?limit=1001")
                .exchange()
                .expectStatus()
                .isBadRequest();
        client.get()
                .uri("/files/posts-1.xml?offset=abc")
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void clearsCache() {
        when(consoleService.clearCache(any())).thenReturn(Mono.just(emptyStatus(false)));

        client.delete()
                .uri("/cache")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.cached")
                .isEqualTo(false);
    }

    @Test
    void returnsConflictWhenCacheCannotBeClearedDuringRefresh() {
        when(consoleService.clearCache(any())).thenReturn(Mono.error(new IllegalStateException("正在重建站点地图，请稍后再清理缓存")));

        client.delete()
                .uri("/cache")
                .exchange()
                .expectStatus()
                .isEqualTo(409)
                .expectBody()
                .jsonPath("$.message")
                .isEqualTo("正在重建站点地图，请稍后再清理缓存");
    }

    private static SitemapStatus emptyStatus(boolean refreshing) {
        return new SitemapStatus(
                false,
                refreshing,
                "https://halo.run",
                "https://halo.run/sitemap.xml",
                null,
                null,
                false,
                6,
                0,
                0,
                0,
                List.of(),
                null);
    }

    private static SitemapStatus cachedStatus(boolean refreshing) {
        return new SitemapStatus(
                true,
                refreshing,
                "https://halo.run",
                "https://halo.run/sitemap.xml",
                "2026-12-24T01:00:00Z",
                "2026-12-24T07:00:00Z",
                false,
                6,
                2,
                1,
                128,
                List.of(file()),
                null);
    }

    private static SitemapFileInfo file() {
        return new SitemapFileInfo(
                "posts-1.xml", "/sitemaps/posts-1.xml", "https://halo.run/sitemaps/posts-1.xml", "posts", false, 128);
    }
}
