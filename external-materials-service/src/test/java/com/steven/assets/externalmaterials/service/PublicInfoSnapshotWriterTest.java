package com.steven.assets.externalmaterials.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;

class PublicInfoSnapshotWriterTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 24);

    @Test
    void 並行保存完全相同的內容仍各有原件與正確摘要(@TempDir Path dir) throws Exception {
        Path staged = Files.writeString(dir.resolve("daily.tmp"), "{\r\n  \"title\" : \"新消息\"\r\n}\r\n");
        byte[] bytes = Files.readAllBytes(staged);
        String name = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)) + ".json";
        var ready = new CountDownLatch(8);
        var start = new CountDownLatch(1);
        var futures = new ArrayList<Future<Path>>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) throw new AssertionError("未啟動並行寫入");
                    return PublicInfoSnapshotWriter.save(staged, DAY);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
        }

        Files.writeString(staged, "新版本");
        var versions = new ArrayList<Path>();
        Path day = dir.resolve("public_info_snapshots").resolve(DAY.toString());
        for (var future : futures) {
            Path snapshot = future.get();
            versions.add(snapshot.getParent());
            assertThat(snapshot.getParent().getParent()).isEqualTo(day);
            String id = snapshot.getParent().getFileName().toString();
            assertThat(UUID.fromString(id).toString()).isEqualTo(id);
            assertThat(snapshot.getFileName().toString()).isEqualTo(name);
            assertThat(Files.readAllBytes(snapshot)).isEqualTo(bytes);
            try (var files = Files.list(snapshot.getParent())) {
                assertThat(files.toList()).containsExactly(snapshot);
            }
        }
        assertThat(versions).hasSize(8).doesNotHaveDuplicates();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void 快照根或日期路徑為符號連結均拒絕寫入(boolean root, @TempDir Path dir) throws IOException {
        Path staged = Files.writeString(dir.resolve("daily.tmp"), "{}");
        Path snapshots = dir.resolve("public_info_snapshots");
        Path elsewhere = Files.createDirectory(dir.resolve("elsewhere"));
        Path redirect = root ? snapshots : Files.createDirectory(snapshots).resolve(DAY.toString());
        Files.createSymbolicLink(redirect, elsewhere);

        assertThatIOException().isThrownBy(() -> PublicInfoSnapshotWriter.save(staged, DAY));
        assertThat(elsewhere).isEmptyDirectory();
        assertThat(Files.readString(staged)).isEqualTo("{}");
    }
}
