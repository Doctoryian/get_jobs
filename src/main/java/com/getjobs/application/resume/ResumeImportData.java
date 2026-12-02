package com.getjobs.application.resume;

import org.springframework.http.HttpStatus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class ResumeImportData {
    private ResumeImportData() {}
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");

    static final Map<String, Integer> FIELD_LIMITS = Map.of(
            "fullName", 64, "phone", 64, "email", 160, "target", 120, "summary", 1200,
            "skills", 400, "experience", 3600, "education", 1000, "evidence", 3600);

    public record Source(String id, String name, String mediaType, int size, long createdAt) {}
    public record Page(int number, String method, String text) {}
    public record Suggestion(String value, int page, String method) {}
    public record Recognition(List<Page> pages, Map<String, Suggestion> suggestions, List<String> warnings) {}
    public record Version(String id, String label, Map<String, String> fields, long createdAt) {}
    public record Detail(Source source, Recognition recognition, Map<String, String> draft, List<Version> versions) {}
    public record Original(String mediaType, byte[] bytes) {}

    static String checkedId(String id) {
        if (id == null || !ID.matcher(id).matches()) throw problem(HttpStatus.BAD_REQUEST, "简历版本标识无效。");
        return id;
    }

    static Map<String, String> reviewFields(Map<String, String> input) {
        if (input == null || !FIELD_LIMITS.keySet().containsAll(input.keySet())) {
            throw problem(HttpStatus.BAD_REQUEST, "简历字段不完整或不受支持。");
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (var field : input.entrySet()) {
            String value = field.getValue();
            if (value == null || value.length() > FIELD_LIMITS.get(field.getKey())) {
                throw problem(HttpStatus.BAD_REQUEST, "有字段的内容超过允许长度。");
            }
            value = cleanText(value);
            if (!value.isBlank()) {
                values.put(field.getKey(), value);
            }
        }
        return Map.copyOf(values);
    }

    static String cleanText(String value) {
        return value.replace("\r\n", "\n").replace('\r', '\n')
                .replaceAll("[\\p{Cc}\\p{Cf}&&[^\\n\\t]]", "").strip();
    }

    static String versionLabel(String input) {
        String label = input == null ? "" : cleanText(input);
        if (label.isBlank() || label.length() > 64 || label.contains("\n") || label.contains("\t")) {
            throw problem(HttpStatus.BAD_REQUEST, "请填写 1–64 个字符的版本名称。");
        }
        return label;
    }

    static Problem problem(HttpStatus status, String message) {
        return new Problem(status, message);
    }

    public static final class Problem extends RuntimeException {
        private final HttpStatus status;

        Problem(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus status() {
            return status;
        }
    }
}
