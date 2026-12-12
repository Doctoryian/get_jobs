package com.getjobs.worker.job51;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.worker.common.DeliverySafetyGuard;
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
        assertFalse(worker.clickBatchDeliverButton(0));
        assertFalse(worker.clickBatchDeliverButton(2));
        verifyNoInteractions(page);

        var bar = mock(Locator.class);
        var buttons = mock(Locator.class);
        var submit = mock(Locator.class);
        when(page.locator("div.tabs_in")).thenReturn(bar);
        when(bar.locator("button.p_but")).thenReturn(buttons);
        when(buttons.count()).thenReturn(2);
        when(buttons.nth(1)).thenReturn(submit);
        doThrow(new IllegalStateException("synthetic response lost")).when(submit).click();
        assertFalse(worker.clickBatchDeliverButton(1));
        assertFalse(worker.clickBatchDeliverButton(1));
        verify(submit, times(1)).click();
    }
}
