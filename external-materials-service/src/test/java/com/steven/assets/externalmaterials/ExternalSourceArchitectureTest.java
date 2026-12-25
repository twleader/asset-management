package com.steven.assets.externalmaterials;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

/** 內層套件只能依賴來源介面，不得引用 client 套件或自行對外連線（Task 703）。 */
class ExternalSourceArchitectureTest {
    private static final Path ROOT = Path.of("src/main/java/com/steven/assets/externalmaterials");
    private static final List<String> INNER = List.of("service", "controller", "config", "model");
    /** 先比對字串再比對註解，避免把網址的雙斜線當成註解。 */
    private static final Pattern LITERAL_OR_COMMENT = Pattern.compile(
            "(\"\"\".*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*')|/\\*.*?\\*/|//[^\\n]*", Pattern.DOTALL);
    private static final Pattern FORBIDDEN = Pattern.compile(
            "externalmaterials\\.client\\b|java\\.net\\.http\\b|\\bProcessBuilder\\b|\\bHttpURLConnection\\b");

    @Test
    void innerPackagesNeverReferenceSourceAdaptersOrOpenConnections() throws IOException {
        List<String> violations = new ArrayList<>();
        for (String name : INNER) {
            Path directory = ROOT.resolve(name);
            assertThat(directory).isDirectory();
            try (var files = Files.walk(directory)) {
                for (Path file : files.filter(path -> path.toString().endsWith(".java")).sorted().toList()) {
                    for (String found : violations(Files.readString(file))) {
                        violations.add(ROOT.relativize(file) + ": " + found);
                    }
                }
            }
        }
        assertThat(violations).isEmpty();
    }

    @Test
    void scannerCatchesImportsAndQualifiedNamesButIgnoresComments() {
        assertThat(violations("import com.steven.assets.externalmaterials.client.PriceFetchClient;")).hasSize(1);
        assertThat(violations("import com.steven.assets.externalmaterials.client.*;")).hasSize(1);
        assertThat(violations("private final com.steven.assets.externalmaterials\n .client.NewsRow row;")).hasSize(1);
        assertThat(violations("String u = \"https://x\"; java.net.http.HttpClient c; new ProcessBuilder(u);")).hasSize(2);
        assertThat(violations("java.net.HttpURLConnection c;")).hasSize(1);
        assertThat(violations("/* ProcessBuilder */ // java.net.http\nclass A { String s = \"//\"; }")).isEmpty();
    }

    private static List<String> violations(String source) {
        String code = LITERAL_OR_COMMENT.matcher(source).replaceAll(match ->
                match.group(1) == null ? " " : java.util.regex.Matcher.quoteReplacement(match.group(1)));
        return FORBIDDEN.matcher(code.replaceAll("\\s*\\.\\s*", ".")).results()
                .map(java.util.regex.MatchResult::group).distinct().toList();
    }
}
