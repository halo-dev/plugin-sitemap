package run.halo.sitemap;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    static final Duration SOURCE_TIMEOUT = Duration.ofSeconds(10);
    static final int MAX_URLS_PER_SITEMAP = 50_000;
    static final long MAX_SITEMAP_SIZE_BYTES = 50L * 1024 * 1024;
    private static final Pattern SOURCE_NAME_PATTERN = Pattern.compile("[a-z0-9][a-z0-9-]*");

    private final ExtensionGetter extensionGetter;

    public Mono<SitemapSnapshot> build(SitemapGeneratorOptions options) {
        var sitemapBuilder = new SitemapBuilder(options.getDateTimeFormatter());
        return extensionGetter
                .getEnabledExtensions(SitemapSource.class)
                .collectList()
                .map(this::normalizeSources)
                .flatMap(sources -> buildSnapshot(sources, options, sitemapBuilder));
    }

    private List<NamedSource> normalizeSources(List<SitemapSource> sources) {
        Map<String, NamedSource> uniqueSources = new LinkedHashMap<>();
        for (SitemapSource source : sources) {
            String name = source.name();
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

    private Mono<SitemapSnapshot> buildSnapshot(
            List<NamedSource> sources, SitemapGeneratorOptions options, SitemapBuilder sitemapBuilder) {
        var seenUrls = new HashSet<String>();
        return Flux.fromIterable(sources)
                .concatMap(source -> listEntries(source, options, seenUrls)
                        .map(entries -> buildPages(source.name(), entries, sitemapBuilder)))
                .collectList()
                .map(pageGroups -> assembleSnapshot(pageGroups, options, sitemapBuilder));
    }

    private Mono<List<SitemapXmlEntry>> listEntries(
            NamedSource source, SitemapGeneratorOptions options, Set<String> seenUrls) {
        return Flux.defer(() -> source.source().list())
                .timeout(SOURCE_TIMEOUT)
                .onErrorResume(error -> {
                    log.warn("Failed to list sitemap entries from source [{}]", source.name(), error);
                    return Flux.empty();
                })
                .concatMap(entry -> normalizeEntry(source.name(), entry, options))
                .filter(entry -> seenUrls.add(entry.loc()))
                .collectList();
    }

    private Mono<SitemapXmlEntry> normalizeEntry(
            String sourceName, SitemapEntry entry, SitemapGeneratorOptions options) {
        if (entry == null || StringUtils.isBlank(entry.loc())) {
            log.warn("Skip blank sitemap URL from source [{}]", sourceName);
            return Mono.empty();
        }
        try {
            return Mono.just(options.transform(entry));
        } catch (RuntimeException error) {
            log.warn("Skip invalid sitemap URL [{}] from source [{}]: {}", entry.loc(), sourceName, error.getMessage());
            return Mono.empty();
        }
    }

    private List<SitemapPage> buildPages(
            String sourceName, List<SitemapXmlEntry> entries, SitemapBuilder sitemapBuilder) {
        if (entries.isEmpty()) {
            return List.of();
        }
        long maxBodyBytes = MAX_SITEMAP_SIZE_BYTES - sitemapBuilder.emptyUrlsetOverheadBytes();
        var pages = new ArrayList<SitemapPage>();
        var current = new ArrayList<SitemapXmlEntry>();
        long currentBytes = 0;
        Instant currentLastModified = null;
        for (SitemapXmlEntry entry : entries) {
            long entryBytes = sitemapBuilder.buildUrlEntryXml(entry).getBytes(StandardCharsets.UTF_8).length;
            if (!current.isEmpty()
                    && (current.size() >= MAX_URLS_PER_SITEMAP || currentBytes + entryBytes > maxBodyBytes)) {
                pages.add(buildPage(sourceName, pages.size() + 1, current, currentLastModified, sitemapBuilder));
                current = new ArrayList<>();
                currentBytes = 0;
                currentLastModified = null;
            }
            current.add(entry);
            currentBytes += entryBytes;
            if (entry.lastModifiedTime() != null
                    && (currentLastModified == null || entry.lastModifiedTime().isAfter(currentLastModified))) {
                currentLastModified = entry.lastModifiedTime();
            }
        }
        if (!current.isEmpty()) {
            pages.add(buildPage(sourceName, pages.size() + 1, current, currentLastModified, sitemapBuilder));
        }
        return pages;
    }

    private SitemapPage buildPage(
            String sourceName,
            int pageNumber,
            List<SitemapXmlEntry> entries,
            Instant lastModifiedTime,
            SitemapBuilder sitemapBuilder) {
        return new SitemapPage(
                sourceName + "-" + pageNumber + ".xml", sitemapBuilder.buildSitemapXml(entries), lastModifiedTime);
    }

    private SitemapSnapshot assembleSnapshot(
            List<List<SitemapPage>> pageGroups, SitemapGeneratorOptions options, SitemapBuilder sitemapBuilder) {
        var pageXmlByFilename = new LinkedHashMap<String, String>();
        var indexEntries = new ArrayList<SitemapXmlEntry>();
        for (List<SitemapPage> pages : pageGroups) {
            for (SitemapPage page : pages) {
                pageXmlByFilename.put(page.filename(), page.xml());
                indexEntries.add(
                        options.transform(new SitemapEntry("/sitemaps/" + page.filename(), page.lastModifiedTime())));
            }
        }
        if (indexEntries.isEmpty()) {
            return new SitemapSnapshot("", Map.of());
        }
        if (indexEntries.size() > MAX_URLS_PER_SITEMAP) {
            log.warn(
                    "Sitemap index has {} child sitemaps, exceeding the protocol limit of {}",
                    indexEntries.size(),
                    MAX_URLS_PER_SITEMAP);
        }
        String indexXml = sitemapBuilder.buildSitemapIndexXml(indexEntries);
        long indexBytes = indexXml.getBytes(StandardCharsets.UTF_8).length;
        if (indexBytes > MAX_SITEMAP_SIZE_BYTES) {
            log.warn(
                    "Sitemap index size {} bytes exceeds the protocol limit of {} bytes",
                    indexBytes,
                    MAX_SITEMAP_SIZE_BYTES);
        }
        return new SitemapSnapshot(indexXml, pageXmlByFilename);
    }

    private record SitemapPage(String filename, String xml, Instant lastModifiedTime) {}

    private record NamedSource(String name, SitemapSource source) {}
}
