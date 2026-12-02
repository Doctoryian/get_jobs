package com.getjobs.application.resume;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.getjobs.application.resume.ResumeImportData.*;
import static java.util.Map.entry;

/** Rules yield candidates only; unlabeled header extraction requires unambiguous structural anchors. */
final class ResumeFieldRecognition {
    private static final Map<String, String> LABELS = Map.ofEntries(
            entry("姓名", "fullName"), entry("name", "fullName"),
            entry("手机", "phone"), entry("手机号", "phone"), entry("电话", "phone"),
            entry("联系电话", "phone"), entry("phone", "phone"), entry("mobile", "phone"), entry("tel", "phone"),
            entry("邮箱", "email"), entry("电子邮箱", "email"), entry("email", "email"), entry("e-mail", "email"),
            entry("目标方向", "target"), entry("求职意向", "target"), entry("求职目标", "target"),
            entry("目标岗位", "target"), entry("意向岗位", "target"), entry("期望职位", "target"),
            entry("期望岗位", "target"), entry("应聘岗位", "target"), entry("应聘职位", "target"),
            entry("target", "target"),
            entry("个人简介", "summary"), entry("个人概述", "summary"), entry("个人总结", "summary"),
            entry("个人优势", "summary"), entry("自我评价", "summary"), entry("自我介绍", "summary"),
            entry("职业概要", "summary"), entry("简介", "summary"), entry("summary", "summary"),
            entry("profile", "summary"),
            entry("技能", "skills"), entry("技术栈", "skills"), entry("专业技能", "skills"),
            entry("知识技能", "skills"), entry("技能清单", "skills"), entry("技能特长", "skills"),
            entry("个人技能", "skills"), entry("核心技能", "skills"), entry("skills", "skills"),
            entry("工作经历", "experience"), entry("工作经验", "experience"), entry("实习经历", "experience"),
            entry("职业经历", "experience"), entry("工作履历", "experience"), entry("experience", "experience"),
            entry("教育经历", "education"), entry("教育背景", "education"), entry("学历", "education"),
            entry("学历背景", "education"), entry("education", "education"),
            entry("项目证据", "evidence"), entry("项目经历", "evidence"), entry("项目经验", "evidence"),
            entry("代表项目", "evidence"), entry("核心项目", "evidence"), entry("projects", "evidence"));
    private static final Set<String> STOP_HEADINGS = Set.of(
            "其他信息", "其他", "附加信息", "荣誉奖项", "获奖经历", "获奖情况", "资格证书", "证书",
            "语言能力", "校园经历", "社团经历", "培训经历", "兴趣爱好", "个人作品", "发表论文", "致谢");
    private static final Set<String> MULTILINE = Set.of("summary", "skills", "experience", "education", "evidence");
    private static final Set<String> NON_NAME_WORDS = Set.of(
            "个人简历", "简历", "求职简历", "中文简历", "英文简历", "应聘简历", "基本资料", "基本信息",
            "联系方式", "个人信息", "个人简介", "个人概述", "简介", "男", "女", "未婚", "已婚",
            "本科", "硕士", "博士", "大专", "全日制", "在职", "离职", "中共党员", "共青团员", "群众");
    private static final Set<String> COMMON_CITIES = Set.of(
            "北京", "上海", "广州", "深圳", "杭州", "南京", "武汉", "成都", "重庆", "西安", "苏州",
            "天津", "长沙", "郑州", "青岛", "宁波", "厦门", "福州", "合肥", "济南", "大连", "沈阳",
            "哈尔滨", "长春", "昆明", "贵阳", "南宁", "海口", "太原", "石家庄", "南昌", "兰州",
            "乌鲁木齐", "拉萨", "银川", "西宁", "呼和浩特", "无锡", "佛山", "东莞", "珠海", "惠州",
            "中山", "常州", "南通", "温州", "嘉兴", "绍兴", "金华", "泉州", "烟台", "潍坊", "徐州",
            "扬州", "襄阳", "宜昌", "随州", "香港", "澳门", "台湾");
    private static final Pattern WIDE_GAP = Pattern.compile("\\h{3,}");
    private static final Pattern COLUMN_GAP = Pattern.compile("\\h{3,}|\\h+(?=(?:"
            + LABELS.keySet().stream().map(Pattern::quote).collect(Collectors.joining("|"))
            + ")\\h*[:：])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern LABEL = Pattern.compile("^([\\p{L}\\h-]{1,32})\\h*[:：]\\h*(.*)$");
    private static final Pattern SPACE_TARGET = Pattern.compile(
            "^(?:求职意向|意向岗位|期望职位|期望岗位|应聘岗位|应聘职位|目标岗位|目标方向)\\h+(.+)$");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9.!#$%&'*+/=?^_~-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE = Pattern.compile("[+\\d()\\h-]{6,32}");
    private static final Pattern MOBILE_FIND = Pattern.compile(
            "(?<!\\d)(?:\\+?86[\\h-]?)?(1[3-9]\\d{2}[\\h-]?\\d{4}[\\h-]?\\d{3})(?!\\d)");
    private static final Pattern HEADER_SPLIT = Pattern.compile("\\s*[|｜/·•]+\\s*");
    private static final Pattern CHINESE_NAME = Pattern.compile("^[\\p{IsHan}]{2,4}(?:·[\\p{IsHan}]{1,4})?$");
    private static final Pattern LATIN_NAME = Pattern.compile("^[A-Z][a-z]+(?: [A-Z][a-z]+){1,2}$");
    private static final Pattern JOB_STATUS = Pattern.compile(
            "(?:在职|离职|随时到岗|考虑机会|看机会|月内到岗|周内到岗|求职中|应届|暂不考虑)");
    private static final Pattern ROLE_KEYWORD = Pattern.compile(
            "(?:开发|工程师|架构师|经理|总监|专家|分析师|设计师|运营|测试|运维|实施|研发|产品|顾问|专员|主管|科学|算法)");
    private static final Pattern PERSONAL_SEGMENT = Pattern.compile(
            "^(?:男|女|未婚|已婚|保密|本科|硕士|博士|大专|专科|中专|高中|全日制|非全日制|统招|中共党员|党员|团员|群众|"
                    + "\\d{4}[-/.年]\\d{1,2}(?:[-/.月]\\d{1,2}日?)?|\\d{1,2}岁|\\d{1,2}\\+?年(?:经验|工作经验)?|"
                    + "\\d{1,2}(?:-\\d{1,2})?[kKwW万](?:·\\d{2}薪)?|面议|薪资面议|微信[:：]?\\S+|wx[:：]?\\S+)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LOCATION_SUFFIX = Pattern.compile("^[\\p{IsHan}]{2,8}[省市区县]$");

    private ResumeFieldRecognition() {}

    static Recognition suggest(List<Page> pages, List<String> initialWarnings) {
        Map<String, Suggestion> suggestions = new LinkedHashMap<>();
        Set<String> conflicts = new LinkedHashSet<>();
        Set<String> warnings = new LinkedHashSet<>(initialWarnings);
        List<String> headerLines = new ArrayList<>();
        Page headerPage = null;
        boolean collectingHeader = true;

        String currentField = null;
        Page contentPage = null;
        var buffer = new StringBuilder();
        Suggestion fallbackSkills = null;
        Page fallbackSkillsPage = null;

        for (Page page : pages) {
            if ("manual".equals(page.method())) {
                flush(suggestions, conflicts, warnings, contentPage, currentField, buffer);
                currentField = null;
                contentPage = null;
                collectingHeader = false;
                continue;
            }
            if (headerPage == null) {
                headerPage = page;
            } else {
                collectingHeader = false;
            }
            for (String raw : page.text().split("\n")) {
                String line = raw.strip();
                if (line.isEmpty()) {
                    if (currentField != null && !MULTILINE.contains(currentField)) {
                        flush(suggestions, conflicts, warnings, contentPage, currentField, buffer);
                        currentField = null;
                        contentPage = null;
                    }
                    continue;
                }
                String[] columns = COLUMN_GAP.split(line);
                if (columns.length > 1 && isMultiColumnLine(line, columns)) {
                    flush(suggestions, conflicts, warnings, contentPage, currentField, buffer);
                    currentField = null;
                    contentPage = null;
                    collectingHeader = false;
                    warnings.add("MULTI_COLUMN");
                    for (String column : columns) {
                        var match = LABEL.matcher(column.strip());
                        if (match.matches()) {
                            put(suggestions, conflicts, warnings, page, key(match.group(1)), match.group(2));
                        }
                    }
                    continue;
                }
                var match = LABEL.matcher(line);
                String heading = match.matches() ? key(match.group(1)) : key(line);
                if (heading != null) {
                    boolean inlineTechStack = match.matches()
                            && "技术栈".equals(normalizeHeading(match.group(1)))
                            && ("evidence".equals(currentField) || "experience".equals(currentField))
                            && !match.group(2).isBlank();
                    if (inlineTechStack) {
                        if (contentPage == null) contentPage = page;
                        appendLine(buffer, line);
                        if (fallbackSkills == null) {
                            fallbackSkills = new Suggestion(match.group(2).strip(), page.number(), page.method());
                            fallbackSkillsPage = page;
                        }
                        continue;
                    }
                    flush(suggestions, conflicts, warnings, contentPage, currentField, buffer);
                    currentField = heading;
                    contentPage = null;
                    if (MULTILINE.contains(heading)) {
                        collectingHeader = false;
                    }
                    if (match.matches()) {
                        String rest = match.group(2).strip();
                        if (!rest.isEmpty()) {
                            contentPage = page;
                            buffer.append(rest);
                        }
                    }
                } else if (!match.matches() && isStopHeading(line)) {
                    flush(suggestions, conflicts, warnings, contentPage, currentField, buffer);
                    currentField = null;
                    contentPage = null;
                    collectingHeader = false;
                } else if (currentField != null && MULTILINE.contains(currentField)) {
                    if (contentPage == null) contentPage = page;
                    appendLine(buffer, line);
                } else if (collectingHeader && page == headerPage && headerLines.size() < 12) {
                    headerLines.add(line);
                }
            }
        }
        flush(suggestions, conflicts, warnings, contentPage, currentField, buffer);

        if (headerPage != null && !headerLines.isEmpty()) {
            extractHeaderSuggestions(headerPage, headerLines, suggestions, conflicts, warnings);
        }
        if (!suggestions.containsKey("skills") && !conflicts.contains("skills")
                && fallbackSkills != null && fallbackSkillsPage != null) {
            put(suggestions, conflicts, warnings, fallbackSkillsPage, "skills", fallbackSkills.value());
        }
        if (!conflicts.isEmpty()) warnings.add("CONFLICTING_FIELDS");
        return new Recognition(List.copyOf(pages), Map.copyOf(suggestions), new ArrayList<>(warnings));
    }

    private static void extractHeaderSuggestions(Page page, List<String> headerLines,
                                                 Map<String, Suggestion> suggestions, Set<String> conflicts,
                                                 Set<String> warnings) {
        if (!suggestions.containsKey("email") && !conflicts.contains("email")) {
            Set<String> emails = new LinkedHashSet<>();
            for (String line : headerLines) {
                Matcher matcher = EMAIL.matcher(line);
                while (matcher.find()) {
                    emails.add(matcher.group().toLowerCase(Locale.ROOT));
                }
            }
            if (emails.size() == 1) {
                put(suggestions, conflicts, warnings, page, "email", emails.iterator().next());
            } else if (emails.size() > 1) {
                conflicts.add("email");
            }
        }

        if (!suggestions.containsKey("phone") && !conflicts.contains("phone")) {
            Map<String, String> phones = new LinkedHashMap<>();
            for (String line : headerLines) {
                Matcher matcher = MOBILE_FIND.matcher(line);
                while (matcher.find()) {
                    String raw = matcher.group(1).strip();
                    String digits = raw.replaceAll("\\D", "");
                    phones.putIfAbsent(digits, digits);
                }
            }
            if (phones.size() == 1) {
                put(suggestions, conflicts, warnings, page, "phone", phones.values().iterator().next());
            } else if (phones.size() > 1) {
                conflicts.add("phone");
            }
        }

        Set<String> knownLocations = new LinkedHashSet<>();
        for (String line : headerLines) {
            boolean hasContact = EMAIL.matcher(line).find() || MOBILE_FIND.matcher(line).find();
            if (!hasContact) continue;
            for (String seg : HEADER_SPLIT.split(line)) {
                String clean = seg.strip();
                if (clean.isEmpty() || EMAIL.matcher(clean).find() || MOBILE_FIND.matcher(clean).find()) continue;
                if (clean.matches("^[\\p{IsHan}]{2,6}$")
                        && !JOB_STATUS.matcher(clean).find()
                        && !ROLE_KEYWORD.matcher(clean).find()
                        && !PERSONAL_SEGMENT.matcher(clean).matches()) {
                    knownLocations.add(clean);
                }
            }
        }

        boolean hasContactAnchor = suggestions.containsKey("phone") || suggestions.containsKey("email");
        if (hasContactAnchor && !suggestions.containsKey("fullName") && !conflicts.contains("fullName")) {
            String detectedName = findHeaderName(headerLines, knownLocations);
            if (detectedName != null) {
                put(suggestions, conflicts, warnings, page, "fullName", detectedName);
            }
        }

        if (!suggestions.containsKey("target") && !conflicts.contains("target")) {
            String fullName = suggestions.containsKey("fullName") ? suggestions.get("fullName").value() : "";
            String detectedTarget = findHeaderTarget(headerLines, knownLocations, fullName);
            if (detectedTarget != null) {
                put(suggestions, conflicts, warnings, page, "target", detectedTarget);
            }
        }
    }

    private static String findHeaderName(List<String> headerLines, Set<String> knownLocations) {
        int limit = Math.min(headerLines.size(), 5);
        for (int i = 0; i < limit; i++) {
            String line = headerLines.get(i).strip();
            if (line.isEmpty() || EMAIL.matcher(line).find() || MOBILE_FIND.matcher(line).find()) continue;
            if (isCandidateName(line, knownLocations)) {
                return line;
            }
            String[] parts = HEADER_SPLIT.split(line);
            if (parts.length >= 2 && isCandidateName(parts[0].strip(), knownLocations)) {
                return parts[0].strip();
            }
        }
        return null;
    }

    private static boolean isCandidateName(String value, Set<String> knownLocations) {
        if (value.isEmpty() || value.length() > 32) return false;
        if (!(CHINESE_NAME.matcher(value).matches() || LATIN_NAME.matcher(value).matches())) return false;
        String normalized = normalizeHeading(value);
        return !LABELS.containsKey(normalized)
                && !STOP_HEADINGS.contains(normalized)
                && !NON_NAME_WORDS.contains(normalized)
                && !knownLocations.contains(value)
                && !COMMON_CITIES.contains(value)
                && !LOCATION_SUFFIX.matcher(value).matches()
                && !JOB_STATUS.matcher(value).find()
                && !ROLE_KEYWORD.matcher(value).find();
    }

    private static String findHeaderTarget(List<String> headerLines, Set<String> knownLocations, String fullName) {
        for (String line : headerLines) {
            Matcher spaceTarget = SPACE_TARGET.matcher(line);
            if (spaceTarget.matches()) {
                String candidate = spaceTarget.group(1).strip();
                if (!candidate.isEmpty()) return candidate;
            }
        }
        for (String line : headerLines) {
            if (!JOB_STATUS.matcher(line).find()) continue;
            String[] parts = HEADER_SPLIT.split(line);
            if (parts.length < 2) continue;
            List<String> remaining = new ArrayList<>();
            for (String part : parts) {
                String seg = part.strip();
                if (seg.isEmpty() || seg.equals(fullName)) continue;
                if (JOB_STATUS.matcher(seg).find()) continue;
                if (EMAIL.matcher(seg).find() || MOBILE_FIND.matcher(seg).find()) continue;
                if (PERSONAL_SEGMENT.matcher(seg).matches()) continue;
                if (knownLocations.contains(seg) || COMMON_CITIES.contains(seg) || LOCATION_SUFFIX.matcher(seg).matches()) {
                    continue;
                }
                remaining.add(seg);
            }
            if (remaining.size() == 1 && remaining.get(0).length() >= 2 && remaining.get(0).length() <= 40) {
                return remaining.get(0);
            }
        }
        Set<String> roleCandidates = new LinkedHashSet<>();
        for (String line : headerLines) {
            String[] parts = HEADER_SPLIT.split(line);
            if (parts.length < 2) continue;
            for (String part : parts) {
                String seg = part.strip();
                if (seg.isEmpty() || seg.equals(fullName) || seg.length() < 2 || seg.length() > 36) continue;
                if (EMAIL.matcher(seg).find() || MOBILE_FIND.matcher(seg).find()
                        || PERSONAL_SEGMENT.matcher(seg).matches() || JOB_STATUS.matcher(seg).find()
                        || knownLocations.contains(seg) || COMMON_CITIES.contains(seg)) {
                    continue;
                }
                if (ROLE_KEYWORD.matcher(seg).find()) {
                    roleCandidates.add(seg);
                }
            }
        }
        return roleCandidates.size() == 1 ? roleCandidates.iterator().next() : null;
    }

    private static boolean isMultiColumnLine(String line, String[] columns) {
        int knownLabels = 0;
        for (String column : columns) {
            var match = LABEL.matcher(column.strip());
            if (match.matches() && key(match.group(1)) != null) {
                knownLabels++;
            }
        }
        return knownLabels >= 2 || (WIDE_GAP.matcher(line).find() && knownLabels >= 1);
    }

    private static void appendLine(StringBuilder buffer, String line) {
        if (!buffer.isEmpty()) {
            buffer.append('\n');
        }
        buffer.append(line);
    }

    private static void flush(Map<String, Suggestion> suggestions, Set<String> conflicts, Set<String> warnings,
                              Page page, String key, StringBuilder buffer) {
        if (page != null && key != null && !buffer.isEmpty()) {
            put(suggestions, conflicts, warnings, page, key, buffer.toString());
        }
        buffer.setLength(0);
    }

    private static String normalizeHeading(String label) {
        return label.replaceAll("\\h+", "").toLowerCase(Locale.ROOT);
    }

    private static String key(String label) {
        return LABELS.get(normalizeHeading(label));
    }

    private static boolean isStopHeading(String line) {
        return STOP_HEADINGS.contains(normalizeHeading(line));
    }

    private static void put(Map<String, Suggestion> out, Set<String> conflicts, Set<String> warnings,
                            Page page, String key, String raw) {
        String value = raw.strip();
        if ("ocr".equals(page.method())) {
            value = value.replaceAll("(?<=\\p{IsHan})\\h+(?=\\p{IsHan})", "");
        }
        if (key == null || value.isEmpty() || conflicts.contains(key)) return;
        int limit = FIELD_LIMITS.get(key);
        if (value.length() > limit) {
            warnings.add("REVIEW_FIELDS");
            if (!MULTILINE.contains(key)) {
                return;
            }
            value = clipValue(value, limit);
            if (value.isEmpty()) return;
        }
        if (("phone".equals(key) && !PHONE.matcher(value).matches())
                || ("email".equals(key) && !EMAIL.matcher(value).matches())) {
            warnings.add("REVIEW_FIELDS");
            return;
        }
        Suggestion previous = out.putIfAbsent(key, new Suggestion(value, page.number(), page.method()));
        if (previous != null && !previous.value().equals(value)) {
            conflicts.add(key);
            out.remove(key);
        }
    }

    private static String clipValue(String value, int limit) {
        String head = value.substring(0, Character.isHighSurrogate(value.charAt(limit - 1)) ? limit - 1 : limit);
        int cut = Math.max(head.lastIndexOf('\n'), Math.max(head.lastIndexOf('。'), head.lastIndexOf('；')));
        if (cut >= limit / 2) {
            return head.substring(0, cut + 1).strip();
        }
        return head.strip();
    }
}
