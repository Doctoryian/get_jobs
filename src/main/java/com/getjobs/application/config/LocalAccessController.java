package com.getjobs.application.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.regex.Pattern;

@RestController
@RequestMapping(LocalAccessConfiguration.SESSION_PATH)
public class LocalAccessController {
    private static final Pattern ACCESS_CODE = Pattern.compile("[!-~]{32,128}");
    private final byte[] expected;

    public LocalAccessController(@Value("${getjobs.local-access.code:}") String code) {
        expected = ACCESS_CODE.matcher(code).matches() ? code.getBytes(StandardCharsets.US_ASCII) : null;
    }

    @GetMapping
    public Map<String, Boolean> status(HttpServletRequest request) {
        return Map.of("configured", expected != null, "authorized", LocalAccessConfiguration.authorized(request));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Boolean>> authorize(@RequestBody CodeRequest body, HttpServletRequest request) {
        if (expected == null) {
            return ResponseEntity.status(503).body(Map.of("configured", false, "authorized", false));
        }
        String supplied = body.code();
        if (supplied == null || !ACCESS_CODE.matcher(supplied).matches()
                || !MessageDigest.isEqual(expected, supplied.getBytes(StandardCharsets.US_ASCII))) {
            return ResponseEntity.status(401).body(Map.of("configured", true, "authorized", false));
        }
        var previous = request.getSession(false);
        if (previous != null) {
            previous.invalidate();
        }
        request.getSession(true).setAttribute(LocalAccessConfiguration.SESSION_GRANT, true);
        return ResponseEntity.ok(Map.of("configured", true, "authorized", true));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Boolean>> invalidBody() {
        return ResponseEntity.badRequest().body(Map.of("configured", expected != null, "authorized", false));
    }

    public record CodeRequest(String code) {}
}
