package com.getjobs.application.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 架构与 SQL 安全守卫测试：
 * 1. 禁止 Controller / Service / Worker 层直接依赖 JDBC / DataSource / JdbcTemplate 或编写裸 SQL；
 * 2. 禁止 MyBatis Mapper 与 XML 中使用 ${...} 字符串插值，强制使用 #{} 参数绑定防止 SQL 注入。
 */
class SqlLayeringGuardTest {

    private static final Path JAVA_ROOT = Path.of("src/main/java/com/getjobs");
    private static final Path RESOURCES_ROOT = Path.of("src/main/resources");

    private static final Pattern FORBIDDEN_JDBC_IN_UPPER_LAYERS = Pattern.compile(
            "import\\s+(java\\.sql\\.|javax\\.sql\\.DataSource|org\\.springframework\\.jdbc\\.core\\.JdbcTemplate)"
                    + "|\\bgetConnection\\s*\\("
                    + "|\\bcreateStatement\\s*\\("
                    + "|\\bprepareStatement\\s*\\("
    );

    private static final Pattern RAW_SQL_LITERAL = Pattern.compile(
            "\"[^\"]*\\b(SELECT\\s+[^\"\\n]+\\s+FROM|INSERT\\s+(OR\\s+IGNORE\\s+)?INTO|UPDATE\\s+[a-zA-Z0-9_]+\\s+SET|DELETE\\s+FROM|CREATE\\s+TABLE|DROP\\s+TABLE|ALTER\\s+TABLE|PRAGMA\\s+)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern MYBATIS_UNSAFE_INTERPOLATION = Pattern.compile("\\$\\{[^}]+}");

    @Test
    void controllersServicesAndWorkersMustNotContainRawSqlOrJdbc() throws IOException {
        List<String> violations = new ArrayList<>();
        List<Path> guardedFiles = new ArrayList<>();

        collectJavaFiles(JAVA_ROOT.resolve("application/controller"), guardedFiles);
        collectJavaFiles(JAVA_ROOT.resolve("application/service"), guardedFiles);
        collectJavaFiles(JAVA_ROOT.resolve("worker"), guardedFiles);
        collectMatchingJavaFiles(JAVA_ROOT.resolve("application/history"), "Controller.java", guardedFiles);
        collectMatchingJavaFiles(JAVA_ROOT.resolve("application/resume"), "Controller.java", guardedFiles);
        collectMatchingJavaFiles(JAVA_ROOT.resolve("application/config"), "Controller.java", guardedFiles);

        for (Path file : guardedFiles) {
            String content = Files.readString(file, StandardCharsets.UTF_8);
            if (FORBIDDEN_JDBC_IN_UPPER_LAYERS.matcher(content).find()) {
                violations.add(file + " -> 禁止在 Controller/Service/Worker 中直接使用 JDBC/DataSource/JdbcTemplate");
            }
            if (RAW_SQL_LITERAL.matcher(content).find()) {
                violations.add(file + " -> 禁止在 Controller/Service/Worker 中直接编写 SQL 语句，请下沉至 Mapper/Repository");
            }
        }

        assertTrue(violations.isEmpty(), () -> "发现违反分层与 SQL 安全规范的代码:\n" + String.join("\n", violations));
    }

    @Test
    void mappersMustNotUseUnsafeDollarInterpolation() throws IOException {
        List<String> violations = new ArrayList<>();
        List<Path> mapperFiles = new ArrayList<>();
        collectJavaFiles(JAVA_ROOT.resolve("application/mapper"), mapperFiles);

        for (Path file : mapperFiles) {
            String content = Files.readString(file, StandardCharsets.UTF_8);
            if (MYBATIS_UNSAFE_INTERPOLATION.matcher(content).find()) {
                violations.add(file + " -> Mapper 禁止使用 ${...} 字符串插值，请改用 #{} 参数绑定");
            }
        }

        if (Files.isDirectory(RESOURCES_ROOT)) {
            try (Stream<Path> walk = Files.walk(RESOURCES_ROOT)) {
                walk.filter(p -> p.toString().endsWith(".xml") && p.toString().toLowerCase().contains("mapper"))
                        .forEach(xml -> {
                            try {
                                String content = Files.readString(xml, StandardCharsets.UTF_8);
                                if (MYBATIS_UNSAFE_INTERPOLATION.matcher(content).find()) {
                                    violations.add(xml + " -> Mapper XML 禁止使用 ${...} 字符串插值");
                                }
                            } catch (IOException e) {
                                violations.add(xml + " -> 读取失败: " + e.getMessage());
                            }
                        });
            }
        }

        assertTrue(violations.isEmpty(), () -> "发现存在 SQL 注入风险的 Mapper 插值:\n" + String.join("\n", violations));
    }

    private static void collectJavaFiles(Path dir, List<Path> target) throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(p -> p.toString().endsWith(".java")).forEach(target::add);
        }
    }

    private static void collectMatchingJavaFiles(Path dir, String suffix, List<Path> target) throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(p -> p.getFileName().toString().endsWith(suffix)).forEach(target::add);
        }
    }
}
