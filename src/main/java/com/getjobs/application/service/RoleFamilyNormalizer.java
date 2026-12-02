package com.getjobs.application.service;

import java.text.Normalizer;
import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 公司名称与岗位类型族归一化工具：
 * 用于「同公司同类型岗位被拒后，自动跳过该公司同类岗位的其他 HR / 其他渠道记录」，
 * 避免重复投递与无效跟踪，同时不误伤同一公司的完全不同方向岗位。
 */
public final class RoleFamilyNormalizer {

    public static final String SEPARATOR = "::";

    private static final Set<String> UNSPECIFIED = Set.of(
            "", "-", "--", "未知", "待确认", "未注明", "不限"
    );

    private static final Pattern BRACKETS = Pattern.compile("[（(\\[【][^）)\\]】]{0,40}[）)\\]】]");
    private static final Pattern SALARY_TOKEN = Pattern.compile("\\d+(?:\\.\\d+)?\\s*[-~～至]\\s*\\d+(?:\\.\\d+)?\\s*[kKwW万千](?:[·.]\\d+薪)?");
    private static final Pattern NOISE_TAGS = Pattern.compile(
            "(急招|急聘|高薪|双休|周末双休|五险一金|包吃住|直招|内推|远程|居家|外包|驻场|全职|兼职|接受应届|可实习)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern SENIORITY_PREFIX = Pattern.compile(
            "^(资深|高级|中级|初级|专家级?|首席|核心|实习|应届|校招|社招|senior|junior|sr\\.?|jr\\.?|lead)\\s*",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern GENERIC_SUFFIX = Pattern.compile(
            "(开发工程师|研发工程师|软件工程师|系统工程师|工程师|开发者|专员|岗位|职位|岗)$",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern TRAILING_ELLIPSIS = Pattern.compile("(?:\\.{2,}|…+)$");
    private static final Pattern WHITESPACE_AND_PUNCT = Pattern.compile("[\\s\\-_/|·•、,，.。!！?？:：;；]+");

    private RoleFamilyNormalizer() {}

    public static String normalizeCompany(String raw) {
        if (raw == null) return "";
        String s = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim();
        s = TRAILING_ELLIPSIS.matcher(s).replaceAll("").trim();
        s = s.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        return UNSPECIFIED.contains(s) ? "" : s;
    }

    /**
     * 将岗位标题归一化为稳定的「岗位类型族」，保守合并同方向不同职级/修饰词的标题，
     * 不把不同职能（如 Java后端 vs 产品经理）混为一谈。
     */
    public static String normalizeRoleFamily(String rawTitle) {
        if (rawTitle == null) return "";
        String s = Normalizer.normalize(rawTitle, Normalizer.Form.NFKC).trim();
        if (s.isEmpty() || UNSPECIFIED.contains(s.toLowerCase(Locale.ROOT))) return "";

        s = BRACKETS.matcher(s).replaceAll(" ");
        s = SALARY_TOKEN.matcher(s).replaceAll(" ");
        s = NOISE_TAGS.matcher(s).replaceAll(" ");
        s = s.trim();

        // 剥离重复出现的职级前缀（如“高级资深Java开发”）
        String prev;
        do {
            prev = s;
            s = SENIORITY_PREFIX.matcher(s).replaceFirst("").trim();
        } while (!s.equals(prev));

        String compact = WHITESPACE_AND_PUNCT.matcher(s).replaceAll("").toLowerCase(Locale.ROOT);
        if (compact.isEmpty() || UNSPECIFIED.contains(compact)) return "";

        // 常见研发/测试/产品/实施岗位族保守归类
        if (compact.contains("java") && (compact.contains("后端") || compact.contains("后台") || compact.contains("服务") || compact.contains("开发") || compact.contains("研发") || compact.equals("java"))) {
            return "java后端";
        }
        if ((compact.contains("golang") || compact.startsWith("go")) && (compact.contains("后端") || compact.contains("后台") || compact.contains("服务") || compact.contains("开发") || compact.contains("研发") || compact.equals("golang") || compact.equals("go"))) {
            return "go后端";
        }
        if (compact.contains("python") && (compact.contains("后端") || compact.contains("后台") || compact.contains("服务") || compact.contains("开发") || compact.contains("研发") || compact.equals("python"))) {
            return "python后端";
        }
        if (compact.contains("前端") || compact.contains("webfront") || compact.contains("frontend")) {
            return "前端开发";
        }
        if (compact.contains("测试开发") || compact.contains("测开")) {
            return "测试开发";
        }
        if (compact.contains("测试") || compact.equals("qa")) {
            return "软件测试";
        }
        if (compact.contains("运维") || compact.contains("devops") || compact.equals("sre")) {
            return "运维开发";
        }
        if (compact.contains("业务系统") && (compact.contains("开发") || compact.contains("实施"))) {
            return "业务系统开发";
        }
        if (compact.contains("实施") && (compact.contains("开发") || compact.contains("工程师") || compact.contains("顾问"))) {
            return "实施交付";
        }
        if (compact.contains("后端") || compact.contains("后台") || compact.contains("服务端")) {
            return "后端开发";
        }
        if (compact.contains("全栈")) {
            return "全栈开发";
        }
        if (compact.contains("大数据") || compact.contains("数据平台") || compact.contains("数据开发")) {
            return "数据开发";
        }
        if (compact.contains("数据分析")) {
            return "数据分析";
        }
        if (compact.contains("算法") || compact.contains("大模型") || compact.contains("llm") || compact.contains("nlp") || compact.contains("aigc")) {
            return "算法与ai";
        }
        if (compact.contains("产品经理") || compact.endsWith("产品")) {
            return "产品经理";
        }
        if (compact.contains("android") || compact.contains("安卓")) {
            return "android开发";
        }
        if (compact.contains("ios")) {
            return "ios开发";
        }

        String stripped = GENERIC_SUFFIX.matcher(compact).replaceFirst("");
        return stripped.isEmpty() ? compact : stripped;
    }

    /**
     * 生成标准化的「公司::岗位类型族」规则键；任意一侧为空时返回空串。
     */
    public static String buildCompanyRoleKey(String company, String jobTitle) {
        String comp = normalizeCompany(company);
        String role = normalizeRoleFamily(jobTitle);
        if (comp.isEmpty() || role.isEmpty()) return "";
        return comp + SEPARATOR + role;
    }

    /**
     * 判断一条已保存的 company_role 规则是否命中指定岗位。
     */
    public static boolean matchesRule(String storedRule, String company, String jobTitle) {
        if (storedRule == null || storedRule.isBlank()) return false;
        int sepIdx = storedRule.indexOf(SEPARATOR);
        if (sepIdx <= 0 || sepIdx + SEPARATOR.length() >= storedRule.length()) return false;

        String ruleCompany = normalizeCompany(storedRule.substring(0, sepIdx));
        String ruleRole = normalizeRoleFamily(storedRule.substring(sepIdx + SEPARATOR.length()));
        String targetCompany = normalizeCompany(company);
        String targetRole = normalizeRoleFamily(jobTitle);

        if (ruleCompany.isEmpty() || ruleRole.isEmpty() || targetCompany.isEmpty() || targetRole.isEmpty()) {
            return false;
        }
        if (!ruleRole.equals(targetRole)) {
            return false;
        }
        if (ruleCompany.equals(targetCompany)) {
            return true;
        }
        // 兼容聊天列表公司名被截断（至少 4 个字符前缀匹配），避免短词误伤
        if (ruleCompany.length() >= 4 && targetCompany.startsWith(ruleCompany)) {
            return true;
        }
        return targetCompany.length() >= 4 && ruleCompany.startsWith(targetCompany);
    }

    public static boolean matchesAny(Collection<String> rules, String company, String jobTitle) {
        if (rules == null || rules.isEmpty()) return false;
        for (String rule : rules) {
            if (matchesRule(rule, company, jobTitle)) {
                return true;
            }
        }
        return false;
    }
}
