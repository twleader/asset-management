package com.steven.assets.service.srpp.report;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class FileSrppReportReferencedRunsTest {
    private static final UUID FIRST = UUID.fromString("a25cee97-dd20-47d7-8274-4fd7903ecaba");
    private static final UUID SECOND = UUID.fromString("b25cee97-dd20-47d7-8274-4fd7903ecaba");
    private static final UUID THIRD = UUID.fromString("c25cee97-dd20-47d7-8274-4fd7903ecaba");
    @TempDir Path temp;
    private Path root;

    @BeforeEach
    void validState() throws IOException {
        root = Files.createDirectory(temp.toRealPath().resolve("watch"));
        Files.createDirectory(root.resolve("Codex"));
        Files.createDirectory(root.resolve("Claude"));
        write("Codex/1.json", items(FIRST, SECOND));
        write("Claude/1.json", items(THIRD));
    }

    @Test
    void collectsEveryFileOfBothConsumersAndIgnoresOtherExtensions() throws IOException {
        write("Codex/2.json", "{\"items\":[]}");
        write("Codex/3.json", items(FIRST));
        write("Codex/.pending-tmp", "not json");
        assertThat(read()).contains(Set.of(FIRST, SECOND, THIRD));
    }

    @Test
    void emptyItemsAreAValidEmptyResult() throws IOException {
        write("Codex/1.json", "{\"items\":[]}");
        write("Claude/1.json", "{\"items\":[]}");
        assertThat(read()).hasValueSatisfying(runs -> assertThat(runs).isEmpty());
    }

    @Test
    void unusableConfigurationIsUnavailable() {
        assertThat(new FileSrppReportReferencedRuns(null).read()).isEmpty();
        assertThat(new FileSrppReportReferencedRuns("").read()).isEmpty();
        assertThat(new FileSrppReportReferencedRuns("  ").read()).isEmpty();
        Path relative = Path.of("").toAbsolutePath().relativize(root);
        assertThat(Files.isDirectory(relative.resolve("Codex"))).isTrue();
        assertThat(new FileSrppReportReferencedRuns(relative.toString()).read()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Codex", "Claude"})
    void missingOrEmptyConsumerDirectoryIsUnavailable(String consumer) throws IOException {
        Files.delete(root.resolve(consumer).resolve("1.json"));
        assertThat(read()).isEmpty();
        Files.delete(root.resolve(consumer));
        assertThat(read()).isEmpty();
    }

    @Test
    void symlinkedDirectoryOrFileIsUnavailable() throws IOException {
        Path link = Files.createSymbolicLink(root.resolveSibling("link"), root);
        assertThat(new FileSrppReportReferencedRuns(link.toString()).read()).isEmpty();

        Path outside = Files.writeString(root.resolveSibling("outside.json"), items(FIRST));
        Path file = Files.createSymbolicLink(root.resolve("Codex/2.json"), outside);
        assertThat(read()).isEmpty();
        Files.delete(file);
        assertThat(read()).isPresent();

        Path moved = Files.move(root.resolve("Claude"), root.resolveSibling("moved"));
        Files.createSymbolicLink(root.resolve("Claude"), moved);
        assertThat(read()).isEmpty();
    }

    @Test
    void fileCountAndSizeLimitsAreExact() throws IOException {
        write("Codex/2.json", items(FIRST));
        assertThat(new FileSrppReportReferencedRuns(root.toString(), 2).read()).isPresent();
        assertThat(new FileSrppReportReferencedRuns(root.toString(), 1).read()).isEmpty();

        String body = items(FIRST);
        write("Codex/2.json", body + " ".repeat(256 * 1024 - body.length()));
        assertThat(read()).isPresent();
        write("Codex/2.json", body + " ".repeat(256 * 1024 - body.length() + 1));
        assertThat(read()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "{", "[]", "{}", "{\"items\":null}", "{\"items\":{}}",
            "{\"items\":[{}]}", "{\"items\":[{\"proof\":{}}]}",
            "{\"items\":[{\"proof\":{\"calculationRunId\":null}}]}",
            "{\"items\":[{\"proof\":{\"calculationRunId\":7}}]}",
            "{\"items\":[{\"proof\":{\"calculationRunId\":\"1-1-1-1-1\"}}]}",
            "{\"items\":[{\"proof\":{\"calculationRunId\":\"not-a-uuid\"}}]}"})
    void oneUnreadableFileMakesTheWholeResultUnavailable(String body) throws IOException {
        write("Codex/2.json", body);
        assertThat(read()).isEmpty();
    }

    @Test
    void invalidUtf8IsUnavailable() throws IOException {
        Files.write(root.resolve("Codex/2.json"), "{\"items\":[],\"x\":\"\u00ff\"}".getBytes(StandardCharsets.ISO_8859_1));
        assertThat(read()).isEmpty();
    }

    private Optional<Set<UUID>> read() {
        return new FileSrppReportReferencedRuns(root.toString()).read();
    }

    private void write(String name, String body) throws IOException {
        Files.writeString(root.resolve(name), body);
    }

    private static String items(UUID... runs) {
        return Arrays.stream(runs).map(run -> "{\"proof\":{\"calculationRunId\":\"" + run + "\"}}")
                .collect(Collectors.joining(",", "{\"items\":[", "]}"));
    }
}
