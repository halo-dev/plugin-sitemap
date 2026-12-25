package run.halo.sitemap;

import java.time.Duration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import run.halo.app.plugin.ReactiveSettingFetcher;

@Slf4j
@Component
@RequiredArgsConstructor
public class SitemapSettingsProvider {

    static final String SETTINGS_GROUP = "sitemap";
    static final String REFRESH_INTERVAL_HOURS = "refreshIntervalHours";
    static final int DEFAULT_REFRESH_INTERVAL_HOURS = 6;
    static final int MIN_REFRESH_INTERVAL_HOURS = 1;
    static final int MAX_REFRESH_INTERVAL_HOURS = 168;
    static final Duration DEFAULT_REFRESH_INTERVAL = Duration.ofHours(DEFAULT_REFRESH_INTERVAL_HOURS);

    private final ReactiveSettingFetcher settingFetcher;

    public Mono<Duration> getRefreshInterval() {
        return Mono.defer(() -> settingFetcher.get(SETTINGS_GROUP))
                .mapNotNull(node -> node.get(REFRESH_INTERVAL_HOURS))
                .map(node -> node.asInt(DEFAULT_REFRESH_INTERVAL_HOURS))
                .defaultIfEmpty(DEFAULT_REFRESH_INTERVAL_HOURS)
                .map(hours -> Duration.ofHours(clamp(hours)))
                .onErrorResume(error -> {
                    log.warn("Failed to read sitemap settings, using default refresh interval", error);
                    return Mono.just(DEFAULT_REFRESH_INTERVAL);
                });
    }

    private static int clamp(int hours) {
        return Math.max(MIN_REFRESH_INTERVAL_HOURS, Math.min(MAX_REFRESH_INTERVAL_HOURS, hours));
    }
}
