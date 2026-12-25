package run.halo.sitemap;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Component
@RequiredArgsConstructor
public class SitemapConsoleService {

    static final int DEFAULT_FILE_LIMIT = 200;
    static final int MAX_FILE_LIMIT = 1_000;
    private static final String INDEX_SOURCE = "index";

    private final SitemapSnapshotService snapshotService;
    private final SitemapSnapshotStore snapshotStore;
    private final SitemapSettingsProvider settingsProvider;

    public Mono<SitemapStatus> getStatus(SitemapGeneratorOptions options) {
        return Mono.zip(
                        Mono.fromCallable(() -> snapshotStore.loadCurrent(options.getSiteUrl()))
                                .subscribeOn(Schedulers.boundedElastic()),
                        settingsProvider.getRefreshInterval())
                .flatMap(tuple -> Mono.fromCallable(
                                () -> buildStatus(options, tuple.getT1().orElse(null), tuple.getT2()))
                        .subscribeOn(Schedulers.boundedElastic()));
    }

    public Mono<SitemapStatus> refresh(SitemapGeneratorOptions options) {
        return snapshotService.triggerRefresh(options).then(getStatus(options));
    }

    public Mono<SitemapStatus> clearCache(SitemapGeneratorOptions options) {
        return Mono.defer(() -> {
            if (snapshotService.isRefreshing(options)) {
                return Mono.error(new IllegalStateException("正在重建站点地图，请稍后再清理缓存"));
            }
            return Mono.fromRunnable(() -> {
                        snapshotStore.deleteSite(options.getSiteUrl());
                        snapshotService.clearFailureState(options);
                    })
                    .subscribeOn(Schedulers.boundedElastic())
                    .then(getStatus(options));
        });
    }

