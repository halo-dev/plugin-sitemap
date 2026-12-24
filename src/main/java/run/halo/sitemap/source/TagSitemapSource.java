package run.halo.sitemap.source;

import java.util.Comparator;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import run.halo.app.core.extension.content.Tag;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.sitemap.SitemapEntry;
import run.halo.sitemap.SitemapSource;

@Component
@RequiredArgsConstructor
public class TagSitemapSource implements SitemapSource {

    private final ReactiveExtensionClient client;

    @Override
    public String name() {
        return "tags";
    }

    @Override
    public Flux<SitemapEntry> list() {
        return client.list(
                        Tag.class,
                        tag -> tag.getMetadata().getDeletionTimestamp() == null,
                        Comparator.comparing(tag -> tag.getMetadata().getCreationTimestamp()))
                .map(Tag::getStatusOrDefault)
                .filter(status -> StringUtils.isNotBlank(status.getPermalink()))
                .map(status -> new SitemapEntry(status.getPermalink()));
    }
}
