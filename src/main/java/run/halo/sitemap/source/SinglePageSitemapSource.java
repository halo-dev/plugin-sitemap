package run.halo.sitemap.source;

import java.time.Instant;
import java.util.Comparator;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import run.halo.app.core.extension.content.Post;
import run.halo.app.core.extension.content.SinglePage;
import run.halo.app.extension.ExtensionOperator;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.sitemap.SitemapEntry;
import run.halo.sitemap.SitemapSource;

@Component
@RequiredArgsConstructor
public class SinglePageSitemapSource implements SitemapSource {

    private final ReactiveExtensionClient client;

    @Override
    public String name() {
        return "pages";
    }

    @Override
    public Flux<SitemapEntry> list() {
        return client.list(
                        SinglePage.class,
                        singlePage -> singlePage.isPublished()
                                && ExtensionOperator.isNotDeleted().test(singlePage)
                                && Post.VisibleEnum.PUBLIC.equals(
                                        singlePage.getSpec().getVisible()),
                        defaultComparator())
                .map(SinglePage::getStatusOrDefault)
                .filter(status -> StringUtils.isNotBlank(status.getPermalink()))
                .map(status -> new SitemapEntry(status.getPermalink(), status.getLastModifyTime()));
    }

    private Comparator<SinglePage> defaultComparator() {
        Function<SinglePage, Instant> createTime = page -> page.getMetadata().getCreationTimestamp();
        Function<SinglePage, String> name = page -> page.getMetadata().getName();
        return Comparator.comparing(createTime).thenComparing(name);
    }
}
