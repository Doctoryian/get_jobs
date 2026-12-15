package com.getjobs.application.resume;

import com.getjobs.application.resume.ResumeImportData.Version;
import com.getjobs.application.resume.ResumeImportStore.VersionReference;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

import static com.getjobs.application.resume.ResumeImportData.checkedId;
import static com.getjobs.application.resume.ResumeImportData.cleanText;
import static com.getjobs.application.resume.ResumeImportData.problem;
import static com.getjobs.application.resume.ResumeImportData.versionLabel;

/** Local wording comparison. Proposed changes can reorder existing text, never add qualifications. */
public final class ResumeRevisionAdvice {
    private static final int MAX_REQUIREMENTS = 4000;
    private static final int MAX_COMPARISONS = 12;
    private static final Pattern CLAUSES = Pattern.compile("[\n。；;、，,]+");
    private static final Pattern LIST_BOUNDARY = Pattern.compile("[ \t]*[、，,；;\n]+[ \t]*");
    private static final Pattern PARAGRAPH = Pattern.compile("\n(?:[ \t]*\n)+");
    // A list boundary can be inside a quantity or governed by an earlier negation.
    private static final Pattern AMBIGUOUS_LIST = Pattern.compile(
            "(?iu)\\p{Nd}\\s*[,，]\\s*\\p{Nd}|未|没有|不具备|不熟悉|不会|无|不含|不包括|排除|\\b(?:no|not|without|never)\\b");
    private static final Pattern TERM = Pattern.compile("[A-Za-z][A-Za-z0-9_+#./-]{1,30}");
    private static final Pattern NEGATION = Pattern.compile(
            "(?iu)(?:从未|没有|未曾|尚未|未取得|未通过|未使用|未参与|未接触|未掌握|不具备|不熟悉|不要求|不会|\\b(?:not|no|without)\\b)[^。；\n，,;.]{0,18}$|(?:^|\\s)(?:无|未)\\s*$");
    private static final Set<String> COMMON = Set.of("and", "or", "with", "in", "for", "of", "the", "required",
            "preferred", "experience", "skilled", "skills", "years", "year", "knowledge", "must", "minimum");
    private static final String WORD = "[A-Za-z0-9_+#]";
    private static final List<String> FIELDS = List.of("evidence", "experience", "skills", "summary", "education");
    private final ResumeImportStore resumes;

    public ResumeRevisionAdvice(ResumeImportStore resumes) {
        this.resumes = resumes;
    }

    public Preview preview(Input input) {
        var proposal = compare(input);
        return new Preview("SIMULATION", UUID.randomUUID().toString(), proposal.comparisons(), proposal.changes(),
                proposal.omitted());
    }

    public Saved save(Selection selection) {
        if (selection == null || !selection.confirmed() || selection.changes() == null
                || selection.changes().isEmpty() || selection.changes().size() > 2) {
            throw problem(HttpStatus.BAD_REQUEST, "请勾选要采用的调整，并确认另存新版。");
        }
        String id = checkedId(selection.saveId());
        String label = versionLabel(selection.label());
        var plan = compare(selection.input());
        if (id.equals(plan.base().id())) throw problem(HttpStatus.BAD_REQUEST, "不能覆盖原简历版本。");
        var fields = new LinkedHashMap<>(plan.base().fields());
        var chosen = new LinkedHashSet<String>();
        for (Change selectionItem : selection.changes()) {
            if (selectionItem == null || !plan.changes().contains(selectionItem) || !chosen.add(selectionItem.field())) {
                throw problem(HttpStatus.UNPROCESSABLE_ENTITY, "选中的内容与本机重新核对的建议不一致，请重新预览。");
            }
            fields.put(selectionItem.field(), selectionItem.after());
        }
        var version = resumes.appendVersion(selection.input().sourceId(), id, label, fields);
        return new Saved("SIMULATION", new VersionReference(selection.input().sourceId(),
                version.id(), version.label(), version.createdAt()));
    }

