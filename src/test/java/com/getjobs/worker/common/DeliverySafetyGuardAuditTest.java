package com.getjobs.worker.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DeliverySafetyGuardAuditTest {

    @Test
    void detectsRealVerification403AndLoginRedirectPages() {
        assertNotNull(DeliverySafetyGuard.detectPageRiskAnomaly(
                "BOSS直聘",
                "https://www.zhipin.com/web/user/safe/verify-slider?callbackUrl=1",
                "BOSS直聘",
                ""
        ));
        assertNotNull(DeliverySafetyGuard.detectPageRiskAnomaly(
                "猎聘",
                "https://www.liepin.com/c/12345.shtml",
                "安全验证",
                "请拖动滑块完成验证"
        ));
        assertNotNull(DeliverySafetyGuard.detectPageRiskAnomaly(
                "前程无忧",
                "https://we.51job.com/pc/search",
                "403 Forbidden",
                ""
        ));
        assertNotNull(DeliverySafetyGuard.detectPageRiskAnomaly(
                "智联招聘",
                "https://passport.zhaopin.com/login?bkUrl=https://sou.zhaopin.com",
                "登录 - 智联招聘",
                ""
        ));
    }

    @Test
    void doesNotFalsePositiveOnLegitimateJobTitlesWithVerifyOr403Keywords() {
        assertNull(DeliverySafetyGuard.detectPageRiskAnomaly(
                "猎聘",
                "https://www.liepin.com/job/1940388812.shtml",
                "芯片安全验证工程师招聘_某半导体公司-猎聘",
                "负责SoC芯片安全验证与形式化验证环境搭建，周末双休"
        ));
        assertNull(DeliverySafetyGuard.detectPageRiskAnomaly(
                "BOSS直聘",
                "https://www.zhipin.com/job_detail/abc403def.html",
                "短信验证码通道后端研发工程师 - BOSS直聘",
                "负责高并发消息网关与短信通道稳定性建设"
        ));
        assertNull(DeliverySafetyGuard.detectPageRiskAnomaly(
                "智联招聘",
                "https://jobs.zhaopin.com/CCL123403789.htm",
                "403实验室Python应用开发工程师 - 智联招聘",
                "负责实验室数据平台与FastAPI后端开发"
        ));
        assertNull(DeliverySafetyGuard.detectPageRiskAnomaly(
                "前程无忧",
                "https://jobs.51job.com/shenzhen/verify-engineer-159001.html",
                "高级验证工程师_前程无忧51job",
                "熟悉UVM与SystemVerilog"
        ));
    }
}
