package com.getjobs.application.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

@Configuration
public class StaticResourceConfiguration implements WebMvcConfigurer {
    private static final Pattern EXPORT_ROUTE = Pattern.compile("(?:[a-z0-9-]+/)*[a-z0-9-]+/?");
    private final String[] locations;
    private final boolean packagedOnly;

    public StaticResourceConfiguration(@Value("${getjobs.static.preview-export:false}") boolean previewExport,
                                       @Value("${getjobs.static.packaged-only:false}") boolean packagedOnly) {
        this.packagedOnly = packagedOnly;
        locations = packagedOnly ? new String[]{"classpath:/dist/"} : previewExport
                ? new String[]{"file:front/out/", "classpath:/dist/"}
                : new String[]{"file:src/main/resources/dist/", "file:src/main/resources/static/",
                "classpath:/dist/", "classpath:/static/"};
    }

    static boolean hasEntryPoint() {
        return Files.isRegularFile(Path.of("src/main/resources/dist/index.html"))
                || Files.isRegularFile(Path.of("src/main/resources/static/index.html"))
                || new ClassPathResource("dist/index.html").exists()
                || new ClassPathResource("static/index.html").exists();
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/**")
                .addResourceLocations(locations)
                .setCachePeriod(0)
                .resourceChain(false)
                .addResolver(new PathResourceResolver() {
                    @Override
                    protected Resource getResource(String path, Resource location) throws IOException {
                        if (path.equals("api") || path.startsWith("api/")
                                || path.equals("actuator") || path.startsWith("actuator/")) {
                            return null;
                        }
                        Resource requested = super.getResource(path, location);
                        if (requested != null || !EXPORT_ROUTE.matcher(path).matches()) {
                            return requested;
                        }
                        String route = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
                        Resource html = super.getResource(route + ".html", location);
                        if (html != null) {
                            return html;
                        }
                        Resource text = super.getResource(route + ".txt", location);
                        if (text != null || packagedOnly) {
                            return text;
                        }
                        return super.getResource("index.html", location);
                    }
                });
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController("/").setViewName("forward:/index.html");
    }
}
