package run.halo.sitemap;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.plugin.extensionpoint.ExtensionGetter;

@Slf4j
@Component
@RequiredArgsConstructor
public class SitemapSnapshotBuilder {

    static final Duration SOURCE_PAGE_TIMEOUT = Duration.ofSeconds(10);
    static final int SOURCE_PAGE_SIZE = 1_000;
    static final int MAX_URLS_PER_SITEMAP = 50_000;
    static final int MAX_CONSECUTIVE_EMPTY_PAGES = 100;
    static final long MAX_SITEMAP_SIZE_BYTES = 50L * 1024 * 1024;
    private static final Pattern SOURCE_NAME_PATTERN = Pattern.compile("[a-z0-9][a-z0-9-]*");

    private final ExtensionGetter extensionGetter;
    private final SitemapSettingsProvider settingsProvider;

    public Mono<SitemapBuildResult> build(SitemapGeneratorOptions options, Path directory) {
        var sitemapBuilder = new SitemapBuilder(options.getDateTimeFormatter());
        return extensionGetter
                .getEnabledExtensions(SitemapSource.class)
                .collectList()
                .zipWith(settingsProvider.getQuerySuffixes())
                .flatMap(pair -> buildSnapshot(
                        normalizeSources(pair.getT1()),
                        pair.getT1().size(),
                        options,
                        sitemapBuilder,
                        directory,
                        pair.getT2()));
    }

    private List<NamedSource> normalizeSources(List<SitemapSource> sources) {
        Map<String, NamedSource> uniqueSources = new LinkedHashMap<>();
        for (SitemapSource source : sources) {
            String name;
            try {
                name = source.name();
            } catch (RuntimeException error) {
                log.warn(
                        "Skip sitemap source [{}] because its name could not be resolved: {}",
                        source.getClass().getName(),
                        error.toString());
                continue;
            }
            if (name == null || !SOURCE_NAME_PATTERN.matcher(name).matches()) {
                log.warn(
                        "Skip sitemap source [{}] because its name [{}] is invalid",
                        source.getClass().getName(),
                        name);
                continue;
            }
            NamedSource existing = uniqueSources.get(name);
            if (existing != null) {
                if (existing.source().getClass() != source.getClass()) {
                    log.warn(
                            "Skip duplicate sitemap source [{}] from [{}], keeping [{}]",
                            name,
                            source.getClass().getName(),
                            existing.source().getClass().getName());
                }
                continue;
            }
            uniqueSources.put(name, new NamedSource(name, source));
        }
        return uniqueSources.values().stream()
                .sorted(Comparator.comparing(NamedSource::name))
                .toList();
    }

    private Mono<SitemapBuildResult> buildSnapshot(
            List<NamedSource> sources,
            int enabledSourceCount,
            SitemapGeneratorOptions options,
            SitemapBuilder sitemapBuilder,
            Path directory,
            List<String> suffixes) {
        var state = new BuildState(options, sitemapBuilder, directory, enabledSourceCount, suffixes);
        return Flux.fromIterable(sources)
                .concatMap(source -> buildSource(source, state))
                .then(Mono.fromCallable(state::finish));
    }

    private Mono<Void> buildSource(NamedSource source, BuildState state) {
        return Mono.defer(() -> {
            var writer = new SourceWriter(source.name(), state);
            return Mono.fromSupplier(() -> 1)
                    .expand(page ->
                            fetchPage(source, page).flatMap(result -> consumePage(source, writer, page, result)))
                    .then(Mono.<Void>fromRunnable(() -> {
                        if (writer.isAborted()) {
                            return;
                        }
                        writer.finish();
                        state.add(writer.pages(), writer.urls());
                        state.sourceSucceeded();
                    }))
                    .doOnError(error -> writer.abort());
        });
    }

    private Mono<Integer> consumePage(NamedSource source, SourceWriter writer, int page, PageFetchResult result) {
        if (result.status() == FetchStatus.FAILED) {
            writer.abort();
            return Mono.empty();
        }
        if (result.status() == FetchStatus.END) {
            return Mono.empty();
        }
        var sitemapPage = result.page();
        var written = writer.write(sitemapPage.entries());
        if (!sitemapPage.hasNext()) {
            return Mono.empty();
        }
        if (written == 0) {
            writer.incrementEmptyPages();
        } else {
            writer.resetEmptyPages();
        }
        if (writer.emptyPages() >= MAX_CONSECUTIVE_EMPTY_PAGES) {
            log.warn(
                    "Sitemap source [{}] returned {} consecutive pages without new URLs, stopping at page {}",
                    source.name(),
                    writer.emptyPages(),
                    page);
            return Mono.empty();
        }
        return Mono.just(page + 1);
    }

