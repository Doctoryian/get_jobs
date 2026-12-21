package com.getjobs.worker.common;

import com.getjobs.application.entity.JobMatchCandidateEntity.Condition;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 共用的文本证据只读取职位名、薪资、岗位原文；公司名称不是福利信息，模型只能提示待核实。 */
public final class JobConditions {
    private JobConditions() {}

    private record Rule(String key, Pattern yes, Pattern no) {
        Rule(String key, String yes, String no) {
            this(key, Pattern.compile(yes), Pattern.compile(no));
        }
    }

    private static final String HOUSING = "(?:住房)?公积金";
    private static final String FUND = HOUSING + "|[五六七]险[一二三]金";
    private static final String FULL = "(?:足额|全额|按实际工资|按实缴纳|按实缴存)";
    // 肯定式只允许明确的缴存连接词，不能用任意字符跨过“不”“非”或其他待遇项目。
    private static final String FULL_FUND = FULL + "\\s*(?:缴纳|缴存|缴|交|购买)?\\s*" + HOUSING
            + "|" + HOUSING + "\\s*(?:为|均|按|基数为?|缴存基数|缴纳基数)?\\s*" + FULL;
    private static final String PARTIAL_FUND = "公积金[^、，；;。!！\\r\\n|｜]{0,8}(?:(?:非|不|未|不是|并非|没有|无法)\\s*" + FULL
            + "|最低)|最低[^、，；;。!！\\r\\n|｜]{0,8}公积金";
    private static final String NO = "(?:不(?:是|提供|含|享受|享有|实行|包|缴纳|缴|发放|发|设|交|买|支持|允许|接受|安排|包含|执行|可|能)?|无|没有|未(?:提供|缴纳|设|缴|发放|交|安排|包含|实行)?|取消|非)\\s*";
    private static final Pattern UNCERTAIN = Pattern.compile(
            "可能|面议|待定|取决于|根据.{0,8}(?:绩效|业绩|情况)|非固定|视.{0,8}(?:而定|情况|业绩|表现)|不保证|不承诺|不一定|最高|有机会|可达|不固定|另议|据说|看业绩|看情况|待确认|[?？]|\\d+\\s*[-~至到]\\s*\\d+\\s*薪");
    private static final Pattern SPLIT = Pattern.compile(
            "[,，；;。!！\\r\\n|｜]+|[、\\s]+(?=\\d{0,2}\\p{IsHan}{1,16}\\s*[:：=＝])");
    private static final Pattern FIELD_SEPARATOR = Pattern.compile("(?<!\\d)[:：=＝]");
    private static final Pattern FIELD_NO = Pattern.compile(
            NO + "|否|暂无|不适用|无此项|自理|不发放|(?:零|0+(?:\\.0+)?)(?:元|天|日|分钟|小时|个月|薪|%)?(?:/[天日月年])?");
    private static final Pattern FIELD_YES = Pattern.compile("是|有|提供|享有|享受|包含|支持|允许|实行|安排|发放");
    private static final Pattern ZERO_VALUE = Pattern.compile(
            "(?<![\\d.-])(?:零|0+(?:\\.0+)?)\\s*(?:天|日|分钟|小时|个月(?:工资)?|元(?:/[天日月年])?)(?!\\s*[-~至到])");
    private static final Pattern PARTIAL_VALUE = Pattern.compile("不足额|非足额|最低(?:基数)?|不按(?:实际工资)?|不保证足额");
    private static final Pattern FULL_LABEL = Pattern.compile(
            "(?:足额|全额|按实际工资|按实缴纳|按实缴存)\\s*(?:缴纳|缴存|缴|交|购买)?\\s*(?:住房)?公积金"
                    + "|(?:住房)?公积金\\s*(?:足额|全额|按实际工资|按实缴纳|按实缴存)\\s*(?:缴纳|缴存|缴|交|购买)?");
    private static final Pattern STRONG_MONTH_LABEL = Pattern.compile("(?<!\\d)(?:1[4-9]|2[0-4])\\s*薪|十四薪");
    private static final Pattern CONTRIBUTION = Pattern.compile(
            "(?:入职(?:即|就|后)?|正常|按规定|依法|按最低基数|按实际工资|足额|全额|按实)?(?:缴纳|缴存|缴|交|购买|参保)");
    private static final Pattern FULL_VALUE = Pattern.compile(FULL + "(?:缴纳|缴存|缴|交)?");
    private static final Pattern QUANTITY = Pattern.compile(
            "(\\d{1,7}(?:\\.\\d{1,2})?)\\s*(天|日|分钟|小时|个月(?:工资)?|元(?:/[天日月年])?)");
    private static final Pattern METADATA = Pattern.compile(
            "^(?:行业|规模|城市|经验|学历|招聘者|联系人|招聘方|薪资|公司名称|公司|企业名称)\\s*[:：=＝]");
    private static final Pattern DUTIES = Pattern.compile(
            "负责|熟悉|经办|办理|申报|核算|代缴|代理|管理|对接|专员|顾问|政策|业务|客服|销售|服务商|产品经理|相关经验|从业经验|处理员工|维护员工");
    private static final Pattern NEGATED_LIST = Pattern.compile(
            "(?:不提供|未提供|不含|没有|不享受|不安排|取消|不交|不缴纳|不发放)[^但却]{1,30}[、和与及或/]\\s*$"
                    + "|无(?:年终奖|五险一金|公积金|社保|社会保险|工作餐|餐补|餐费|午休|年假)[^但却]{0,30}[、和与及或/]\\s*$");
    private static final List<Rule> RULES = List.of(
            new Rule("rest", "(?:周末)?双休|周六日休息|周末两天休息|周六周日休息", "大小周|单休|单双休|隔周双休|轮休|做六休一|周六(?:上班|出勤)"),
            new Rule("month13", "(?<![\\d.])(?:1[3-9]|2[0-4])\\s*薪|十三薪|十四薪", "(?<!\\d)12\\s*薪|十二薪"),
            new Rule("month14", "(?<![\\d.])(?:1[4-9]|2[0-4])\\s*薪|十四薪", "(?<!\\d)1[23]\\s*薪|十二薪|十三薪"),
            new Rule("bonus", "年终奖金?|年底奖金", "取消年终奖"),
            new Rule("lunch", "午休|午间休息", "中午不休息|午休(?:时间)?为?0(?:分钟|小时)"),
            new Rule("annual", "(?:带薪|有薪)?年假|带薪年休假", "年假(?:为|共)?0天"),
            new Rule("insurance", "[五六七]险|社会保险|社保", "社保自理|自行缴纳社保"),
            new Rule("fund", FUND, "公积金[^、，；;。!！\\r\\n|｜]{0,8}(?:不缴|不交|不提供|无|没有|未缴|自理)|仅(?:有|缴纳|买)?五险(?!一金)"),
            new Rule("fullFund", FULL_FUND, PARTIAL_FUND),
            new Rule("overtime", "(?:不加班|无需加班|无加班)(?!费|补贴)|准时下班", "偶尔加班|经常加班|接受加班|需要加班|强制加班|996|大小周"),
            new Rule("travel", "不出差|无需出差|无出差|不用出差", "偶尔出差|经常出差|接受出差|需要出差|能出差|频繁出差"),
            new Rule("direct", "非外包|不是外包|甲方直签|本公司直签|与本公司签订劳动合同", "外包项目|外包岗位|劳务派遣|外包驻场"),
            new Rule("remote", "(?:支持|可|全程|允许)?远程办公|居家办公|在家办公|混合办公", "全程坐班|必须到岗|仅限现场"),
            new Rule("meals", "包吃|包餐|餐补|工作餐|免费午餐", "餐费自理"),
            new Rule("medical", "补充医疗|商业医疗保险", "仅基本医疗")
    );
    public static final Set<String> KEYS = RULES.stream().map(Rule::key).collect(java.util.stream.Collectors.toUnmodifiableSet());
    private static final Pattern NEGATION = Pattern.compile(NO + "$");
    private static final Pattern NEGATED_SUFFIX = Pattern.compile("^\\s*(?:不提供|没有|取消|不发|不交|不缴|不含|不安排|自理|为零|为无)");

