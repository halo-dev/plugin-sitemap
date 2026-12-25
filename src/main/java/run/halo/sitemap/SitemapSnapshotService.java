package run.halo.sitemap;

import java.net.URL;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

@Slf4j
@Component
public class SitemapSnapshotService {

    static final Duration REFRESH_RETRY_DELAY = Duration.ofMinutes(1);

    private final SitemapSnapshotBuilder snapshotBuilder;
    private final SitemapSnapshotStore snapshotStore;
    private final SitemapSettingsProvider settingsProvider;
    private final Clock clock;
    private final ConcurrentHashMap<String, Mono<SitemapSnapshot>> inFlight = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Instant> retryAfter = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, SitemapBuildFailure> lastFailures = new ConcurrentHashMap<>();

    @Autowired
    public SitemapSnapshotService(
            SitemapSnapshotBuilder snapshotBuilder,
            SitemapSnapshotStore snapshotStore,
            SitemapSettingsProvider settingsProvider) {
        this(snapshotBuilder, snapshotStore, settingsProvider, Clock.systemUTC());
    }

    SitemapSnapshotService(
            SitemapSnapshotBuilder snapshotBuilder,
            SitemapSnapshotStore snapshotStore,
            SitemapSettingsProvider settingsProvider,
            Clock clock) {
        this.snapshotBuilder = snapshotBuilder;
        this.snapshotStore = snapshotStore;
        this.settingsProvider = settingsProvider;
        this.clock = clock;
    }

    public Mono<SitemapSnapshot> getIndex(SitemapGeneratorOptions options) {
        var siteUrl = options.getSiteUrl();
        return Mono.fromCallable(() -> snapshotStore.loadCurrent(siteUrl))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(current -> {
                    if (current.isEmpty()) {
                        return refreshOnColdStart(options);
                    }
                    return settingsProvider.getRefreshInterval().flatMap(interval -> {
                        if (!isExpired(current.get(), interval)) {
                            return Mono.just(current.get());
                        }
                        refreshInBackground(options);
                        return Mono.just(current.get());
                    });
                });
    }

    public Mono<Optional<Path>> getPage(SitemapGeneratorOptions options, String filename) {
        var siteUrl = options.getSiteUrl();
        return Mono.fromCallable(() -> snapshotStore.loadCurrent(siteUrl))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(current -> {
                    var currentPage = current.flatMap(snapshot -> snapshot.pageFile(filename));
                    if (currentPage.isPresent()) {
                        return Mono.just(currentPage);
                    }
                    if (current.isPresent()) {
                        return Mono.fromCallable(() -> snapshotStore
                                        .loadPrevious(siteUrl)
                                        .flatMap(snapshot -> snapshot.pageFile(filename)))
                                .subscribeOn(Schedulers.boundedElastic());
                    }
                    return refreshOnColdStart(options)
                            .map(snapshot -> snapshot.pageFile(filename))
                            .defaultIfEmpty(Optional.empty());
                });
    }

    private Mono<SitemapSnapshot> refreshOnColdStart(SitemapGeneratorOptions options) {
        var siteKey = snapshotStore.siteKey(options.getSiteUrl());
        if (isInBackoff(siteKey)) {
            return Mono.error(new IllegalStateException(
                    "Sitemap snapshot is temporarily unavailable for " + options.getSiteUrl()));
        }
        return refresh(options, true);
    }

    public Mono<SitemapSnapshot> refresh(SitemapGeneratorOptions options) {
        return refresh(options, false);
    }

    private Mono<SitemapSnapshot> refresh(SitemapGeneratorOptions options, boolean reuseAvailableSnapshot) {
        var siteUrl = options.getSiteUrl();
        return Mono.defer(() -> {
            var siteKey = snapshotStore.siteKey(siteUrl);
            var existing = inFlight.get(siteKey);
            if (existing != null) {
                return existing;
            }
            var completion = Sinks.<SitemapSnapshot>one();
            Mono<SitemapSnapshot> pending = completion.asMono();
            var previous = inFlight.putIfAbsent(siteKey, pending);
            if (previous != null) {
                return previous;
            }
            lastFailures.remove(siteKey);
            var startedAt = System.nanoTime();
            Mono.defer(() -> {
                        if (reuseAvailableSnapshot) {
                            return loadAvailableOrBuild(options, siteKey, siteUrl);
                        }
                        return buildAndPublish(options);
                    })
                    .doOnSuccess(snapshot -> {
                        retryAfter.remove(siteKey);
                        lastFailures.remove(siteKey);
                        log.debug(
                                "Sitemap snapshot ready for {} in {} ms",
                                siteUrl,
                                Duration.ofNanos(System.nanoTime() - startedAt).toMillis());
                    })
                    .doOnError(error -> {
                        var occurredAt = clock.instant();
                        retryAfter.put(siteKey, occurredAt.plus(REFRESH_RETRY_DELAY));
                        lastFailures.put(siteKey, new SitemapBuildFailure(occurredAt, errorMessage(error)));
                        log.warn("Failed to generate sitemap snapshot for {}", siteUrl, error);
                    })
                    .doFinally(signal -> inFlight.remove(siteKey, pending))
                    .subscribe(completion::tryEmitValue, completion::tryEmitError);
            return pending;
        });
    }

