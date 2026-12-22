package com.getjobs.worker.zhilian;

import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.application.service.ZhilianService;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Playwright;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.util.ReflectionTestUtils;

import static org.mockito.Mockito.*;

class ZhiLianExclusionTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "BOSS_CHAT_DOM_TEST", matches = "true")
    void exclusionSkipsSnapshotAndScoringBeforeTheScanLimit() {
        var options = new BrowserType.LaunchOptions().setHeadless(true);
        String chrome = System.getenv("BOSS_TEST_CHROME");
        if (chrome != null) options.setExecutablePath(java.nio.file.Path.of(chrome));
        try (var driver = Playwright.create(); var browser = driver.chromium().launch(options); var page = browser.newPage()) {
            page.context().setOffline(true);
            page.setContent("""
                    <div class="joblist-box__item"><a class="job-name" href="https://jobs.zhaopin.com/jobdetail/124.htm">排除岗</a>
                    <div class="company-name">合成公司</div></div>
                    <div class="joblist-box__item"><a class="job-name" href="https://jobs.zhaopin.com/jobdetail/125.htm">保留岗</a>
                    <div class="company-name">合成公司</div></div>
                    """);
            var raw = mock(ZhilianService.class);
            var pool = mock(ResumeMatchService.class);
            when(pool.isPostingExcluded(eq("zhilian"), eq("124"), anyString())).thenReturn(true);
            when(pool.findDeliveredPlatformCrossPlatform(eq("zhilian"), anyString(), anyString())).thenReturn("boss");
            var worker = new ZhiLian(raw);
            worker.setPage(page);
            worker.setScanOnlyMode(true);
            worker.setScanMaxJobsPerKeyword(1);
            ReflectionTestUtils.setField(worker, "resumeMatchService", pool);
            ReflectionTestUtils.invokeMethod(worker, "deliverCurrentPage", "合成");
            verify(raw, never()).existsByJobId("124");
            verify(raw).insertJob(argThat(row -> "125".equals(row.getJobId())));
            verify(pool).recordCandidate(argThat(row -> "保留岗".equals(row.getJobName()) && row.getJobUrl().endsWith("125.htm")));
            verify(pool, never()).findDeliveredPlatformCrossPlatform("zhilian", "合成公司", "排除岗");
            verify(pool, never()).reserveDelivery(anyString(), anyList());
        }
    }
}
