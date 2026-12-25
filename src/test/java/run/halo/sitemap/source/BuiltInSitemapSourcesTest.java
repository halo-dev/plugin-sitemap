package run.halo.sitemap.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.content.Category;
import run.halo.app.core.extension.content.Post;
import run.halo.app.core.extension.content.SinglePage;
import run.halo.app.core.extension.content.Tag;
import run.halo.app.extension.ConfigMap;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.ListResult;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.PageRequest;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.sitemap.SitemapEntry;

class BuiltInSitemapSourcesTest {

    private ReactiveExtensionClient client;

    @BeforeEach
    void setUp() {
        client = mock(ReactiveExtensionClient.class);
    }

    @Test
    void postSourceUsesPaginatedQueryAndMapsEntries() {
        var lastModified = Instant.parse("2026-12-24T01:00:00Z");
        var post = new Post();
        post.setMetadata(metadata("post-1"));
        var status = new Post.PostStatus();
        status.setPermalink("/posts/post-1");
        status.setLastModifyTime(lastModified);
        post.setStatus(status);
        when(client.listBy(eq(Post.class), any(ListOptions.class), any(PageRequest.class)))
                .thenReturn(Mono.just(new ListResult<>(2, 100, 250, List.of(post))));

        var source = new PostSitemapSource(client);
        var page = source.list(2, 100).block();

        assertNotNull(page);
        assertTrue(page.hasNext());
        assertEquals(List.of(new SitemapEntry("/posts/post-1", lastModified)), page.entries());

        var optionsCaptor = ArgumentCaptor.forClass(ListOptions.class);
        var pageCaptor = ArgumentCaptor.forClass(PageRequest.class);
        verify(client).listBy(eq(Post.class), optionsCaptor.capture(), pageCaptor.capture());
        assertPaginatedRequest(pageCaptor.getValue(), 2, 100);
        var options = optionsCaptor.getValue();
        assertNotNull(options.getFieldSelector());
        assertEquals(1, options.getLabelSelector().getConditions().size());
    }

    @Test
    void singlePageSourceUsesPaginatedQueryAndMapsEntries() {
        var lastModified = Instant.parse("2026-12-24T02:00:00Z");
        var singlePage = new SinglePage();
        singlePage.setMetadata(metadata("page-1"));
        var status = new SinglePage.SinglePageStatus();
        status.setPermalink("/page-1");
        status.setLastModifyTime(lastModified);
        singlePage.setStatus(status);
        when(client.listBy(eq(SinglePage.class), any(ListOptions.class), any(PageRequest.class)))
                .thenReturn(Mono.just(new ListResult<>(1, 100, 1, List.of(singlePage))));

        var source = new SinglePageSitemapSource(client);
        var page = source.list(1, 100).block();

        assertNotNull(page);
        assertFalse(page.hasNext());
        assertEquals(List.of(new SitemapEntry("/page-1", lastModified)), page.entries());

        var pageCaptor = ArgumentCaptor.forClass(PageRequest.class);
        verify(client).listBy(eq(SinglePage.class), any(ListOptions.class), pageCaptor.capture());
        assertPaginatedRequest(pageCaptor.getValue(), 1, 100);
    }

    @Test
    void categoryAndTagSourcesUsePaginatedQueries() {
        var category = new Category();
        category.setMetadata(metadata("category-1"));
        var categoryStatus = new Category.CategoryStatus();
        categoryStatus.setPermalink("/categories/category-1");
        category.setStatus(categoryStatus);
        when(client.listBy(eq(Category.class), any(ListOptions.class), any(PageRequest.class)))
                .thenReturn(Mono.just(new ListResult<>(1, 100, 1, List.of(category))));

        var tag = new Tag();
        tag.setMetadata(metadata("tag-1"));
        var tagStatus = new Tag.TagStatus();
        tagStatus.setPermalink("/tags/tag-1");
        tag.setStatus(tagStatus);
        when(client.listBy(eq(Tag.class), any(ListOptions.class), any(PageRequest.class)))
                .thenReturn(Mono.just(new ListResult<>(1, 100, 1, List.of(tag))));

        var categoryPage = new CategorySitemapSource(client).list(1, 100).block();
        var tagPage = new TagSitemapSource(client).list(1, 100).block();

        assertNotNull(categoryPage);
        assertEquals(List.of(new SitemapEntry("/categories/category-1")), categoryPage.entries());
        assertNotNull(tagPage);
        assertEquals(List.of(new SitemapEntry("/tags/tag-1")), tagPage.entries());
        verify(client).listBy(eq(Category.class), any(ListOptions.class), any(PageRequest.class));
        verify(client).listBy(eq(Tag.class), any(ListOptions.class), any(PageRequest.class));
    }

    @Test
    void listPagesSourceReturnsSinglePage() {
        var configMap = new ConfigMap();
        configMap.setData(Map.of());
        when(client.fetch(ConfigMap.class, run.halo.app.infra.SystemSetting.SYSTEM_CONFIG))
                .thenReturn(Mono.just(configMap));

        var source = new ListPagesSitemapSource(client);
        var page = source.list(1, 100).block();

        assertNotNull(page);
        assertFalse(page.hasNext());
        assertEquals(
                List.of(
                        new SitemapEntry("/"),
                        new SitemapEntry("/tags"),
                        new SitemapEntry("/categories"),
                        new SitemapEntry("/archives")),
                page.entries());

        var secondPage = source.list(2, 100).block();
        assertNotNull(secondPage);
        assertTrue(secondPage.entries().isEmpty());
        assertFalse(secondPage.hasNext());
    }

    private static Metadata metadata(String name) {
        var metadata = new Metadata();
        metadata.setName(name);
        metadata.setCreationTimestamp(Instant.parse("2026-12-24T00:00:00Z"));
        return metadata;
    }

    private static void assertPaginatedRequest(PageRequest pageRequest, int page, int size) {
        assertEquals(page, pageRequest.getPageNumber());
        assertEquals(size, pageRequest.getPageSize());
        assertNotNull(pageRequest.getSort().getOrderFor("metadata.creationTimestamp"));
        assertNotNull(pageRequest.getSort().getOrderFor("metadata.name"));
    }
}