    private Proposal compare(Input input) {
        if (input == null || input.requirements() == null || input.requirements().length() > MAX_REQUIREMENTS) {
            throw problem(HttpStatus.BAD_REQUEST, "请输入不超过 4,000 个字符的岗位要求。");
        }
        var base = resumes.confirmedSnapshot(checkedId(input.sourceId()), checkedId(input.versionId()))
                .orElseThrow(() -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "请选用该简历原件下已确认的版本。"));
        var unique = new LinkedHashSet<String>();
        for (String part : CLAUSES.split(cleanText(input.requirements()))) {
            String requirement = part.strip().replaceFirst("^(?:[•·-]|\\d{1,2}[.)）])\\s*", "");
            if (!requirement.isBlank() && requirement.codePoints().anyMatch(Character::isLetter)) unique.add(requirement);
        }
        if (unique.isEmpty()) throw problem(HttpStatus.BAD_REQUEST, "请填写可核对的岗位要求，建议每行一条。");
        var skills = base.fields().getOrDefault("skills", "");
        boolean safeSkills = !AMBIGUOUS_LIST.matcher(skills).find();
        var skillTerms = List.of(LIST_BOUNDARY.split(safeSkills ? skills : "")).stream().map(String::strip)
                .filter(word -> word.length() >= 2 && word.length() <= 48 && !NEGATION.matcher(word).find())
                .limit(24).toList();
        var priority = new LinkedHashSet<String>();
        var comparisons = new ArrayList<Comparison>();
        for (String requirement : unique.stream().limit(MAX_COMPARISONS).toList()) {
            var terms = new LinkedHashSet<String>();
            for (String skill : skillTerms) {
                if (firstMention(requirement, literal(skill)) != null) terms.add(skill);
            }
            var tokens = TERM.matcher(requirement);
            while (terms.size() < 8 && tokens.find()) {
                String token = tokens.group();
                if (!COMMON.contains(token.toLowerCase(Locale.ROOT)) && firstMention(requirement, literal(token)) != null) {
                    terms.add(token);
                }
            }
            if (requirement.length() <= 64 && !NEGATION.matcher(requirement).find()) terms.add(requirement);
            priority.addAll(terms);
            var needles = terms.stream().map(ResumeRevisionAdvice::literal).toList();
            comparisons.add(new Comparison(requirement, related(base.fields(), needles)));
        }
        var lead = priority.stream().map(ResumeRevisionAdvice::literal).toList();
        var changes = new ArrayList<Change>();
        if (safeSkills) {
            addChange(changes, "skills", skills, LIST_BOUNDARY, item -> lead.stream()
                    .anyMatch(pattern -> pattern.matcher(item.strip()).matches() && !NEGATION.matcher(item).find()));
        }
        addChange(changes, "evidence", base.fields().getOrDefault("evidence", ""), PARAGRAPH,
                item -> lead.stream().anyMatch(pattern -> firstMention(item, pattern) != null));
        return new Proposal(base, comparisons, changes, unique.size() - comparisons.size());
    }

    private static List<Clue> related(Map<String, String> fields, List<Pattern> terms) {
        var clues = new ArrayList<Clue>();
        for (String field : FIELDS) {
            MatchResult match = null;
            String text = fields.getOrDefault(field, "");
            if ("skills".equals(field) && AMBIGUOUS_LIST.matcher(text).find()) continue;
            for (Pattern term : terms) {
                match = firstMention(text, term);
                if (match != null) break;
            }
            if (match != null) clues.add(new Clue(field, excerpt(text, match.start(), match.end())));
            if (clues.size() == 2) break;
        }
        return clues;
    }

    private static Pattern literal(String term) {
        String left = term.substring(0, 1).matches(WORD) ? "(?<!" + WORD + ")" : "";
        String right = term.substring(term.length() - 1).matches(WORD) ? "(?!" + WORD + ")" : "";
        return Pattern.compile(left + Pattern.quote(term) + right, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static MatchResult firstMention(String text, Pattern term) {
        var candidates = term.matcher(text);
        while (candidates.find()) {
            String preceding = text.substring(Math.max(0, candidates.start() - 24), candidates.start());
            if (!NEGATION.matcher(preceding).find()) return candidates.toMatchResult();
        }
        return null;
    }

    private static String excerpt(String text, int matchStart, int matchEnd) {
        int from = Math.max(0, matchStart - 46);
        int to = Math.min(text.length(), matchEnd + 100);
        if (from > 0 && Character.isLowSurrogate(text.charAt(from))) from--;
        if (to < text.length() && Character.isLowSurrogate(text.charAt(to))) to--;
        return (from > 0 ? "…" : "") + text.substring(from, to) + (to < text.length() ? "…" : "");
    }

    private static void addChange(List<Change> result, String field, String original, Pattern split,
                                  Predicate<String> priority) {
        var matcher = split.matcher(original);
        var items = new ArrayList<String>();
        var separators = new ArrayList<String>();
        int previous = 0;
        while (matcher.find() && separators.size() < 24) {
            items.add(original.substring(previous, matcher.start()));
            separators.add(matcher.group());
            previous = matcher.end();
        }
        items.add(original.substring(previous));
        if (separators.isEmpty() || separators.size() == 24 || items.stream().anyMatch(String::isBlank)) return;
        var first = new ArrayList<String>();
        var rest = new ArrayList<String>();
        for (String item : items) (priority.test(item) ? first : rest).add(item);
        first.addAll(rest);
        if (first.equals(items)) return;
        var reordered = new StringBuilder(first.getFirst());
        for (int i = 0; i < separators.size(); i++) reordered.append(separators.get(i)).append(first.get(i + 1));
        result.add(new Change(field, original, reordered.toString()));
    }

    public record Input(String sourceId, String versionId, String requirements) {}
    public record Selection(Input input, String saveId, String label, boolean confirmed, List<Change> changes) {}
    public record Clue(String field, String excerpt) {}
    public record Comparison(String requirement, List<Clue> evidence) {}
    public record Change(String field, String before, String after) {}
    public record Preview(String mode, String saveId, List<Comparison> comparisons, List<Change> changes, int omitted) {}
    public record Saved(String mode, VersionReference version) {}
    private record Proposal(Version base, List<Comparison> comparisons, List<Change> changes, int omitted) {}
}
