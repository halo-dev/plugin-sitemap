package run.halo.sitemap.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import run.halo.app.extension.GroupVersionKind;
import run.halo.app.extension.ListResult;
import run.halo.app.extension.PageRequest;
import run.halo.app.localization.LocalizableDataSource;
import run.halo.app.plugin.extensionpoint.ExtensionGetter;
import run.halo.sitemap.SitemapEntry;

class ProductSitemapSourceTest {

    private ExtensionGetter extensionGetter;

    @BeforeEach
    void setUp() {
        extensionGetter = mock(ExtensionGetter.class);
    }

    @Test
    void listsIndexableProductsWithPermalinkAndLastModified() {
        var updatedAt = Instant.parse("2026-12-20T08:00:00Z");
        var products = new TestDataSource(
                ProductSitemapSource.PRODUCT_GVK,
                List.of(
                        new TestProduct("1", "/shop/products/keyboard", updatedAt, true),
                        new TestProduct("2", "/shop/products/hidden", null, false),
                        new TestProduct("3", "  ", updatedAt, true),
                        new TestProduct("4", "/shop/products/mouse", null, true)),
                120);
        var unrelated = new TestDataSource(
                new GroupVersionKind("example.com", "v1alpha1", "Notice"),
                List.of(new TestProduct("notice-1", "/notices/1", null, true)),
                1);
        stubDataSources(products, unrelated);

        var page = new ProductSitemapSource(extensionGetter).list(2, 50).block();

        assertNotNull(page);
        assertEquals(
                List.of(
                        new SitemapEntry("/shop/products/keyboard", updatedAt),
                        new SitemapEntry("/shop/products/mouse")),
                page.entries());
        assertTrue(page.hasNext());
        assertEquals(1, products.requests.size());
        assertEquals(2, products.requests.get(0).getPageNumber());
        assertEquals(50, products.requests.get(0).getPageSize());
        assertTrue(unrelated.requests.isEmpty());
    }

    @Test
    void returnsEmptyPageWhenProductDataSourceIsAbsent() {
        var unrelated = new TestDataSource(
                new GroupVersionKind("example.com", "v1alpha1", "Notice"),
                List.of(new TestProduct("notice-1", "/notices/1", null, true)),
                1);
        stubDataSources(unrelated);

        var page = new ProductSitemapSource(extensionGetter).list(1, 100).block();

        assertNotNull(page);
        assertTrue(page.entries().isEmpty());
        assertFalse(page.hasNext());
    }

    @Test
    void propagatesDataSourceErrors() {
        var products = new TestDataSource(ProductSitemapSource.PRODUCT_GVK, List.of(), 0);
        products.error = new IllegalStateException("database unavailable");
        stubDataSources(products);

        StepVerifier.create(new ProductSitemapSource(extensionGetter).list(1, 100))
                .verifyErrorMatches(error ->
                        error instanceof IllegalStateException && "database unavailable".equals(error.getMessage()));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void stubDataSources(LocalizableDataSource<?>... dataSources) {
        when(extensionGetter.getEnabledExtensions(LocalizableDataSource.class))
                .thenReturn((Flux) Flux.fromArray(dataSources));
    }

    private record TestProduct(String id, String permalink, Instant updatedAt, boolean indexable) {}

    private static final class TestDataSource implements LocalizableDataSource<TestProduct> {

        private final GroupVersionKind resourceKind;
        private final List<TestProduct> products;
        private final long total;
        private final List<PageRequest> requests = new ArrayList<>();
        private RuntimeException error;

        private TestDataSource(GroupVersionKind resourceKind, List<TestProduct> products, long total) {
            this.resourceKind = resourceKind;
            this.products = products;
            this.total = total;
        }

        @Override
        public GroupVersionKind resourceKind() {
            return resourceKind;
        }

        @Override
        public String recordId(TestProduct record) {
            return record.id();
        }

        @Override
        public Mono<TestProduct> fetch(String id) {
            return Mono.empty();
        }

        @Override
        public Mono<ListResult<TestProduct>> list(PageRequest page) {
            requests.add(page);
            if (error != null) {
                return Mono.error(error);
            }
            return Mono.just(new ListResult<>(page.getPageNumber(), page.getPageSize(), total, products));
        }

        @Override
        public String permalink(TestProduct record) {
            return record.permalink();
        }

        @Override
        public Instant updatedAt(TestProduct record) {
            return record.updatedAt();
        }

        @Override
        public boolean indexable(TestProduct record) {
            return record.indexable();
        }
    }
}
