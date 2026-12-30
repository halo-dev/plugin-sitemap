package run.halo.sitemap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import run.halo.app.plugin.ReactiveSettingFetcher;

class SitemapSettingsProviderTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ReactiveSettingFetcher settingFetcher;
    private SitemapSettingsProvider provider;

    @BeforeEach
    void setUp() {
        settingFetcher = mock(ReactiveSettingFetcher.class);
        provider = new SitemapSettingsProvider(settingFetcher);
    }

    @Test
    void readsDistinctQuerySuffixesAndIgnoresInvalidLines() {
        var node = MAPPER.createObjectNode().put("querySuffixes", " ?lang=en\n?lang=en\n#bad\n?lang=zh-CN");
        when(settingFetcher.get(SitemapSettingsProvider.SETTINGS_GROUP)).thenReturn(Mono.just(node));

        assertEquals(List.of("?lang=en", "?lang=zh-CN"), provider.getQuerySuffixes().block());
    }

    @Test
    void returnsDefaultWhenSettingsAreMissing() {
        when(settingFetcher.get(SitemapSettingsProvider.SETTINGS_GROUP)).thenReturn(Mono.empty());

        assertEquals(
                SitemapSettingsProvider.DEFAULT_REFRESH_INTERVAL,
                provider.getRefreshInterval().block());
    }

    @Test
    void returnsConfiguredRefreshInterval() {
        when(settingFetcher.get(SitemapSettingsProvider.SETTINGS_GROUP))
                .thenReturn(
                        Mono.just(MAPPER.createObjectNode().put(SitemapSettingsProvider.REFRESH_INTERVAL_HOURS, 12)));

        assertEquals(Duration.ofHours(12), provider.getRefreshInterval().block());
    }

    @Test
    void clampsRefreshIntervalToSupportedRange() {
        when(settingFetcher.get(SitemapSettingsProvider.SETTINGS_GROUP))
                .thenReturn(
                        Mono.just(MAPPER.createObjectNode().put(SitemapSettingsProvider.REFRESH_INTERVAL_HOURS, 0)));

        assertEquals(
                Duration.ofHours(SitemapSettingsProvider.MIN_REFRESH_INTERVAL_HOURS),
                provider.getRefreshInterval().block());

        when(settingFetcher.get(SitemapSettingsProvider.SETTINGS_GROUP))
                .thenReturn(
                        Mono.just(MAPPER.createObjectNode().put(SitemapSettingsProvider.REFRESH_INTERVAL_HOURS, 500)));

        assertEquals(
                Duration.ofHours(SitemapSettingsProvider.MAX_REFRESH_INTERVAL_HOURS),
                provider.getRefreshInterval().block());
    }

    @Test
    void fallsBackToDefaultWhenValueIsInvalid() {
        when(settingFetcher.get(SitemapSettingsProvider.SETTINGS_GROUP))
                .thenReturn(Mono.just(
                        MAPPER.createObjectNode().put(SitemapSettingsProvider.REFRESH_INTERVAL_HOURS, "invalid")));

        assertEquals(
                SitemapSettingsProvider.DEFAULT_REFRESH_INTERVAL,
                provider.getRefreshInterval().block());
    }

    @Test
    void fallsBackToDefaultWhenSettingsCannotBeRead() {
        when(settingFetcher.get(SitemapSettingsProvider.SETTINGS_GROUP))
                .thenReturn(Mono.error(new IllegalStateException("failed")));

        assertEquals(
                SitemapSettingsProvider.DEFAULT_REFRESH_INTERVAL,
                provider.getRefreshInterval().block());
    }
}
