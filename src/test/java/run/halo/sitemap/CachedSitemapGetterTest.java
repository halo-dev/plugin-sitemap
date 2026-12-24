package run.halo.sitemap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.MalformedURLException;
import java.net.URL;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;

@ExtendWith(MockitoExtension.class)
public class CachedSitemapGetterTest {
    @Mock
    private SitemapSnapshotBuilder snapshotBuilder;

    private CachedSitemapGetter getter;
    private SitemapGeneratorOptions options;
    private SitemapSnapshot snapshot;

    @BeforeEach
    void setUp() throws MalformedURLException {
        snapshot = new SitemapSnapshot("<sitemapindex/>", Map.of("posts-1.xml", "<urlset/>"));
        when(snapshotBuilder.build(any())).thenReturn(Mono.just(snapshot));
        getter = new CachedSitemapGetter(snapshotBuilder);
        options = SitemapGeneratorOptions.builder()
                .siteUrl(new URL("http://localhost:8090"))
                .build();
    }

    @Test
    void get() throws InterruptedException, ExecutionException {
        assertEquals(snapshot, getter.get(options).block());
        verify(snapshotBuilder).build(any());

        var executorService = Executors.newCachedThreadPool();

        List<? extends Future<?>> futures = IntStream.range(0, 10)
                .mapToObj(i -> executorService.submit(() -> getter.get(options).block()))
                .toList();

        for (Future<?> future : futures) {
            future.get();
        }

        verify(snapshotBuilder, times(1)).build(any());
    }
}