    private Mono<PageFetchResult> fetchPage(NamedSource source, int page) {
        return Mono.defer(() -> {
                    Mono<SitemapPage> result = source.source().list(page, SOURCE_PAGE_SIZE);
                    return result == null ? Mono.empty() : result;
                })
                .timeout(SOURCE_PAGE_TIMEOUT)
                .map(pageResult -> PageFetchResult.fetched(pageResult == null ? SitemapPage.empty() : pageResult))
                .defaultIfEmpty(PageFetchResult.end())
                .onErrorResume(error -> {
                    log.warn("Failed to list sitemap entries from source [{}] at page {}", source.name(), page, error);
                    return Mono.just(PageFetchResult.failed());
                });
    }

    private static SitemapXmlEntry normalizeEntry(
            String sourceName, SitemapEntry entry, SitemapGeneratorOptions options) {
        if (entry == null || StringUtils.isBlank(entry.loc())) {
            log.warn("Skip blank sitemap URL from source [{}]", sourceName);
            return null;
        }
        try {
            return options.transform(entry);
        } catch (RuntimeException error) {
            log.warn("Skip invalid sitemap URL [{}] from source [{}]: {}", entry.loc(), sourceName, error.getMessage());
            return null;
        }
    }

    private static final class BuildState {
        private final SitemapGeneratorOptions options;
        private final SitemapBuilder sitemapBuilder;
        private final Path directory;
        private final int enabledSourceCount;
        private final List<String> suffixes;
        private final UrlFingerprintSet seenUrls = new UrlFingerprintSet();
        private final List<PageRef> pages = new ArrayList<>();
        private int urlCount;
        private int successfulSources;

        private BuildState(
                SitemapGeneratorOptions options,
                SitemapBuilder sitemapBuilder,
                Path directory,
                int enabledSourceCount,
                List<String> suffixes) {
            this.suffixes = suffixes;
            this.options = options;
            this.sitemapBuilder = sitemapBuilder;
            this.directory = directory;
            this.enabledSourceCount = enabledSourceCount;
        }

        private void add(List<PageRef> sourcePages, UrlFingerprintSet sourceUrls) {
            pages.addAll(sourcePages);
            seenUrls.addAll(sourceUrls);
            sourcePages.forEach(page -> urlCount += page.urlCount());
        }

        private void sourceSucceeded() {
            successfulSources++;
        }

        private SitemapBuildResult finish() {
            if (enabledSourceCount > 0 && successfulSources == 0) {
                throw new IllegalStateException("All " + enabledSourceCount + " sitemap source(s) failed");
            }
            if (pages.isEmpty()) {
                return new SitemapBuildResult(List.of(), 0);
            }
            if (pages.size() > MAX_URLS_PER_SITEMAP) {
                log.warn(
                        "Sitemap index has {} child sitemaps, exceeding the protocol limit of {}",
                        pages.size(),
                        MAX_URLS_PER_SITEMAP);
            }
            var indexFile = directory.resolve(SitemapSnapshotStore.INDEX_FILENAME);
            long indexBytes = sitemapBuilder.emptySitemapIndexOverheadBytes();
            try (var writer = Files.newBufferedWriter(
                    indexFile,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE)) {
                sitemapBuilder.writeSitemapIndexStart(writer);
                for (var page : pages) {
                    var indexEntry = options.transform(
                            new SitemapEntry("/sitemaps/" + page.filename(), page.lastModifiedTime()));
                    var entryXml = sitemapBuilder.buildSitemapIndexEntryXml(indexEntry);
                    writer.write(entryXml);
                    indexBytes += entryXml.getBytes(StandardCharsets.UTF_8).length;
                }
                sitemapBuilder.writeSitemapIndexEnd(writer);
            } catch (IOException e) {
                throw new UncheckedIOException("Failed to write sitemap index " + indexFile, e);
            }
            if (indexBytes > MAX_SITEMAP_SIZE_BYTES) {
                log.warn(
                        "Sitemap index size {} bytes exceeds the protocol limit of {} bytes",
                        indexBytes,
                        MAX_SITEMAP_SIZE_BYTES);
            }
            return new SitemapBuildResult(pages.stream().map(PageRef::filename).toList(), urlCount);
        }
    }

    private static final class SourceWriter {
        private final String sourceName;
        private final BuildState state;
        private final UrlFingerprintSet sourceUrls = new UrlFingerprintSet();
        private final List<PageRef> completedPages = new ArrayList<>();
        private BufferedWriter writer;
        private Path currentFile;
        private int pageNumber;
        private int emptyPages;
        private int currentUrlCount;
        private long currentBytes;
        private Instant currentLastModified;
        private boolean aborted;

        private SourceWriter(String sourceName, BuildState state) {
            this.sourceName = sourceName;
            this.state = state;
        }

