package com.getjobs.application.resume;

import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.getjobs.application.resume.ResumeImportData.*;

/** Compare extracted text only. Never persist the export or return its contents to the caller. */
public record ResumeExportCheck(int pages, boolean readable, boolean headerMatches,
                                boolean complete, Map<String, String> sections) {
    private static final Set<String> CONTACTS = Set.of("fullName", "phone", "email");
    private static final List<String> ORDER = List.of("target", "summary", "skills", "experience", "evidence", "education");
    private static final List<String> REQUIRED = List.of("experience", "evidence", "education");
    private static final Map<String, String> HEADINGS = Map.of("求职方向", "target", "个人简介", "summary", "技能", "skills",
            "工作经历", "experience", "项目经历", "evidence", "教育经历", "education");
    private static final Pattern LAYOUT = Pattern.compile("(?U)\\s+");

    static ResumeExportCheck compare(Map<String, String> fields, List<String> included, Recognition document) {
        if (included.size() > CONTACTS.size() || !CONTACTS.containsAll(included)
                || !fields.keySet().containsAll(included) || included.stream().distinct().count() != included.size()) {
            throw problem(HttpStatus.BAD_REQUEST, "请重新核对所选的个人信息字段。");
        }
        var status = new LinkedHashMap<String, String>();
        int count = document.pages().size();
        if (count == 0 || document.warnings().contains("TEXT_TRUNCATED")
                || document.pages().stream().anyMatch(page -> !"pdf-text".equals(page.method()) || page.text().isBlank())) {
            REQUIRED.forEach(key -> status.put(key, "unreadable"));
            return new ResumeExportCheck(count, false, false, false, status);
        }

        var sections = new LinkedHashMap<String, StringBuilder>();
        var header = new StringBuilder();
        var current = header;
        var order = new ArrayList<String>();
        for (Page page : document.pages()) {
            for (String line : page.text().lines().toList()) {
                String field = HEADINGS.get(canonical(line));
                if (field != null) {
                    order.add(field);
                    current = sections.computeIfAbsent(field, key -> new StringBuilder());
                } else {
                    current.append(line).append('\n');
                }
            }
        }
        String expected = included.contains("fullName") ? fields.get("fullName") : "个人简历";
        if (included.contains("phone")) expected += "\n联系电话：" + fields.get("phone");
        if (included.contains("email")) expected += "\n邮箱：" + fields.get("email");
        boolean headerMatches = canonical(expected).equals(canonical(header));
        boolean complete = headerMatches && order.equals(ORDER.stream().filter(fields::containsKey).toList());
        for (String key : ORDER) {
            String value = fields.get(key);
            var found = sections.get(key);
            if (value == null && found == null && !REQUIRED.contains(key)) continue;
            String state = value == null ? "unrecorded" : found == null ? "missing"
                    : canonical(value).equals(canonical(found)) && order.indexOf(key) == order.lastIndexOf(key) ? "matched" : "different";
            if (!"matched".equals(state)) complete = false;
            if (REQUIRED.contains(key)) status.put(key, state);
        }
        return new ResumeExportCheck(count, true, headerMatches, complete, Map.copyOf(status));
    }

    // PDF line wraps and CJK glyph spacing are presentation. Do not join separate numbers into a new quantity.
    private static String canonical(CharSequence value) {
        var spaces = LAYOUT.matcher(value);
        return spaces.replaceAll(match -> match.start() > 0 && match.end() < value.length()
                && Character.isDigit(value.charAt(match.start() - 1)) && Character.isDigit(value.charAt(match.end())) ? " " : "");
    }
}
