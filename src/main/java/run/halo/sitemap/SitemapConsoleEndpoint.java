package run.halo.sitemap;

import static org.springdoc.core.fn.builders.apiresponse.Builder.responseBuilder;
import static org.springdoc.core.fn.builders.parameter.Builder.parameterBuilder;
import static org.springframework.http.MediaType.APPLICATION_JSON;

import io.swagger.v3.oas.annotations.enums.ParameterIn;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springdoc.webflux.core.fn.SpringdocRouteBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;
import run.halo.app.infra.ExternalUrlSupplier;

@Component
@RequiredArgsConstructor
public class SitemapConsoleEndpoint implements CustomEndpoint {

    private final ExternalUrlSupplier externalUrlSupplier;
    private final SitemapConsoleService consoleService;

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        final var tag = "SitemapConsoleV1alpha1";
        return SpringdocRouteBuilder.route()
                .GET(
                        "/status",
                        this::getStatus,
                        builder -> builder.operationId("GetSitemapStatus")
                                .description("Get current sitemap snapshot status and generated files")
                                .tag(tag)
                                .response(responseBuilder().implementation(SitemapStatus.class)))
                .POST(
                        "/refresh",
                        this::refresh,
                        builder -> builder.operationId("RefreshSitemap")
                                .description("Trigger a manual sitemap snapshot rebuild")
                                .tag(tag)
                                .response(responseBuilder().implementation(SitemapStatus.class)))
                .GET(
                        "/files/{filename}",
                        this::getFile,
                        builder -> builder.operationId("GetSitemapFile")
                                .description("Read entries of a generated sitemap file")
                                .tag(tag)
                                .parameter(parameterBuilder()
                                        .name("filename")
                                        .in(ParameterIn.PATH)
                                        .required(true)
                                        .implementation(String.class)
                                        .description("Sitemap file name, such as sitemap.xml or posts-1.xml"))
                                .parameter(parameterBuilder()
                                        .name("offset")
                                        .in(ParameterIn.QUERY)
                                        .description("Zero-based entry offset")
                                        .implementation(Integer.class))
                                .parameter(parameterBuilder()
                                        .name("limit")
                                        .in(ParameterIn.QUERY)
                                        .description("Maximum entries to return, between 1 and 1000")
                                        .implementation(Integer.class))
                                .response(responseBuilder().implementation(SitemapFileContent.class)))
                .DELETE(
                        "/cache",
                        this::clearCache,
                        builder -> builder.operationId("ClearSitemapCache")
                                .description("Delete cached sitemap snapshots for the current site")
                                .tag(tag)
                                .response(responseBuilder().implementation(SitemapStatus.class)))
                .build();
    }

    private Mono<ServerResponse> getStatus(ServerRequest request) {
        var options = buildOptions(request);
        return consoleService
                .getStatus(options)
                .flatMap(status ->
                        ServerResponse.ok().contentType(APPLICATION_JSON).bodyValue(status));
    }

    private Mono<ServerResponse> refresh(ServerRequest request) {
        var options = buildOptions(request);
        return consoleService
                .refresh(options)
                .flatMap(status ->
                        ServerResponse.ok().contentType(APPLICATION_JSON).bodyValue(status));
    }

    private Mono<ServerResponse> getFile(ServerRequest request) {
        var options = buildOptions(request);
        var offset = intParam(request, "offset", 0, 0, Integer.MAX_VALUE);
        var limit = intParam(
                request, "limit", SitemapConsoleService.DEFAULT_FILE_LIMIT, 1, SitemapConsoleService.MAX_FILE_LIMIT);
        var filename = request.pathVariable("filename");
        return consoleService
                .getFile(options, filename, offset, limit)
                .flatMap(content -> content.map(value -> ServerResponse.ok()
                                .contentType(APPLICATION_JSON)
                                .bodyValue(value))
                        .orElseGet(() -> ServerResponse.notFound().build()));
    }

    private Mono<ServerResponse> clearCache(ServerRequest request) {
        var options = buildOptions(request);
        return consoleService
                .clearCache(options)
                .flatMap(status ->
                        ServerResponse.ok().contentType(APPLICATION_JSON).bodyValue(status))
                .onErrorResume(
                        IllegalStateException.class,
                        error -> ServerResponse.status(HttpStatus.CONFLICT)
                                .contentType(APPLICATION_JSON)
                                .bodyValue(Map.of("message", error.getMessage())));
    }

    private SitemapGeneratorOptions buildOptions(ServerRequest request) {
        var siteUrl = externalUrlSupplier.getURL(request.exchange().getRequest());
        return SitemapGeneratorOptions.builder().siteUrl(siteUrl).build();
    }

    private static int intParam(ServerRequest request, String name, int defaultValue, int min, int max) {
        var raw = request.queryParam(name).orElse(null);
        if (!StringUtils.hasText(raw)) {
            return defaultValue;
        }
        try {
            var value = Integer.parseInt(raw.trim());
            if (value < min || value > max) {
                throw new ServerWebInputException(
                        "Query parameter " + name + " must be between " + min + " and " + max);
            }
            return value;
        } catch (NumberFormatException e) {
            throw new ServerWebInputException("Query parameter " + name + " must be an integer");
        }
    }

    @Override
    public GroupVersion groupVersion() {
        return new GroupVersion("console.api.sitemap.halo.run", "v1alpha1");
    }
}
