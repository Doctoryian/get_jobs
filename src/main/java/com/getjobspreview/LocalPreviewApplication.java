package com.getjobspreview;

import com.getjobs.application.config.LocalAccessConfiguration;
import com.getjobs.application.config.LocalAccessController;
import com.getjobs.application.config.StaticResourceConfiguration;
import com.getjobs.application.controller.AiConfigController;
import com.getjobs.application.controller.NotificationController;
import com.getjobs.application.history.LocalJobHistoryController;
import com.getjobs.application.history.LocalJobHistoryRepository;
import com.getjobs.application.resume.ResumeImportController;
import com.getjobs.application.resume.ResumeRevisionAdvice;
import com.getjobs.application.service.AiService;
import com.getjobs.application.service.AiProviderSettings;
import com.getjobs.application.service.NotificationService;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.MultipartAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.error.ErrorMvcAutoConfiguration;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.support.StandardServletEnvironment;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/** Separate application graph: no platform worker, driver, scheduler, AI, or notification beans. */
@Configuration(proxyBeanMethods = false)
@ComponentScan(basePackageClasses = ResumeImportController.class)
@Import({LocalAccessConfiguration.class, LocalAccessController.class, StaticResourceConfiguration.class,
        LocalPreviewRuns.class, LocalPreviewController.class, ResumeRevisionAdvice.class,
        LocalJobHistoryRepository.class, LocalJobHistoryController.class})
@ImportAutoConfiguration({ServletWebServerFactoryAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
        WebMvcAutoConfiguration.class, ErrorMvcAutoConfiguration.class, MultipartAutoConfiguration.class,
        JacksonAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class, PropertyPlaceholderAutoConfiguration.class})
public class LocalPreviewApplication {
    public static void launch() {
        var zone = ZoneId.of(env("GETJOBS_PREVIEW_TIME_ZONE", ZoneId.systemDefault().getId()));
        int port = Integer.parseInt(env("GETJOBS_PREVIEW_PORT", "9527"));
        var context = open(Path.of(env("GETJOBS_PREVIEW_DB", "db/getjobs.db")), port,
                env("GETJOBS_LOCAL_ACCESS_CODE", ""), zone);
        System.out.println("Get Jobs 本机试跑：http://127.0.0.1:" + context.getWebServer().getPort() + "/run-preview");
    }

    static ServletWebServerApplicationContext open(Path database, int port, String accessCode, ZoneId zone) {
        return open(database, port, accessCode, zone, false, null);
    }

    static ServletWebServerApplicationContext openPackaged(Path database, int port, String accessCode, ZoneId zone) {
        return openPackaged(database, port, accessCode, zone, null);
    }

    static ServletWebServerApplicationContext openPackaged(Path database, int port, String accessCode, ZoneId zone,
                                                           DesktopUpdateService desktop) {
        return open(database, port, accessCode, zone, true, desktop);
    }

    private static ServletWebServerApplicationContext open(Path database, int port, String accessCode, ZoneId zone,
                                                           boolean packagedOnly, DesktopUpdateService desktop) {
        var app = new SpringApplication(LocalPreviewApplication.class);
        if (desktop != null) {
            app.addPrimarySources(List.of(
                    DesktopSettingsController.class,
                    DesktopHealthController.class,
                    DesktopConfigRepository.class,
                    AiService.class,
                    AiProviderSettings.class,
                    NotificationService.class,
                    AiConfigController.class,
                    NotificationController.class
            ));
            app.addInitializers(context -> context.getBeanFactory().registerSingleton("desktopUpdateService", desktop));
        }
        var environment = new StandardServletEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("previewOnly", Map.ofEntries(
                Map.entry("spring.config.location", "optional:classpath:/getjobs-preview.properties"),
                Map.entry("server.address", "127.0.0.1"), Map.entry("server.port", port),
                Map.entry("server.forward-headers-strategy", "none"),
                Map.entry("server.servlet.session.tracking-modes", "cookie"),
                Map.entry("server.servlet.session.cookie.name", "GETJOBSPREVIEWSESSION"),
                Map.entry("server.servlet.session.cookie.path", "/api"),
                Map.entry("server.servlet.session.cookie.http-only", true),
                Map.entry("server.servlet.session.cookie.same-site", "strict"),
                Map.entry("spring.servlet.multipart.max-file-size", "8MB"),
                Map.entry("spring.servlet.multipart.max-request-size", "9MB"),
                Map.entry("getjobs.local-access.code", accessCode),
                Map.entry("getjobs.local-access.dev-proxy-enabled", false),
                Map.entry("getjobs.static.preview-export", true),
                Map.entry("getjobs.static.packaged-only", packagedOnly),
                Map.entry("getjobs.preview.only", true),
                Map.entry("getjobs.preview.database", database.toAbsolutePath().normalize().toString()),
                Map.entry("getjobs.preview.zone", zone.getId()))));
        app.setBannerMode(Banner.Mode.OFF);
        app.setLogStartupInfo(false);
        app.setEnvironment(environment);
        return (ServletWebServerApplicationContext) app.run();
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Bean(destroyMethod = "close")
    DatabaseLock previewDatabaseLock(Environment env) throws IOException {
        return new DatabaseLock(Path.of(env.getRequiredProperty("getjobs.preview.database")));
    }

    @Bean
    DataSource dataSource(DatabaseLock database) {
        var config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        config.setBusyTimeout(2500);
        var source = new SQLiteDataSource(config);
        source.setUrl("jdbc:sqlite:" + database.path);
        return source;
    }

    @Bean
    JdbcTemplate jdbcTemplate(DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean
    TransactionTemplate previewTransactions(DataSource dataSource) {
        return new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @Bean
    Clock previewClock(Environment env) {
        return Clock.system(ZoneId.of(env.getRequiredProperty("getjobs.preview.zone")));
    }

    private static final class DatabaseLock implements AutoCloseable {
        private final Path path;
        private final FileChannel channel;
        private final FileLock lock;

        DatabaseLock(Path requested) throws IOException {
            if (requested.getFileName() == null || requested.toString().startsWith("\\\\")) {
                throw new IOException("试跑需要本机数据库文件。");
            }
            Files.createDirectories(requested.getParent());
            path = requested.getParent().toRealPath().resolve(requested.getFileName());
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("试跑数据库不是普通本机文件。");
            }
            channel = FileChannel.open(path.resolveSibling(path.getFileName() + ".preview.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            try {
                lock = channel.tryLock();
                if (lock == null) throw new IOException("这个数据库已有一个本机试跑实例。");
            } catch (OverlappingFileLockException e) {
                channel.close();
                throw new IOException("这个数据库已有一个本机试跑实例。", e);
            } catch (IOException e) {
                channel.close();
                throw e;
            }
        }

        @Override
        public void close() throws IOException {
            try {
                lock.close();
            } finally {
                channel.close();
            }
        }
    }
}
