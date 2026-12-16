package com.getjobs.application.service;

import com.getjobs.application.entity.CompanyDossierEntity;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CompanyDossierServiceTest {

    @Test
    void lowRiskDirectCompanyScoresLowAndProvidesRoutineChecklist() {
        CompanyDossierEntity dossier = new CompanyDossierEntity();
        dossier.setInsuredCount("260人");
        dossier.setOperatingStatus("存续");
        dossier.setStance("FAVORITE");

        var eval = CompanyDossierService.evaluateRisk(new CompanyDossierService.RiskInput(
                "星河软件科技有限公司", "后端开发工程师", "20-28K",
                "负责电商订单核心后端架构，周末双休，六险一金。",
                "", "互联网", "100-499人", "B轮", "武汉光谷",
                "专注企业级 SaaS", "技术总监", "今日活跃",
                2, 0, 0, false, false, dossier
        ));

        assertEquals("LOW", eval.riskLevel());
        assertTrue(eval.riskScore() < 30, "expected low score but got " + eval.riskScore());
        assertEquals(5, eval.dimensions().size());
        assertFalse(eval.interviewChecklist().isEmpty());
    }

    @Test
    void highRiskOutsourcingRepostAndSmallInsuredScoresHighWithChecklist() {
        CompanyDossierEntity dossier = new CompanyDossierEntity();
        dossier.setInsuredCount("3人");
        dossier.setOperatingStatus("经营异常");
        dossier.setLitigationSummary("劳动争议 4 条");
        dossier.setStance("CAUTION");

        var eval = CompanyDossierService.evaluateRisk(new CompanyDossierService.RiskInput(
                "某人力外包服务公司", "驻场 Java 开发", "10-35K",
                "外派甲方办公，大小周，试用期80%",
                "驻场/外派,大小周,试用期打折", "企业服务", "0-20人", "未融资", "",
                "", "招聘顾问", "月内活跃",
                8, 3, 2, false, true, dossier
        ));

        assertEquals("HIGH", eval.riskLevel());
        assertTrue(eval.riskScore() >= 60, "expected high score but got " + eval.riskScore());
        assertTrue(eval.interviewChecklist().stream().anyMatch(q -> q.contains("签约主体")));
        assertTrue(eval.interviewChecklist().stream().anyMatch(q -> q.contains("试用期")));
        assertTrue(eval.interviewChecklist().stream().anyMatch(q -> q.contains("社保与公积金")));
    }

    @Test
    void registryUriValidatorRejectsHttpAndLoopback() {
        assertThrows(IllegalArgumentException.class, () ->
                CompanyDossierService.validateExternalHttpsUri("http://api.example.com/company?k=1"));
        assertThrows(IllegalArgumentException.class, () ->
                CompanyDossierService.validateExternalHttpsUri("https://127.0.0.1/company"));
        assertThrows(IllegalArgumentException.class, () ->
                CompanyDossierService.validateExternalHttpsUri("https://localhost:8080/company"));
        assertDoesNotThrow(() ->
                CompanyDossierService.validateExternalHttpsUri("https://api.example.invalid/v1/company?name=test"));
    }

    @Test
    void salarySpanAndMidpointCalculation() {
        assertEquals(3.5, CompanyDossierService.salarySpanRatio("10-35K"), 0.01);
        assertEquals(22.5, CompanyDossierService.parseMonthlyMidK("15-30K·14薪"), 0.01);
        assertEquals(0.0, CompanyDossierService.salarySpanRatio("面议"), 0.01);
    }
}
