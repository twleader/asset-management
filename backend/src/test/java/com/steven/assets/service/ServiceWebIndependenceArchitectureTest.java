package com.steven.assets.service;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/** service 套件不得依賴 Web 請求，請求身分一律經 security 套件的 CurrentRequestUser 取得。 */
class ServiceWebIndependenceArchitectureTest {

    private static final Path MAIN = Path.of("src/main/java/com/steven/assets");

    @Test
    void servicePackagesDoNotReferenceWebContextOrServlet() throws IOException {
        assertThat(sources(MAIN.resolve("service"), source ->
                source.contains("org.springframework.web.context") || source.contains("jakarta.servlet")))
                .isEmpty();
    }

    @Test
    void requestContextHolderIsUsedOnlyByRequestUserAndTenantFilter() throws IOException {
        assertThat(sources(MAIN, source -> source.contains("RequestContextHolder")))
                .containsExactlyInAnyOrder(
                        MAIN.resolve("security/CurrentRequestUser.java"),
                        MAIN.resolve("security/TenantFilterAspect.java"));
    }

    private static List<Path> sources(Path root, Predicate<String> matches) throws IOException {
        try (var files = Files.walk(root)) {
            List<Path> java = files.filter(path -> path.toString().endsWith(".java")).toList();
            assertThat(java).isNotEmpty();
            return java.stream().filter(path -> matches.test(read(path))).toList();
        }
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
