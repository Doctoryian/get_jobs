package com.getjobs.application.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.RequestPath;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Locale;

/** Enforces the same local access policy on both Tomcat connectors. */
@Configuration
public class LocalAccessConfiguration {
    static final String SESSION_PATH = "/api/local-access/session";
    static final String SESSION_GRANT = LocalAccessConfiguration.class.getName() + ".GRANT";
    private static final String DEV_ORIGIN = "http://127.0.0.1:6866";

    @Bean
    public FilterRegistrationBean<OncePerRequestFilter> localAccessFilter(
            @Value("${getjobs.local-access.dev-proxy-enabled:false}") boolean devProxyEnabled,
            @Value("${getjobs.preview.only:false}") boolean previewOnly) {
        var registration = new FilterRegistrationBean<OncePerRequestFilter>(new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                enforce(request, response, chain, devProxyEnabled, previewOnly);
            }
        });
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    static boolean authorized(HttpServletRequest request) {
        var session = request.getSession(false);
        return session != null && Boolean.TRUE.equals(session.getAttribute(SESSION_GRANT));
    }

    private static void enforce(HttpServletRequest request, HttpServletResponse response, FilterChain chain,
                                boolean devProxyEnabled, boolean previewOnly) throws ServletException, IOException {
        String policy = "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; "
                + "img-src 'self' data: blob:; font-src 'self' data:; connect-src 'self'; "
                + "frame-ancestors 'none'; object-src 'none'; base-uri 'none'; form-action 'self'";
        response.setHeader("Content-Security-Policy", policy);
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");

        String hostHeader = request.getHeader("Host");
        String host = hostHeader == null ? "" : hostHeader.toLowerCase(Locale.ROOT);
        if (!isLocalRequest(request, host)) {
            reject(response, 403, "仅允许本机访问");
            return;
        }

        var path = RequestPath.parse(request.getRequestURI(), request.getContextPath()).pathWithinApplication();
        String firstSegment = path.elements().stream()
                .filter(PathContainer.PathSegment.class::isInstance)
                .map(PathContainer.PathSegment.class::cast)
                .map(PathContainer.PathSegment::valueToMatch)
                .findFirst().orElse("");
        if (!"api".equals(firstSegment) && !"actuator".equals(firstSegment)) {
            chain.doFilter(request, response);
            return;
        }

        response.setHeader("Cache-Control", "no-store");
        String fetchSite = request.getHeader("Sec-Fetch-Site");
        String origin = request.getHeader("Origin");
        boolean safeMethod = "GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod());
        boolean approvedOrigin = ("http://" + host).equals(origin) || (devProxyEnabled && DEV_ORIGIN.equals(origin));
        if ("cross-site".equals(fetchSite) || "same-site".equals(fetchSite)
                || ((!safeMethod || origin != null) && !approvedOrigin)) {
            reject(response, 403, "请求来源不受信任");
            return;
        }

        boolean publicEndpoint = (safeMethod && "/api/health".equals(path.value()))
                || (SESSION_PATH.equals(path.value()) && (safeMethod || "POST".equals(request.getMethod())));
        if (!publicEndpoint && !authorized(request)) {
            reject(response, 401, "请先完成本地授权");
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean isLocalRequest(HttpServletRequest request, String host) {
        int port = request.getLocalPort();
        return "127.0.0.1".equals(request.getLocalAddr()) && "127.0.0.1".equals(request.getRemoteAddr())
                && (("127.0.0.1:" + port).equals(host) || ("localhost:" + port).equals(host)
                    || (port == 80 && ("127.0.0.1".equals(host) || "localhost".equals(host))));
    }

    private static void reject(HttpServletResponse response, int status, String message) throws IOException {
        response.setHeader("Cache-Control", "no-store");
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"success\":false,\"message\":\"" + message + "\"}");
    }
}
