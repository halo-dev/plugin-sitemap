package run.halo.sitemap;

import static org.springframework.web.reactive.function.server.RequestPredicates.GET;
import static org.springframework.web.reactive.function.server.RequestPredicates.accept;

import java.nio.charset.StandardCharsets;
import lombok.AllArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;
import run.halo.app.infra.ExternalUrlSupplier;
import run.halo.app.plugin.ReactiveSettingFetcher;

@Component
@AllArgsConstructor
public class SitemapPluginConfig {

    private final ExternalUrlSupplier externalUrlSupplier;

    private final ReactiveSettingFetcher reactiveSettingFetcher;

    private final String defaultRule = "User-agent: *\nDisallow: /console";

    @Bean
    RouterFunction<ServerResponse> sitemapRouterFunction(SitemapSnapshotService snapshotService) {
        var xmlMediaType = new MediaType(MediaType.TEXT_XML, StandardCharsets.UTF_8);
        return RouterFunctions.route()
                .GET(
                        "/sitemap.xml",
                        accept(MediaType.TEXT_XML),
                        request -> snapshotService
                                .getIndex(buildOptions(request))
                                .flatMap(snapshot -> {
                                    if (snapshot.isEmpty()) {
                                        return ServerResponse.noContent().build();
                                    }
                                    return ServerResponse.ok()
                                            .contentType(xmlMediaType)
                                            .body(BodyInserters.fromResource(
                                                    new FileSystemResource(snapshot.indexFile())));
                                })
                                .onErrorResume(error -> serviceUnavailable()))
                .GET("/sitemaps/{filename}", accept(MediaType.TEXT_XML), request -> {
                    var filename = request.pathVariable("filename");
                    return snapshotService
                            .getPage(buildOptions(request), filename)
                            .flatMap(page -> page.map(path -> ServerResponse.ok()
                                            .contentType(xmlMediaType)
                                            .body(BodyInserters.fromResource(new FileSystemResource(path))))
                                    .orElseGet(() -> ServerResponse.notFound().build()))
                            .onErrorResume(error -> serviceUnavailable());
                })
                .build();
    }

    private static Mono<ServerResponse> serviceUnavailable() {
        return ServerResponse.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(SitemapSnapshotService.REFRESH_RETRY_DELAY.toSeconds()))
                .build();
    }

    private SitemapGeneratorOptions buildOptions(ServerRequest request) {
        var url = externalUrlSupplier.getURL(request.exchange().getRequest());
        return SitemapGeneratorOptions.builder().siteUrl(url).build();
    }

    @Bean
    RouterFunction<ServerResponse> robotsTextFunction() {
        return RouterFunctions.route(
                GET("/robots.txt"),
                request -> reactiveSettingFetcher.get("robots").flatMap(setting -> {
                    if (!setting.get("enable").asText().equals("true")) {
                        return ServerResponse.ok()
                                .cacheControl(CacheControl.noCache())
                                .contentType(MediaType.TEXT_PLAIN)
                                .bodyValue(defaultRule);
                    }
                    var uri = externalUrlSupplier.getURL(request.exchange().getRequest());
                    var sitemapURL = "Sitemap: " + StringUtils.appendIfMissing(uri.toString(), "/") + "sitemap.xml";
                    return ServerResponse.ok()
                            .cacheControl(CacheControl.noCache())
                            .contentType(MediaType.TEXT_PLAIN)
                            .bodyValue(setting.get("rules").asText() + "\n" + sitemapURL);
                }));
    }
}