    public Mono<Optional<SitemapFileContent>> getFile(
            SitemapGeneratorOptions options, String filename, int offset, int limit) {
        return Mono.fromCallable(() -> {
                    var snapshot = snapshotStore.loadCurrent(options.getSiteUrl());
                    if (snapshot.isEmpty()) {
                        return Optional.<SitemapFileContent>empty();
                    }
                    var current = snapshot.get();
                    Path path;
                    boolean index;
                    if (SitemapSnapshotStore.INDEX_FILENAME.equals(filename)) {
                        path = current.indexFile();
                        index = true;
                    } else {
                        path = current.pageFile(filename).orElse(null);
                        index = false;
                    }
                    if (path == null) {
                        return Optional.<SitemapFileContent>empty();
                    }
                    var file = buildFileInfo(siteBaseUrl(options.getSiteUrl()), filename, path, index);
                    var parsed = readEntries(path, offset, limit);
                    return Optional.of(new SitemapFileContent(
                            file,
                            parsed.totalEntries(),
                            offset,
                            limit,
                            (long) offset + parsed.entries().size() < parsed.totalEntries(),
                            parsed.entries()));
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    private SitemapStatus buildStatus(
            SitemapGeneratorOptions options, SitemapSnapshot snapshot, Duration refreshInterval) {
        var siteUrl = options.getSiteUrl();
        var sitemapUrl = siteBaseUrl(siteUrl) + SitemapSnapshotStore.INDEX_FILENAME;
        var failure = snapshotService
                .getLastFailure(options)
                .map(error -> new SitemapBuildError(error.occurredAt().toString(), error.message()))
                .orElse(null);
        var refreshing = snapshotService.isRefreshing(options);
        var refreshIntervalHours = (int) refreshInterval.toHours();
        if (snapshot == null) {
            return new SitemapStatus(
                    false,
                    refreshing,
                    siteUrl.toString(),
                    sitemapUrl,
                    null,
                    null,
                    false,
                    refreshIntervalHours,
                    0,
                    0,
                    0,
                    List.of(),
                    failure);
        }

        var baseUrl = siteBaseUrl(siteUrl);
        var files = new ArrayList<SitemapFileInfo>();
        if (snapshot.indexFile() != null) {
            files.add(buildFileInfo(baseUrl, SitemapSnapshotStore.INDEX_FILENAME, snapshot.indexFile(), true));
        }
        snapshot.pageFiles().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> files.add(buildFileInfo(baseUrl, entry.getKey(), entry.getValue(), false)));
        var totalSizeBytes =
                files.stream().mapToLong(SitemapFileInfo::sizeBytes).sum();
        var expiresAt = snapshot.generatedAt().plus(refreshInterval);
        return new SitemapStatus(
                true,
                refreshing,
                siteUrl.toString(),
                sitemapUrl,
                snapshot.generatedAt().toString(),
                expiresAt.toString(),
                snapshotService.isExpired(snapshot, refreshInterval),
                refreshIntervalHours,
                snapshot.urlCount(),
                snapshot.pageFiles().size(),
                totalSizeBytes,
                files,
                failure);
    }

    private SitemapFileInfo buildFileInfo(String baseUrl, String filename, Path path, boolean index) {
        var relativePath = index ? "/" + filename : "/sitemaps/" + filename;
        var url = baseUrl + relativePath.substring(1);
        var source = index ? INDEX_SOURCE : sourceName(filename);
        return new SitemapFileInfo(filename, relativePath, url, source, index, fileSize(path));
    }

    private static String siteBaseUrl(URL siteUrl) {
        return StringUtils.appendIfMissing(siteUrl.toString(), "/");
    }

    private static String sourceName(String filename) {
        return filename.replaceFirst("-\\d+\\.xml$", "");
    }

    private static long fileSize(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            return 0;
        }
    }

    private static ParsedEntries readEntries(Path path, int offset, int limit) throws IOException {
        var factory = XMLInputFactory.newInstance();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        var entries = new ArrayList<SitemapUrlEntry>();
        var totalEntries = 0;
        try (InputStream input = Files.newInputStream(path)) {
            var reader = factory.createXMLStreamReader(input, StandardCharsets.UTF_8.name());
            try {
                String loc = null;
                String lastModified = null;
                var inEntry = false;
                var inLoc = false;
                var inLastModified = false;
                while (reader.hasNext()) {
                    var event = reader.next();
                    if (event == XMLStreamConstants.START_ELEMENT) {
                        var name = reader.getLocalName();
                        if ("url".equals(name) || "sitemap".equals(name)) {
                            inEntry = true;
                            loc = null;
                            lastModified = null;
                        } else if (inEntry && "loc".equals(name)) {
                            inLoc = true;
                        } else if (inEntry && "lastmod".equals(name)) {
                            inLastModified = true;
                        }
                    } else if (event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA) {
                        if (inLoc) {
                            loc = loc == null ? reader.getText() : loc + reader.getText();
                        } else if (inLastModified) {
                            lastModified = lastModified == null ? reader.getText() : lastModified + reader.getText();
                        }
                    } else if (event == XMLStreamConstants.END_ELEMENT) {
                        var name = reader.getLocalName();
                        if ("loc".equals(name)) {
                            inLoc = false;
                        } else if ("lastmod".equals(name)) {
                            inLastModified = false;
                        } else if (inEntry && ("url".equals(name) || "sitemap".equals(name))) {
                            if (loc != null && !loc.isBlank()) {
                                var currentIndex = totalEntries++;
                                if (currentIndex >= offset && entries.size() < limit) {
                                    entries.add(new SitemapUrlEntry(
                                            loc.trim(),
                                            lastModified == null || lastModified.isBlank()
                                                    ? null
                                                    : lastModified.trim()));
                                }
                            }
                            inEntry = false;
                        }
                    }
                }
            } finally {
                reader.close();
            }
        } catch (XMLStreamException e) {
            throw new IOException("Failed to parse sitemap file " + path, e);
        }
        return new ParsedEntries(totalEntries, entries);
    }

    private record ParsedEntries(int totalEntries, List<SitemapUrlEntry> entries) {}
}
