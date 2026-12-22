package com.getjobs.worker.job51;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.worker.common.DeliverySafetyGuard;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Playwright;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.util.ReflectionTestUtils;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class Job51ReceiptTest {
    private static JobMatchCandidateEntity posting(String key) {
        var item = new JobMatchCandidateEntity();
        item.setPlatform("51job");
        item.setPostingKey(key);
        return item;
    }

    @Test
    void reportsOnlyUniqueJobsFromAFullySuccessfulSelection() {
        var checked = List.of(posting("id:124"), posting("id:111"));
        assertEquals(List.of(124L, 111L), Job51.confirmedJobIds(checked, 2, 0));
        assertTrue(Job51.confirmedJobIds(checked, 1, 1).isEmpty());
        assertTrue(Job51.confirmedJobIds(checked, 1, 0).isEmpty());
        assertTrue(Job51.confirmedJobIds(checked, 2, null).isEmpty());
        assertTrue(Job51.confirmedJobIds(checked, null, 0).isEmpty());
        assertTrue(Job51.confirmedJobIds(List.of(checked.getFirst(), checked.getFirst()), 2, 0).isEmpty());
        checked.getFirst().setPlatform("liepin");
        assertTrue(Job51.confirmedJobIds(checked, 2, 0).isEmpty());
        for (String key : new String[]{null, "city:123", "url:123", "id:0", "id:9223372036854775808"}) {
            assertTrue(Job51.confirmedJobIds(List.of(posting(key)), 1, 0).isEmpty());
        }
    }

    @Test
    void doesNotGuessMissingCountsFromOtherTextOrMultipleReceipts() {
        String receipt = "投递成功：2 个，未投递 0 个";
        assertEquals(2, Job51.receiptCount(receipt, "投递成功"));
        assertEquals(0, Job51.receiptCount(receipt, "未投递"));
        assertNull(Job51.receiptCount("投递成功，未投递 2 个", "投递成功"));
        assertNull(Job51.receiptCount(receipt + receipt, "未投递"));
        assertNull(Job51.receiptCount("投递成功 2000", "投递成功"));
        assertNull(Job51.receiptCount("投递成功 2/3 个", "投递成功"));
        assertNull(Job51.receiptCount("未投递 0.5 个", "未投递"));
    }

    @Test
    void batchCannotExceedEitherRemainingQuotaOrResumeAfterAPause() {
        var guard = new DeliverySafetyGuard(3, 2, 1, 2, 2);
        assertEquals(2, guard.remainingDeliverySlots());
        guard.recordDeliverySuccessAt(System.currentTimeMillis() - 3_700_000L);
        assertEquals(2, guard.remainingDeliverySlots());
        guard.recordDeliverySuccess();
        assertEquals(1, guard.remainingDeliverySlots());
        guard.tripForHumanTakeover("测试", "等待人工核实", null);
        assertEquals(0, guard.remainingDeliverySlots());

        var run = new DeliverySafetyGuard(1, 5, 1, 2, 2);
        run.recordDeliverySuccess();
        assertEquals(0, run.remainingDeliverySlots());
        var hour = new DeliverySafetyGuard(5, 1, 1, 2, 2);
        hour.recordDeliverySuccess();
        assertEquals(0, hour.remainingDeliverySlots());
    }

    @Test
    void refusesOversizedBatchesAndNeverRetriesAnAmbiguousSubmission() {
        var worker = new Job51(null);
        var page = mock(Page.class);
        worker.setPage(page);
        worker.setMaxPerRunOverride(1);
        worker.prepare();
        var pool = mock(ResumeMatchService.class);
        ReflectionTestUtils.setField(worker, "resumeMatchService", pool);
        var row = posting("id:124");
        row.setId(33L);
        row.setJobUrl("https://we.51job.com/pc/jobdetail?jobId=124");
        var batch = List.of(row);
        when(pool.deliverySlots()).thenReturn(1);
        when(pool.reserveDelivery("51job", batch)).thenReturn(new ResumeMatchService.DeliveryReservation("r1", java.util.Map.of()));
        assertFalse(worker.clickBatchDeliverButton(List.of()));
        assertFalse(worker.clickBatchDeliverButton(List.of(row, posting("id:111"))));
        verifyNoInteractions(page);

        var bar = mock(Locator.class);
        var buttons = mock(Locator.class);
        var submit = mock(Locator.class);
        when(page.locator("div.tabs_in")).thenReturn(bar);
        when(bar.locator("button.p_but")).thenReturn(buttons);
        when(buttons.count()).thenReturn(2);
        when(buttons.nth(1)).thenReturn(submit);
        when(submit.isVisible()).thenReturn(true);
        when(submit.innerText()).thenReturn("批量申请");
        var cards = mock(Locator.class);
        when(page.locator("div.joblist-item")).thenReturn(cards);
        when(cards.evaluateAll(anyString())).thenReturn(List.of(row.getJobUrl()));
        doThrow(new IllegalStateException("synthetic response lost")).when(submit).click();
        assertFalse(worker.clickBatchDeliverButton(batch));
        assertFalse(worker.clickBatchDeliverButton(batch));
        verify(submit, times(1)).click();
        verify(pool).reserveDelivery("51job", batch);
        verify(pool, never()).cancelBeforeClick(any());
        verify(pool, never()).finishDelivery(anyString());
        verify(pool, never()).markCandidateAction(any());
    }

    @Test
    void exclusionFiltersRawResultIndependentlyOfTheCardList() {
        var raw = spy(new com.getjobs.application.service.Job51Service(null, null, null));
        doNothing().when(raw).batchInsertIfNotExists(anyList());
        raw.parseAndPersistJob51SearchJson("""
                {"resultbody":{"job":{"items":[{"jobId":"124","jobName":"排除岗"},
                    {"jobId":"125","jobName":"保留岗"}]}}}
                """, java.util.Set.of("124"));
        verify(raw).batchInsertIfNotExists(argThat(rows -> rows.size() == 1
                && rows.getFirst().getJobId() == 125L && "保留岗".equals(rows.getFirst().getJobTitle())));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BOSS_CHAT_DOM_TEST", matches = "true")
    void exclusionSkipsFirstCardBeforeScoringAndKeepsTheNextCardsIdentity() {
        var options = new BrowserType.LaunchOptions().setHeadless(true);
        String chrome = System.getenv("BOSS_TEST_CHROME");
        if (chrome != null) options.setExecutablePath(java.nio.file.Path.of(chrome));
        try (var driver = Playwright.create(); var browser = driver.chromium().launch(options); var page = browser.newPage()) {
            page.context().setOffline(true);
            page.setContent("""
                    <div class="joblist-item"><a class="jname text-cut" href="/pc/jobdetail?jobId=124">排除岗</a>
                    <span class="cname text-cut">合成公司</span></div>
                    <div class="joblist-item"><a class="jname text-cut" href="/pc/jobdetail?jobId=125">保留岗</a>
                    <span class="cname text-cut">合成公司</span></div>
                    """);
            var pool = mock(ResumeMatchService.class);
            when(pool.isPostingExcluded(eq("51job"), isNull(), endsWith("jobId=124"))).thenReturn(true);
            when(pool.findDeliveredPlatformCrossPlatform(eq("51job"), anyString(), anyString())).thenReturn("boss");
            var worker = new Job51(null);
            worker.setPage(page);
            worker.setScanOnlyMode(true);
            worker.setScanMaxJobsPerKeyword(1);
            ReflectionTestUtils.setField(worker, "resumeMatchService", pool);
            ReflectionTestUtils.invokeMethod(worker, "deliverCurrentPage");
            verify(pool).recordCandidate(argThat(row -> "保留岗".equals(row.getJobName()) && row.getJobUrl().endsWith("jobId=125")));
            verify(pool, never()).findDeliveredPlatformCrossPlatform("51job", "合成公司", "排除岗");
            verify(pool, never()).reserveDelivery(anyString(), anyList());
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BOSS_CHAT_DOM_TEST", matches = "true")
    void actualDomSelectionMustMatchEveryPlannedIdBeforeSubmission() {
        var options = new BrowserType.LaunchOptions().setHeadless(true);
        String chrome = System.getenv("BOSS_TEST_CHROME");
        if (chrome != null) options.setExecutablePath(java.nio.file.Path.of(chrome));
        try (var driver = Playwright.create(); var browser = driver.chromium().launch(options); var page = browser.newPage()) {
            page.context().setOffline(true);
            var worker = new Job51(null);
            worker.setPage(page);
            var first = posting("id:124");
            var second = posting("id:125");
            first.setJobUrl("https://jobs.51job.com/shanghai/124.html");
            second.setJobUrl("https://we.51job.com/pc/jobdetail?jobId=125");
            page.setContent("""
                    <div class="joblist-item"><div class="ick"><input type="checkbox" checked></div>
                      <a href="https://jobs.51job.com/shanghai/124.html"></a></div>
                    <div class="joblist-item"><div class="ick" aria-checked="false"></div>
                      <a href="/pc/jobdetail?jobId=125"></a></div>
                    """);
            assertTrue(worker.matchesCheckedJobs(List.of(first)));
            assertFalse(worker.matchesCheckedJobs(List.of(second)));
            assertFalse(worker.matchesCheckedJobs(List.of(first, second)));
            var check = page.locator(".ick").last();
            check.evaluate("el => el.setAttribute('aria-checked', 'true')");
            assertTrue(worker.matchesCheckedJobs(List.of(first, second)));
            assertFalse(worker.matchesCheckedJobs(List.of(first)));
            assertFalse(worker.matchesCheckedJobs(List.of(second, first)));
            assertFalse(worker.matchesCheckedJobs(List.of(first, first)));
            check.evaluate("el => el.removeAttribute('aria-checked')");
            assertFalse(worker.matchesCheckedJobs(List.of(first)));
            check.evaluate("el => el.classList.add('checked')");
            assertTrue(worker.matchesCheckedJobs(List.of(first, second)));
            page.locator("input").evaluate("el => el.indeterminate = true");
            assertFalse(worker.matchesCheckedJobs(List.of(first, second)));
        }
    }
}