        private int write(List<SitemapEntry> entries) {
            var written = 0;
            for (var entry : entries) {
                written += writeEntry(entry);
                if (entry == null || StringUtils.isBlank(entry.loc())) {
                    continue;
                }
                for (String suffix : state.suffixes) {
                    String loc = entry.loc();
                    int hash = loc.indexOf('#');
                    String base = hash < 0 ? loc : loc.substring(0, hash);
                    String query = suffix.substring(1);
                    String key = query.substring(0, query.indexOf('=') + 1);
                    int question = base.indexOf('?');
                    if (question >= 0 && ("&" + base.substring(question + 1)).contains("&" + key)) {
                        continue;
                    }
                    String variant = base + (question < 0 ? "?" : "&") + query + loc.substring(base.length());
                    written += writeEntry(new SitemapEntry(variant, entry.lastModifiedTime()));
                }
            }
            return written;
        }

        private int writeEntry(SitemapEntry entry) {
            var normalized = normalizeEntry(sourceName, entry, state.options);
            if (normalized == null) {
                return 0;
            }
            var loc = normalized.loc();
            var fingerprint = state.seenUrls.fingerprint(loc);
            if (state.seenUrls.contains(fingerprint) || !sourceUrls.addIfAbsent(fingerprint)) {
                return 0;
            }
            var entryXml = state.sitemapBuilder.buildUrlEntryXml(normalized);
            var entryBytes = entryXml.getBytes(StandardCharsets.UTF_8).length;
            if (writer != null
                    && (currentUrlCount >= MAX_URLS_PER_SITEMAP
                            || currentBytes + entryBytes > MAX_SITEMAP_SIZE_BYTES)) {
                closeCurrentPage();
            }
            if (writer == null) {
                openNextPage();
            }
            try {
                writer.write(entryXml);
            } catch (IOException e) {
                throw new UncheckedIOException("Failed to write sitemap page " + currentFile, e);
            }
            currentUrlCount++;
            currentBytes += entryBytes;
            if (normalized.lastModifiedTime() != null
                    && (currentLastModified == null
                            || normalized.lastModifiedTime().isAfter(currentLastModified))) {
                currentLastModified = normalized.lastModifiedTime();
            }
            return 1;
        }

        private void openNextPage() {
            pageNumber++;
            currentFile = state.directory.resolve(sourceName + "-" + pageNumber + ".xml");
            try {
                writer = Files.newBufferedWriter(
                        currentFile,
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE);
                state.sitemapBuilder.writeUrlsetStart(writer);
            } catch (IOException e) {
                closeQuietly();
                throw new UncheckedIOException("Failed to create sitemap page " + currentFile, e);
            }
            currentUrlCount = 0;
            currentBytes = state.sitemapBuilder.emptyUrlsetOverheadBytes();
            currentLastModified = null;
        }

        private void closeCurrentPage() {
            if (writer == null) {
                return;
            }
            var file = currentFile;
            try {
                state.sitemapBuilder.writeUrlsetEnd(writer);
                writer.close();
            } catch (IOException e) {
                closeQuietly();
                throw new UncheckedIOException("Failed to finish sitemap page " + file, e);
            } finally {
                writer = null;
            }
            completedPages.add(new PageRef(file.getFileName().toString(), currentLastModified, currentUrlCount));
            currentFile = null;
            currentUrlCount = 0;
            currentBytes = 0;
            currentLastModified = null;
        }

        private void finish() {
            closeCurrentPage();
        }

        private void abort() {
            aborted = true;
            closeQuietly();
            if (currentFile != null) {
                deleteQuietly(currentFile);
                currentFile = null;
            }
            for (var page : completedPages) {
                deleteQuietly(state.directory.resolve(page.filename()));
            }
            completedPages.clear();
            sourceUrls.clear();
        }

        private boolean isAborted() {
            return aborted;
        }

        private List<PageRef> pages() {
            return completedPages;
        }

        private UrlFingerprintSet urls() {
            return sourceUrls;
        }

        private void incrementEmptyPages() {
            emptyPages++;
        }

        private void resetEmptyPages() {
            emptyPages = 0;
        }

        private int emptyPages() {
            return emptyPages;
        }

        private void closeQuietly() {
            if (writer != null) {
                try {
                    writer.close();
                } catch (IOException ignored) {
                }
                writer = null;
            }
        }

        private void deleteQuietly(Path file) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                log.warn("Failed to delete sitemap page [{}]", file, e);
            }
        }
    }

    private enum FetchStatus {
        FETCHED,
        END,
        FAILED
    }

    private record PageFetchResult(FetchStatus status, SitemapPage page) {
        private static PageFetchResult fetched(SitemapPage page) {
            return new PageFetchResult(FetchStatus.FETCHED, page);
        }

        private static PageFetchResult end() {
            return new PageFetchResult(FetchStatus.END, SitemapPage.empty());
        }

        private static PageFetchResult failed() {
            return new PageFetchResult(FetchStatus.FAILED, SitemapPage.empty());
        }
    }

    private record PageRef(String filename, Instant lastModifiedTime, int urlCount) {}

    private record NamedSource(String name, SitemapSource source) {}
}
