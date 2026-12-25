package run.halo.sitemap.source;

import static org.springframework.data.domain.Sort.Order.asc;
import static run.halo.app.extension.ExtensionUtil.notDeleting;
import static run.halo.app.extension.index.query.Queries.equal;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.content.Post;
import run.halo.app.core.extension.content.SinglePage;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.PageRequestImpl;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.sitemap.SitemapEntry;
import run.halo.sitemap.SitemapPage;
import run.halo.sitemap.SitemapSource;

@Component
@RequiredArgsConstructor
public class SinglePageSitemapSource implements SitemapSource {

    private static final Sort DEFAULT_SORT = Sort.by(asc("metadata.creationTimestamp"), asc("metadata.name"));

    private final ReactiveExtensionClient client;

    @Override
    public String name() {
        return "pages";
    }

    @Override
    public Mono<SitemapPage> list(int page, int size) {
        var options = ListOptions.builder()
                .andQuery(notDeleting())
                .andQuery(equal("spec.deleted", Boolean.FALSE.toString()))
                .andQuery(equal("spec.visible", Post.VisibleEnum.PUBLIC.name()))
                .labelSelector()
                .eq(SinglePage.PUBLISHED_LABEL, Boolean.TRUE.toString())
                .end()
                .build();
        return client.listBy(SinglePage.class, options, PageRequestImpl.of(page, size, DEFAULT_SORT))
                .map(result -> new SitemapPage(
                        result.getItems().stream()
                                .map(SinglePage::getStatusOrDefault)
                                .filter(status -> StringUtils.isNotBlank(status.getPermalink()))
                                .map(status -> new SitemapEntry(status.getPermalink(), status.getLastModifyTime()))
                                .toList(),
                        result.hasNext()));
    }
}
