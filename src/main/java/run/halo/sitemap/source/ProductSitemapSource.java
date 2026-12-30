package run.halo.sitemap.source;

import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.GroupVersionKind;
import run.halo.app.extension.ListResult;
import run.halo.app.extension.PageRequestImpl;
import run.halo.app.localization.LocalizableDataSource;
import run.halo.app.plugin.extensionpoint.ExtensionGetter;
import run.halo.sitemap.SitemapEntry;
import run.halo.sitemap.SitemapPage;
import run.halo.sitemap.SitemapSource;

@Component
@RequiredArgsConstructor
public class ProductSitemapSource implements SitemapSource {

    static final GroupVersionKind PRODUCT_GVK = new GroupVersionKind("ecommerce.halo.run", "v1alpha1", "Product");

    private final ExtensionGetter extensionGetter;

    @Override
    public String name() {
        return "products";
    }

    @Override
    public Mono<SitemapPage> list(int page, int size) {
        return localizableDataSources()
                .filter(source -> PRODUCT_GVK.equals(source.resourceKind()))
                .next()
                .flatMap(source -> listPage(source, page, size))
                .defaultIfEmpty(SitemapPage.empty());
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private Flux<LocalizableDataSource<?>> localizableDataSources() {
        return (Flux) extensionGetter.getEnabledExtensions(LocalizableDataSource.class);
    }

    private static <T> Mono<SitemapPage> listPage(LocalizableDataSource<T> source, int page, int size) {
        return source.list(PageRequestImpl.of(page, size))
                .map(result -> new SitemapPage(toEntries(source, result), result.hasNext()));
    }

    private static <T> List<SitemapEntry> toEntries(LocalizableDataSource<T> source, ListResult<T> result) {
        var entries = new ArrayList<SitemapEntry>();
        for (T item : result.getItems()) {
            if (!source.indexable(item)) {
                continue;
            }
            var permalink = source.permalink(item);
            if (StringUtils.isNotBlank(permalink)) {
                entries.add(new SitemapEntry(permalink, source.updatedAt(item)));
            }
        }
        return entries;
    }
}
