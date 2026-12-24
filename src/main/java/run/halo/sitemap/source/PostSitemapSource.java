package run.halo.sitemap.source;

import java.time.Instant;
import java.util.Comparator;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import run.halo.app.core.extension.content.Post;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.sitemap.SitemapEntry;
import run.halo.sitemap.SitemapSource;

@Component
@RequiredArgsConstructor
public class PostSitemapSource implements SitemapSource {

    private final ReactiveExtensionClient client;

    @Override
    public String name() {
        return "posts";
    }

    @Override
    public Flux<SitemapEntry> list() {
        return client.list(
                        Post.class,
                        post -> post.isPublished()
                                && !post.isDeleted()
                                && Post.VisibleEnum.PUBLIC.equals(post.getSpec().getVisible()),
                        defaultComparator())
                .map(Post::getStatusOrDefault)
                .filter(status -> StringUtils.isNotBlank(status.getPermalink()))
                .map(status -> new SitemapEntry(status.getPermalink(), status.getLastModifyTime()));
    }

    private Comparator<Post> defaultComparator() {
        Function<Post, Instant> createTime = post -> post.getMetadata().getCreationTimestamp();
        Function<Post, String> name = post -> post.getMetadata().getName();
        return Comparator.comparing(createTime).thenComparing(name);
    }
}