    static String withoutCompany(String text, String company) {
        if (text == null) return "";
        return company == null || company.isBlank() ? text : text.replace(company.strip(), " ");
    }

    public static Map<String, Condition> extract(String salary, String title, String company, String jd,
                                                 String source, String modelEvidence) {
        var conditions = new LinkedHashMap<String, Condition>();
        collect(conditions, salary, "SALARY");
        collect(conditions, withoutCompany(title, company), "TITLE");
        String description = withoutCompany(jd, company);
        // 51job 的旧卡片可能是整卡文本；标题已单独解析，不能再当成福利证明。
        if ("CARD".equals(source) && title != null && !title.isBlank()) description = description.replace(title, " ");
        collect(conditions, description, source == null ? "LEGACY" : source);
        if (modelEvidence != null && !modelEvidence.isBlank()) {
            for (Rule rule : RULES) {
                if (!conditions.containsKey(rule.key()) && rule.yes().matcher(modelEvidence).find()) {
                    conditions.put(rule.key(), new Condition("VERIFY", "AI", "仅在匹配说明中出现，待核实"));
                }
            }
        }
        requireConsistentBase(conditions, "fullFund", "fund");
        requireConsistentBase(conditions, "month14", "month13");
        return conditions;
    }

    private static void requireConsistentBase(Map<String, Condition> facts, String key, String base) {
        Condition other = facts.get(base);
        if (yes(facts, key) && other != null && !yes(facts, base)) {
            merge(facts, key, other.state(), other.source(), other.evidence());
        }
    }

