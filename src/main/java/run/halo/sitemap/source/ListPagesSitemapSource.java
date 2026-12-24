package run.halo.sitemap.source;

import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import run.halo.app.extension.ConfigMap;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.infra.SystemSetting;
import run.halo.app.infra.SystemSetting.ThemeRouteRules;
import run.halo.app.infra.utils.JsonUtils;
import run.halo.sitemap.SitemapEntry;
import run.halo.sitemap.SitemapSource;

@Component
@RequiredArgsConstructor
public class ListPagesSitemapSource implements SitemapSource {

    private final ReactiveExtensionClient client;

    @Override
    public String name() {
        return "list-pages";
    }

    @Override
    public Flux<SitemapEntry> list() {
        return client.fetch(ConfigMap.class, SystemSetting.SYSTEM_CONFIG)
                .mapNotNull(ConfigMap::getData)
                .map(data -> {
                    var themeRouteRules = Optional.ofNullable(data.get(ThemeRouteRules.GROUP))
                            .filter(StringUtils::isNotBlank)
                            .map(json -> JsonUtils.jsonToObject(json, ThemeRouteRules.class))
                            .orElseGet(ThemeRouteRules::empty);
                    return List.of(
                            "/",
                            pathOrDefault(themeRouteRules.getTags(), "/tags"),
                            pathOrDefault(themeRouteRules.getCategories(), "/categories"),
                            pathOrDefault(themeRouteRules.getArchives(), "/archives"));
                })
                .flatMapMany(Flux::fromIterable)
                .map(SitemapEntry::new);
    }

    private String pathOrDefault(String path, String defaultPath) {
        return StringUtils.prependIfMissing(StringUtils.defaultIfBlank(path, defaultPath), "/");
    }
}
