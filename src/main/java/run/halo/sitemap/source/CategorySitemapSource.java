package run.halo.sitemap.source;

import java.util.Comparator;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import run.halo.app.core.extension.content.Category;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.sitemap.SitemapEntry;
import run.halo.sitemap.SitemapSource;

@Component
@RequiredArgsConstructor
public class CategorySitemapSource implements SitemapSource {

    private final ReactiveExtensionClient client;

    @Override
    public String name() {
        return "categories";
    }

    @Override
    public Flux<SitemapEntry> list() {
        return client.list(
                        Category.class,
                        category -> category.getMetadata().getDeletionTimestamp() == null,
                        Comparator.comparing(category -> category.getMetadata().getCreationTimestamp()))
                .map(Category::getStatusOrDefault)
                .filter(status -> StringUtils.isNotBlank(status.getPermalink()))
                .map(status -> new SitemapEntry(status.getPermalink()));
    }
}