    public static boolean yes(Map<String, Condition> facts, String key) {
        return facts.containsKey(key) && "YES".equals(facts.get(key).state());
    }

    private static void collect(Map<String, Condition> out, String text, String source) {
        if (text == null || text.isBlank()) return;
        for (String part : SPLIT.split(text)) {
            String clause = part.strip();
            if (clause.isEmpty() || METADATA.matcher(clause).find()) continue;
            // 公司主营业务、HR 经办事项与岗位福利不是一回事。只采用独立的待遇证据。
            if (DUTIES.matcher(clause).find() && !clause.startsWith("福利：") && !clause.startsWith("待遇：")) continue;
            String fieldRemainder = collectField(out, clause, source);
            if (fieldRemainder != null) {
                if (!fieldRemainder.isBlank()) collect(out, fieldRemainder, source);
                continue;
            }
            boolean uncertain = UNCERTAIN.matcher(clause).find();
            for (var rule : RULES) {
                var yes = rule.yes().matcher(clause);
                boolean positive = yes.find();
                var no = rule.no().matcher(clause);
                boolean opposite = no.find() && !NEGATION.matcher(clause.substring(0, no.start())).find();
                if (!positive && !opposite) continue;
                String before = positive ? clause.substring(0, yes.start()) : "";
                boolean negated = positive && (NEGATION.matcher(before).find() || NEGATED_LIST.matcher(before).find()
                        || NEGATED_SUFFIX.matcher(clause.substring(yes.end())).find());
                boolean zero = zeroValueFor(rule.key(), clause);
                String state = uncertain ? "VERIFY" : opposite || negated || zero ? "NO" : "YES";
                if ("month13".equals(rule.key()) && positive) {
                    var strong = STRONG_MONTH_LABEL.matcher(clause);
                    if (strong.find() && strong.start() == yes.start()
                            && !"YES".equals(state)) continue;
                }
                int start = Math.max(0, (positive ? yes.start() : no.start()) - 32);
                int end = Math.min(clause.length(), start + 88);
                String excerpt = (start > 0 ? "…" : "") + clause.substring(start, end) + (end < clause.length() ? "…" : "");
                merge(out, rule.key(), state, source, excerpt);
                if ("fullFund".equals(rule.key()) && "YES".equals(state)) {
                    merge(out, "fund", "YES", source, excerpt);
                }
            }
        }
    }

    private static boolean zeroValueFor(String key, String clause) {
        if (!ZERO_VALUE.matcher(clause).find()) return false;
        String marker = switch (key) {
            case "annual" -> "年假|年休";
            case "lunch" -> "午休|午间休息";
            case "bonus" -> "年终奖|年底奖金";
            case "meals" -> "餐补|工作餐|午餐";
            default -> null;
        };
        if (marker == null) return false;
        for (String segment : clause.split("[、,，；;]")) {
            if (Pattern.compile(marker).matcher(segment).find() && ZERO_VALUE.matcher(segment).find()) return true;
        }
        return false;
    }

