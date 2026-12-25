package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.steven.assets.srpp.SrppJcs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** 核心部位賣出觀察狀態檔的引用。任何一處讀不完整就回傳空值，避免誤刪仍被引用的報告。 */
@Component
public final class FileSrppReportReferencedRuns implements SrppReportReferencedRuns {
    private static final Logger LOG = LoggerFactory.getLogger(FileSrppReportReferencedRuns.class);
    private static final List<String> CONSUMERS = List.of("Codex", "Claude");
    private static final int MAX_BYTES = 256 * 1024;
    private final String configured;
    private final int maxFiles;

    @Autowired
    public FileSrppReportReferencedRuns(@Value("${srpp.tw-core-watch-projection-dir:}") String configured) {
        this(configured, 32_768);
    }

    FileSrppReportReferencedRuns(String configured, int maxFiles) {
        this.configured = configured;
        this.maxFiles = maxFiles;
    }

    @Override
    public Optional<Set<UUID>> read() {
        try {
            require(configured != null && !configured.isBlank());
            Path root = Path.of(configured);
            require(root.isAbsolute() && root.equals(root.normalize()));
            Set<UUID> runs = new HashSet<>();
            for (String consumer : CONSUMERS) {
                for (Path file : jsonFiles(root.resolve(consumer))) {
                    collect(file, runs);
                }
            }
            return Optional.of(Set.copyOf(runs));
        } catch (IOException | RuntimeException unusable) {
            LOG.warn("SRPP 觀察狀態檔無法完整讀取 exception={}", unusable.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private List<Path> jsonFiles(Path directory) throws IOException {
        for (Path path = directory; path != null; path = path.getParent()) {
            require(!Files.isSymbolicLink(path));
        }
        require(Files.isDirectory(directory, NOFOLLOW_LINKS));
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries) {
                // 寫入端先用沒有 .json 副檔名的暫存檔，再以原子連結發布。
                if (entry.getFileName().toString().endsWith(".json")) {
                    files.add(entry);
                    require(files.size() <= maxFiles);
                }
            }
        }
        require(!files.isEmpty());
        return files;
    }

    private static void collect(Path file, Set<UUID> runs) throws IOException {
        require(Files.isRegularFile(file, NOFOLLOW_LINKS));
        byte[] raw;
        try (InputStream input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            raw = input.readNBytes(MAX_BYTES + 1);
        }
        require(raw.length <= MAX_BYTES);
        String text = new String(raw, StandardCharsets.UTF_8);
        require(Arrays.equals(raw, text.getBytes(StandardCharsets.UTF_8)));
        JsonNode items = SrppJcs.parseStrict(text).path("items");
        require(items.isArray());
        for (JsonNode item : items) {
            String run = item.path("proof").path("calculationRunId").textValue();
            require(run != null);
            UUID id = UUID.fromString(run);
            require(run.equals(id.toString()));
            runs.add(id);
        }
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException("CORE_WATCH_REFERENCES_UNAVAILABLE");
    }
}
