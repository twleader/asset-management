package com.steven.assets.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** 生產環境的 pg_dump / pg_restore 白名單子行程。 */
@Component
final class ProcessBackupDatabaseProcess implements BackupDatabaseProcess {

    static final long DUMP_TIMEOUT_SECONDS = 720;
    static final long RESTORE_TIMEOUT_SECONDS = 900;
    static final long VALIDATE_TIMEOUT_SECONDS = 300;

    /** Task 706：SRPP 各列高度重複且重複距離超過 gzip 的 32 KB 視窗，需 zstd 長距離比對才壓得掉。 */
    static final String DUMP_COMPRESSION = "--compress=zstd:level=9,long";

    /** Drive data exclusions: Tasks 498/542/647. Schema/triggers and canonical US import/state remain backed up. */
    static final String EXCLUDED_DATA_AI_FLOW_RUN = "public.ai_flow_run";
    static final String EXCLUDED_DATA_AI_FLOW_EVENT = "public.ai_flow_event";
    static final String EXCLUDED_DATA_SRPP_REPORT_PACKAGE = "public.srpp_report_calculation_package";
    static final String EXCLUDED_DATA_SRPP_REPORT_RESERVATION_PROJECTION = "public.srpp_report_reservation_projection";
    static final String EXCLUDED_DATA_SRPP_REPORT_BASE = "public.srpp_report_calculation_base";
    static final String EXCLUDED_DATA_SRPP_US_REPORT_PACKAGE = "public.srpp_us_report_package";
    static final String EXCLUDED_DATA_SRPP_US_WATCH_TRANSITION = "public.srpp_us_watch_transition";
    static final List<String> EXCLUDED_DATA_TABLES = List.of(
            EXCLUDED_DATA_AI_FLOW_RUN,
            EXCLUDED_DATA_AI_FLOW_EVENT,
            EXCLUDED_DATA_SRPP_REPORT_PACKAGE,
            EXCLUDED_DATA_SRPP_REPORT_RESERVATION_PROJECTION,
            EXCLUDED_DATA_SRPP_REPORT_BASE,
            EXCLUDED_DATA_SRPP_US_REPORT_PACKAGE,
            EXCLUDED_DATA_SRPP_US_WATCH_TRANSITION);

    private static final AtomicBoolean PROCESS_CLEANUP_UNSAFE = new AtomicBoolean();

    private final String dbHost;
    private final String dbPort;
    private final String dbName;
    private final String dbUser;
    private final String dbPassword;
    private final ProcessStarter processStarter;

    @Autowired
    ProcessBackupDatabaseProcess(
            @Value("${DB_HOST:postgres}") String dbHost,
            @Value("${DB_PORT:5432}") String dbPort,
            @Value("${DB_NAME}") String dbName,
            @Value("${DB_USERNAME}") String dbUser,
            @Value("${DB_PASSWORD}") String dbPassword) {
        this(dbHost, dbPort, dbName, dbUser, dbPassword, ProcessBuilder::start);
    }

    ProcessBackupDatabaseProcess(
            String dbHost,
            String dbPort,
            String dbName,
            String dbUser,
            String dbPassword,
            ProcessStarter processStarter) {
        this.dbHost = dbHost;
        this.dbPort = dbPort;
        this.dbName = dbName;
        this.dbUser = dbUser;
        this.dbPassword = dbPassword;
        this.processStarter = processStarter;
    }

    @Override
    public void dump(Path outputFile) {
        List<String> command = new ArrayList<>(List.of(
                "pg_dump",
                "-h", dbHost,
                "-p", dbPort,
                "-U", dbUser,
                "-d", dbName,
                "--format=custom",
                DUMP_COMPRESSION,
                "--no-owner",
                "--no-acl"
        ));
        for (String table : EXCLUDED_DATA_TABLES) {
            command.add("--exclude-table-data=" + table);
        }
        run(List.copyOf(command), outputFile, "pg_dump");
    }

    @Override
    public void validate(Path inputFile) {
        run(List.of("pg_restore", "--list", inputFile.toString()), null, "pg_restore --list");
    }

    @Override
    public void restore(Path inputFile) {
        run(List.of(
                "pg_restore",
                "-h", dbHost,
                "-p", dbPort,
                "-U", dbUser,
                "-d", dbName,
                "--clean",
                "--if-exists",
                "--no-owner",
                "--no-acl",
                inputFile.toString()
        ), null, "pg_restore");
    }

    private void run(List<String> command, Path stdoutFile, String label) {
        if (PROCESS_CLEANUP_UNSAFE.get()) throw new BackupSafeFailureException("資料庫備份子行程狀態未定，已停止後續操作");
        Path stderrFile = null;
        Process process = null;
        try {
            stderrFile = Files.createTempFile("backup-pg-err-", ".tmp");
            Files.setPosixFilePermissions(stderrFile, PosixFilePermissions.fromString("rw-------"));
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.environment().put("PGPASSWORD", dbPassword);
            if (stdoutFile == null) {
                builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            } else {
                builder.redirectOutput(stdoutFile.toFile());
            }
            builder.redirectError(stderrFile.toFile());
            long maximum = switch (label) {
                case "pg_restore" -> RESTORE_TIMEOUT_SECONDS;
                case "pg_restore --list" -> VALIDATE_TIMEOUT_SECONDS;
                default -> DUMP_TIMEOUT_SECONDS;
            };
            long timeoutSeconds = BackupWorkflowDeadline.commandSeconds(maximum);
            process = processStarter.start(builder);
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                terminateAndWait(process);
                throw new BackupSafeFailureException(label + " 執行逾時");
            }
            if (process.exitValue() != 0) {
                // stderr 可能含資料庫細節；只回固定摘要，不把原始內容帶進 exception/log。
                throw new BackupSafeFailureException(label + " 執行失敗");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            if (process != null) {
                terminateAndWait(process);
            }
            throw new BackupSafeFailureException(label + " 執行被中斷");
        } catch (IOException | UnsupportedOperationException | SecurityException failure) {
            if (process != null) {
                terminateAndWait(process);
            }
            throw new BackupSafeFailureException(label + " 無法執行");
        } finally {
            if (stderrFile != null) {
                try {
                    Files.deleteIfExists(stderrFile);
                } catch (IOException ignored) {
                    // 不讓清理錯誤覆蓋主要結果。
                }
            }
        }
    }

    private static void terminateAndWait(Process process) {
        List<ProcessHandle> descendants = new ArrayList<>(process.toHandle().descendants().toList());
        for (ProcessHandle child : descendants) child.destroyForcibly();
        process.destroyForcibly();
        boolean interrupted = false;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while ((process.isAlive() || descendants.stream().anyMatch(ProcessHandle::isAlive))
                && System.nanoTime() < deadline) {
            try {
                process.waitFor(100, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
                interrupted = true;
            }
        }
        if (process.isAlive() || descendants.stream().anyMatch(ProcessHandle::isAlive)) {
            PROCESS_CLEANUP_UNSAFE.set(true);
            throw new BackupSafeFailureException("資料庫備份子行程無法安全停止");
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    @FunctionalInterface
    interface ProcessStarter {
        Process start(ProcessBuilder builder) throws IOException;
    }
}