    // 字段名仅标识要核实的条件，不表示已经提供。先跳过“福利：”“标签：”等外层标题。
    private static String collectField(Map<String, Condition> out, String clause, String source) {
        var separator = FIELD_SEPARATOR.matcher(clause);
        int start = 0;
        while (separator.find()) {
            String label = clause.substring(start, separator.start()).strip();
            start = separator.end();
            boolean found = false;
            for (var rule : RULES) {
                var key = rule.yes().matcher(label);
                if (!key.find()) continue;
                String targetKey = fieldKey(rule.key(), label);
                if (targetKey == null) continue;
                found = true;
                String rawValue = clause.substring(start).strip();
                int boundary = rawValue.indexOf('、');
                String value = boundary < 0 ? rawValue : rawValue.substring(0, boundary).strip();
                boolean ambiguous = NEGATION.matcher(label.substring(0, key.start())).find()
                        || rule.no().matcher(label).find() || UNCERTAIN.matcher(value).find();
                String state = ambiguous ? "VERIFY" : fieldState(targetKey, rule, value);
                String excerpt = clause.length() > 88 ? clause.substring(0, 88) + "…" : clause;
                merge(out, targetKey, state, source, excerpt);
                if ("fund".equals(targetKey) && "YES".equals(state)
                        && FULL_VALUE.matcher(value).matches()) {
                    merge(out, "fullFund", "YES", source, excerpt);
                } else if ("fund".equals(targetKey) && "YES".equals(state) && PARTIAL_VALUE.matcher(value).find()) {
                    merge(out, "fullFund", "NO", source, excerpt);
                } else if ("fullFund".equals(targetKey) && "YES".equals(state)) {
                    merge(out, "fund", "YES", source, excerpt);
                } else if ("month14".equals(targetKey) && "YES".equals(state)) {
                    merge(out, "month13", "YES", source, excerpt);
                }
            }
            if (found) {
                int boundary = clause.substring(start).indexOf('、');
                return boundary < 0 ? "" : clause.substring(start + boundary + 1).strip();
            }
        }
        return null;
    }

    private static String fieldKey(String key, String label) {
        if ("fund".equals(key) && FULL_LABEL.matcher(label).find()) return "fullFund";
        if ("month13".equals(key) && STRONG_MONTH_LABEL.matcher(label).find()) return "month14";
        if ("month14".equals(key) && !STRONG_MONTH_LABEL.matcher(label).find()) return null;
        return key;
    }

    private static String fieldState(String key, Rule rule, String value) {
        if (FIELD_NO.matcher(value).matches() || rule.no().matcher(value).matches()) return "NO";
        if ("fullFund".equals(key) && PARTIAL_VALUE.matcher(value).find()) return "NO";
        if (FIELD_YES.matcher(value).matches() || rule.yes().matcher(value).matches()) return "YES";
        if (("fund".equals(key) || "insurance".equals(key))
                && (CONTRIBUTION.matcher(value).matches() || FULL_VALUE.matcher(value).matches())) return "YES";
        if ("fund".equals(key) && PARTIAL_VALUE.matcher(value).find()
                && Pattern.compile("(?:缴纳|缴存|缴|交|购买)").matcher(value).find()) return "YES";
        var quantity = QUANTITY.matcher(value);
        if (!quantity.matches()) return "VERIFY";
        if (Double.parseDouble(quantity.group(1)) == 0) return "NO";
        String unit = quantity.group(2);
        boolean applies = switch (rule.key()) {
            case "annual" -> unit.equals("天") || unit.equals("日");
            case "lunch" -> unit.equals("分钟") || unit.equals("小时");
            case "bonus" -> unit.startsWith("个月") || unit.equals("元");
            case "meals" -> unit.startsWith("元");
            default -> false;
        };
        return applies ? "YES" : "VERIFY";
    }

    private static void merge(Map<String, Condition> out, String key, String state, String source, String excerpt) {
        var previous = out.get(key);
        if (previous == null) {
            out.put(key, new Condition(state, source, excerpt));
        } else if (!previous.state().equals(state) && !"CONFLICT".equals(previous.state())
                && !("VERIFY".equals(previous.state()) && "MIXED".equals(previous.source()))) {
            String merged = "VERIFY".equals(state) || "VERIFY".equals(previous.state()) ? "VERIFY" : "CONFLICT";
            out.put(key, new Condition(merged, "MIXED", previous.evidence() + " / " + excerpt));
        }
    }
}
