package com.getjobs.application.resume;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.getjobs.application.resume.ResumeImportData.*;
import static org.junit.jupiter.api.Assertions.*;

class ResumeExportCheckTest {
    private static final Map<String, String> FIELDS = Map.of("experience", "任职 2 年。", "evidence", "处理 1,200 单，提升 12%。",
            "education", "示例理工学院。", "fullName", "合成姓名", "phone", "1234", "email", "mock@example.invalid");
    private static final String PDF = "个人简历\n工作经历\n任职 2 年。\n项目经历\n处理 1,200 单，提升 12%。\n教育经历\n示例理工学院。";

    private ResumeExportCheck check(String text) {
        return ResumeExportCheck.compare(FIELDS, List.of(), new Recognition(List.of(new Page(1, "pdf-text", text)), Map.of(), List.of()));
    }

    @Test void matchesOnlyTheExactExportIncludingTheSelectedContactHeader() {
        var match = check(PDF);
        assertTrue(match.complete());
        assertTrue(match.headerMatches());
        assertEquals(Map.of("experience", "matched", "evidence", "matched", "education", "matched"), match.sections());
        var selected = new Recognition(List.of(new Page(1, "pdf-text", PDF.replace("个人简历",
                "合成姓名\n联系电话：1234\n邮箱：mock@example.invalid").replace("任职", "任\n职"))), Map.of(), List.of());
        var result = ResumeExportCheck.compare(FIELDS, List.of("email", "fullName", "phone"), selected);
        assertTrue(result.complete());
        assertFalse(result.toString().contains("合成姓名"));
        assertFalse(result.toString().contains("example.invalid"));
        assertFalse(result.toString().contains("任职"));
        assertFalse(ResumeExportCheck.compare(FIELDS, List.of(), selected).headerMatches());
        assertThrows(Problem.class, () -> ResumeExportCheck.compare(FIELDS, List.of("evidence"), selected));
    }

    @Test void aDifferentUnitDigitOrMisplacedParagraphCannotPass() {
        for (String text : List.of(PDF.replace("年", "月"), PDF.replace("12%", "2%"), PDF.replace("12%", "1 2%"),
                PDF.replace("1,200", "1,200,000"), PDF.replace("任职", "未任职"), PDF.replace("项目经历", "工作经历"),
                PDF.replace("教育经历\n", ""), PDF + "\n额外内容")) {
            assertFalse(check(text).complete());
        }
        assertEquals("different", check(PDF.replace("年", "月")).sections().get("experience"));
        assertEquals("missing", check(PDF.substring(0, PDF.indexOf("教育经历"))).sections().get("education"));
        var missing = ResumeExportCheck.compare(Map.of("experience", "任职 2 年。"), List.of(),
                new Recognition(List.of(new Page(1, "pdf-text", "个人简历\n工作经历\n任职 2 年。")), Map.of(), List.of()));
        assertEquals("unrecorded", missing.sections().get("education"));
        assertFalse(missing.complete());
    }

    @Test void plainTextMaySpanPagesButOcrClippedOrBlankPagesAreNotProof() {
        var first = new Page(1, "pdf-text", PDF.substring(0, PDF.indexOf("示例")));
        var next = new Page(2, "pdf-text", "示例理工学院。");
        var pages = new Recognition(List.of(first, next), Map.of(), List.of());
        assertTrue(ResumeExportCheck.compare(FIELDS, List.of(), pages).complete());
        assertEquals(2, ResumeExportCheck.compare(FIELDS, List.of(), pages).pages());
        for (var risky : List.of(new Recognition(List.of(first, next), Map.of(), List.of("TEXT_TRUNCATED")),
                new Recognition(List.of(new Page(1, "ocr", PDF)), Map.of(), List.of()),
                new Recognition(List.of(new Page(1, "pdf-text", PDF), new Page(2, "manual", "")), Map.of(), List.of()))) {
            var result = ResumeExportCheck.compare(FIELDS, List.of(), risky);
            assertFalse(result.complete());
            assertFalse(result.readable());
            assertFalse(result.sections().containsValue("matched"));
        }
    }
}