    private Mono<SitemapSnapshot> loadAvailableOrBuild(SitemapGeneratorOptions options, String siteKey, URL siteUrl) {
        if (isInBackoff(siteKey)) {
            return Mono.error(new IllegalStateException("Sitemap snapshot is temporarily unavailable for " + siteUrl));
        }
        return Mono.fromCallable(() -> snapshotStore.loadCurrent(siteUrl))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(current -> current.isPresent() ? Mono.just(current.get()) : buildAndPublish(options));
    }

    Mono<Boolean> triggerRefresh(SitemapGeneratorOptions options) {
        return Mono.defer(() -> {
            var siteKey = snapshotStore.siteKey(options.getSiteUrl());
            if (inFlight.containsKey(siteKey)) {
                return Mono.just(false);
            }
            refresh(options).subscribe(snapshot -> {}, error -> {});
            return Mono.just(true);
        });
    }

    boolean isRefreshing(SitemapGeneratorOptions options) {
        return inFlight.containsKey(snapshotStore.siteKey(options.getSiteUrl()));
    }

    Optional<SitemapBuildFailure> getLastFailure(SitemapGeneratorOptions options) {
        return Optional.ofNullable(lastFailures.get(snapshotStore.siteKey(options.getSiteUrl())));
    }

    void clearFailureState(SitemapGeneratorOptions options) {
        var siteKey = snapshotStore.siteKey(options.getSiteUrl());
        retryAfter.remove(siteKey);
        lastFailures.remove(siteKey);
    }

    private Mono<SitemapSnapshot> buildAndPublish(SitemapGeneratorOptions options) {
        var siteUrl = options.getSiteUrl();
        var startedAt = System.nanoTime();
        return Mono.fromCallable(() -> snapshotStore.createStagingDirectory(siteUrl))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(staging -> Mono.defer(() -> snapshotBuilder.build(options, staging))
                        .flatMap(result -> Mono.fromCallable(() -> {
                                    snapshotStore.publish(siteUrl, staging, result, clock.instant());
                                    return snapshotStore
                                            .loadCurrent(siteUrl)
                                            .orElseThrow(() -> new IllegalStateException(
                                                    "Published sitemap snapshot is not readable for " + siteUrl));
                                })
                                .subscribeOn(Schedulers.boundedElastic()))
                        .onErrorResume(error -> Mono.fromRunnable(() -> snapshotStore.discard(staging))
                                .subscribeOn(Schedulers.boundedElastic())
                                .then(Mono.<SitemapSnapshot>error(error))))
                .doOnSuccess(snapshot -> log.info(
                        "Generated sitemap snapshot for {} in {} ms: {} URLs, {} child sitemaps",
                        siteUrl,
                        Duration.ofNanos(System.nanoTime() - startedAt).toMillis(),
                        snapshot.urlCount(),
                        snapshot.pageFiles().size()));
    }

    private void refreshInBackground(SitemapGeneratorOptions options) {
        var siteUrl = options.getSiteUrl();
        var siteKey = snapshotStore.siteKey(siteUrl);
        if (inFlight.containsKey(siteKey)) {
            return;
        }
        if (isInBackoff(siteKey)) {
            log.debug("Skip sitemap snapshot refresh for {} until {}", siteUrl, retryAfter.get(siteKey));
            return;
        }
        refresh(options).subscribe(snapshot -> log.debug("Sitemap snapshot refreshed for {}", siteUrl), error -> {
            // refresh() already logs the failure
        });
    }

    boolean isExpired(SitemapSnapshot snapshot, Duration refreshInterval) {
        return !clock.instant().isBefore(snapshot.generatedAt().plus(refreshInterval));
    }

    private static String errorMessage(Throwable error) {
        var message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    private boolean isInBackoff(String siteKey) {
        var retryAt = retryAfter.get(siteKey);
        return retryAt != null && clock.instant().isBefore(retryAt);
    }
}
