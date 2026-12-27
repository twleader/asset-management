package com.steven.assets.externalmaterials.service;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.UUID;

/** 保存每輪已產生的 JSON 原件。快照本身不代表每日檔已發布或讀者已採用。 */
final class PublicInfoSnapshotWriter {
    private PublicInfoSnapshotWriter() {}

    static Path save(Path stagedJson, LocalDate exportDate) throws IOException {
        Path root = sharedDirectory(stagedJson.getParent().resolve("public_info_snapshots"));
        Path day = sharedDirectory(root.resolve(exportDate.toString()));
        // 排他建立，即使同一批 bytes 重複匯出，也各自保留完整檔案。
        Path version = Files.createDirectory(day.resolve(UUID.randomUUID().toString()));
        Path tmp = Files.createTempFile(version, ".snapshot-", ".tmp");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = new DigestInputStream(Files.newInputStream(stagedJson, LinkOption.NOFOLLOW_LINKS), digest);
                 var output = Files.newOutputStream(tmp, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                input.transferTo(output);
            }
            Path target = version.resolve(HexFormat.of().formatHex(digest.digest()) + ".json");
            return Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("無法計算公開資訊快照 SHA-256", e);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static Path sharedDirectory(Path path) throws IOException {
        try {
            return Files.createDirectory(path);
        } catch (FileAlreadyExistsException exists) {
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                throw exists;
            }
            return path;
        }
    }
}
