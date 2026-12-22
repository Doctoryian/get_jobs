package com.getjobs.worker.boss;

import com.getjobs.application.service.BossService;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.worker.common.DeliverySafetyGuard;
import com.getjobs.worker.common.HumanBehaviorPacer;
import com.getjobs.worker.utils.Job;
import com.getjobs.worker.utils.PlaywrightUtil;
import com.microsoft.playwright.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BossRepeatChatTest {
    @ParameterizedTest
    @CsvSource({"before-entry,false", "timeout,false", "popup,true", "new-page,true", "takeover,false"})
    void stoppingWhileOpeningDetailDoesNotNavigateAgain(String phase, boolean mustClose) {
        var listing = mock(Page.class);
        var context = mock(BrowserContext.class);
        var detail = mock(Page.class);
        var more = mock(Locator.class);
        var stopped = new java.util.concurrent.atomic.AtomicBoolean();
        var pool = mock(ResumeMatchService.class);
        var boss = new Boss(mock(BossService.class), null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(boss, "resumeMatchService", pool);
        boss.setPage(listing);
        boss.setConfig(new BossConfig());
        boss.setShouldStopCallback(stopped::get);
        when(listing.locator("a.more-job-btn")).thenReturn(more);
        when(more.count()).thenReturn(1);
        when(more.first()).thenReturn(more);
        when(more.getAttribute("href")).thenAnswer(inv -> {
            stopped.set("before-entry".equals(phase));
            return "/job_detail/fixture.html";
        });
        when(listing.context()).thenReturn(context);
        when(context.newPage()).thenAnswer(inv -> {
            stopped.set(true);
            return detail;
        });
        when(listing.waitForPopup(any(Page.WaitForPopupOptions.class), any(Runnable.class))).thenAnswer(inv -> {
            inv.<Runnable>getArgument(1).run();
            if ("takeover".equals(phase)) when(pool.takeoverBlock()).thenReturn("需本人接管");
            else if (!"new-page".equals(phase)) stopped.set(true);
            if ("popup".equals(phase)) return detail;
            throw new PlaywrightException("合成弹窗超时");
        });
        Boolean sent = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                boss, "resumeSubmission", "fixture", new Job(), null, new JobMatchCandidateEntity());
        assertEquals(Boolean.FALSE, sent);
        verify(more, times("before-entry".equals(phase) ? 0 : 1)).click(any(Locator.ClickOptions.class));
        verify(context, times("new-page".equals(phase) ? 1 : 0)).newPage();
        verify(detail, never()).navigate(anyString(), any(Page.NavigateOptions.class));
        verify(detail, never()).waitForLoadState(any(), any(Page.WaitForLoadStateOptions.class));
        verify(detail, times(mustClose ? 1 : 0)).close();
        verify(pool, never()).reserveDelivery(anyString(), anyList());
    }

    @Test void stopWhileReadingTheConfirmationMustPreventTheSecondClick() {
        var detail = mock(Page.class);
        var entry = mock(Locator.class);
        var confirm = mock(Locator.class);
        var signal = mock(JSHandle.class);
        var stopped = new java.util.concurrent.atomic.AtomicBoolean();
        when(detail.url()).thenReturn("https://www.zhipin.com/job_detail/fixture.html");
        when(detail.isClosed()).thenReturn(false);
        when(detail.evaluateHandle(anyString(), any())).thenReturn(signal);
        when(signal.evaluate(anyString())).thenReturn("clear");
        when(detail.locator(BossChatNavigator.GREET_CONFIRM)).thenReturn(confirm);
        when(confirm.count()).thenReturn(1);
        when(confirm.isVisible()).thenReturn(true);
        when(confirm.textContent()).thenAnswer(call -> {
            stopped.set(true);
            return "继续沟通";
        });
        try (var navigator = new BossChatNavigator(detail)) {
            assertNull(navigator.open(entry, false, false, stopped::get, 2_000));
        }
        verify(entry).click(any(Locator.ClickOptions.class));
        verify(confirm).textContent();
        verify(confirm, never()).click(any(Locator.ClickOptions.class));
    }

    @ParameterizedTest
    @CsvSource({"立即沟通,false,true,false", "立即沟通,true,true,false", "继续沟通,false,false,false", "继续沟通,true,true,false", "立即沟通,,true,false", "继续沟通,,false,false", "已关闭,true,false,false", "继续沟通,true,false,true"})
    void sendsOnlyWhenButtonAndSwitchAllow(String text, Boolean enabled, boolean expected, boolean emptyMessages) throws Exception {
        BossService service = mock(BossService.class);
        Boss boss = new Boss(service, null, null);
        BossConfig config = new BossConfig();
        config.setAllowRepeatChat(enabled);
        config.setSayHi("您好，希望进一步沟通。");
        config.setRepeatChatMessages(emptyMessages ? " \n\t" : "\n  自定义跟进消息  \n\n");
        config.setEnableAI(true);
        boss.setConfig(config);
        Page listing = mock(Page.class);
        Page detail = mock(Page.class);
        BrowserContext context = mock(BrowserContext.class);
        Locator more = mock(Locator.class);
        Locator button = mock(Locator.class);
        Locator input = mock(Locator.class);
        Locator send = mock(Locator.class);
        when(listing.locator(anyString())).thenReturn(more);
        when(more.count()).thenReturn(1);
        when(more.first()).thenReturn(more);
        when(more.getAttribute("href")).thenReturn("/job_detail/test.html");
        when(listing.context()).thenReturn(context);
        when(context.newPage()).thenReturn(detail);
        when(detail.url()).thenReturn("https://www.zhipin.com/job_detail/test.html?ref=fixture");
        when(detail.locator(anyString())).thenReturn(mock(Locator.class));
        when(detail.locator("a.btn-startchat, a.op-btn-chat")).thenReturn(button);
        when(button.count()).thenReturn(1);
        when(button.first()).thenReturn(button);
        when(button.isVisible()).thenReturn(true);
        when(button.textContent()).thenReturn(text);
        when(detail.locator("div#chat-input.chat-input[contenteditable='true'], textarea.input-area")).thenReturn(input);
        when(input.count()).thenReturn(1);
        when(input.first()).thenReturn(input);
        when(input.isVisible()).thenReturn(true);
        when(input.evaluate(anyString())).thenAnswer(inv -> inv.<String>getArgument(0).contains("tagName")
                ? "textarea" : "继续沟通".equals(text) ? "自定义跟进消息" : config.getSayHi());
        when(detail.locator("div.send-message, button[type='send'].btn-send, button.btn-send")).thenReturn(send);
        when(send.count()).thenReturn(1);
        when(send.first()).thenReturn(send);
        boss.setPage(listing);
        var candidate = new JobMatchCandidateEntity();
        candidate.setPlatform("boss");
        candidate.setId(9L);
        candidate.setJobUrl("https://www.zhipin.com/job_detail/test.html");
        candidate.setDelivered("继续沟通".equals(text) ? 1 : 0);
        var pool = mock(ResumeMatchService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(boss, "resumeMatchService", pool);
        boolean repeat = "继续沟通".equals(text);
        var hold = new ResumeMatchService.DeliveryReservation("fixture", java.util.Map.of());
        if (repeat) when(pool.reserveRepeatChat(java.util.List.of(candidate))).thenReturn(hold);
        else when(pool.reserveDelivery("boss", java.util.List.of(candidate))).thenReturn(hold);
        when(pool.markCandidateAction(candidate)).thenReturn(true);
        var submission = Boss.class.getDeclaredMethod("resumeSubmission", String.class, Job.class, String.class,
                JobMatchCandidateEntity.class);
        submission.setAccessible(true);
        Job job = new Job();
        if ("继续沟通".equals(text)) job.setJobInfo("已有会话不会调用AI重新分析此JD");
        try (var playwright = mockStatic(PlaywrightUtil.class);
             var navigators = mockConstruction(BossChatNavigator.class, (navigator, construction) -> {
                 doAnswer(inv -> { detail.close(); return null; }).when(navigator).close();
                 when(navigator.open(any(), anyBoolean(), anyBoolean(), any(), anyLong())).thenAnswer(invocation -> {
                     button.click();
                     return new BossChatNavigator.Chat(detail, input, "继续沟通".equals(text));
                 });
             })) {
            assertEquals(expected, submission.invoke(boss, "Java", job, null, candidate));
            verify(pool, times(expected && !repeat ? 1 : 0)).reserveDelivery("boss", java.util.List.of(candidate));
            verify(pool, times(expected && repeat ? 1 : 0)).reserveRepeatChat(java.util.List.of(candidate));
            verify(pool, times(expected ? 1 : 0)).finishDelivery("fixture");
            verify(pool, times(expected && !"继续沟通".equals(text) ? 1 : 0)).markCandidateAction(candidate);
            if (expected) playwright.verify(() -> PlaywrightUtil.sleep(1), atLeastOnce());
            assertEquals(1, navigators.constructed().size());
            verify(navigators.constructed().getFirst()).close();
        }
        verify(button, times(expected ? 1 : 0)).click();
        verify(input, times(expected ? 1 : 0)).fill("继续沟通".equals(text) ? "自定义跟进消息" : config.getSayHi());
        verify(send, times(expected ? 1 : 0)).click();
        verify(detail).close();
    }

    @Test void selectedDeliveryChecksDetailLimitBeforeOpeningAnything() throws Exception {
        var boss = new Boss(mock(BossService.class), null, null);
        var config = new BossConfig();
        config.setSayHi("测试");
        boss.setConfig(config);
        var page = mock(Page.class);
        boss.setPage(page);
        var guard = DeliverySafetyGuard.fromPreset("balanced", null);
        guard.withExternalCardClickTracker(() -> 1000, () -> fail("已满时不消耗新额度"));
        var field = Boss.class.getDeclaredField("safetyGuard");
        field.setAccessible(true);
        field.set(boss, guard);
        var job = new JobMatchCandidateEntity();
        job.setPlatform("boss");
        job.setJobUrl("https://www.zhipin.com/job_detail/limited.html");
        job.setDecision("MATCH");
        job.setDelivered(0);
        assertEquals(0, boss.deliverCandidates(java.util.List.of(job)));
        assertTrue(boss.report("selected", null).stopReason().contains("上限"));
        verifyNoInteractions(page);
    }

    @ParameterizedTest
    @CsvSource({"open,true", "closed,false", "wrong-id,false", "failed,false", "write-failed,true", "duplicate,false",
            "stale-before-chat,false", "stale-before-send,false", "edited-input,false", "repeat,true", "stale-second,false", "chat-timeout,false", "send-timeout,false", "no-quota,false"})
    void selectedDeliveryChecksTheLivePageAndUsesTheReviewedDraft(String scenario, boolean clicked) throws Exception {
        var service = mock(BossService.class);
        var pool = mock(ResumeMatchService.class);
        Boss boss = new Boss(service, null, null);
        var field = Boss.class.getDeclaredField("resumeMatchService");
        field.setAccessible(true);
        field.set(boss, pool);
        var guard = spy(DeliverySafetyGuard.fromPreset("balanced", null));
        doNothing().when(guard).humanPacedWaitAndMaybeBreak(any(), any());
        when(pool.createSafetyGuard(null)).thenReturn(guard);
        BossConfig config = new BossConfig();
        config.setEnableAI(false);
        config.setSayHi("平台默认开场白");
        config.setSendImgResume(false);
        boss.setConfig(config);
        boss.prepare();
        var job = new JobMatchCandidateEntity();
        job.setId(7L);
        job.setPlatform("boss");
        job.setCompanyName("合成公司");
        job.setJobName("数据工程师");
        job.setJobUrl("https://www.zhipin.com/job_detail/fixture.html");
        job.setGreetingDraft("已核对的岗位话术");
        job.setDecision("MATCH");
        job.setDelivered(0);
        boolean repeat = "repeat".equals(scenario);
        boolean afterOpen = "stale-before-send".equals(scenario) || "edited-input".equals(scenario)
                || "send-timeout".equals(scenario);
        boolean entered = clicked || afterOpen || "chat-timeout".equals(scenario);
        boolean reserved = entered || "no-quota".equals(scenario);
        config.setAllowRepeatChat(repeat);
        config.setRepeatChatMessages("另一个未经确认的随机内容");
        String message = repeat ? "核对过的跟进内容" : job.getGreetingDraft();
        job.setDeliveryReview(new JobMatchCandidateEntity.DeliveryReview("a".repeat(64), job.getGreetingDraft(),
                repeat ? message : null, null, 0, null, null));
        when(pool.findCandidateById(7L)).thenReturn(job);
        when(pool.isSelectionCurrent(job)).thenReturn(true, !"stale-before-chat".equals(scenario),
                true, !"stale-before-send".equals(scenario));
        if (repeat) when(pool.reserveRepeatChat(java.util.List.of(job)))
                .thenReturn(new ResumeMatchService.DeliveryReservation("fixture", java.util.Map.of()));
        else when(pool.reserveDelivery("boss", java.util.List.of(job))).thenAnswer(inv -> {
            if ("no-quota".equals(scenario)) throw new IllegalStateException("quota");
            return new ResumeMatchService.DeliveryReservation("fixture", java.util.Map.of());
        });
        if ("duplicate".equals(scenario)) {
            when(pool.findDeliveredPlatformCrossPlatform("boss", "合成公司", "数据工程师")).thenReturn("猎聘");
        }
        when(pool.markCandidateAction(job)).thenReturn(!"write-failed".equals(scenario));
        Page listing = mock(Page.class), detail = mock(Page.class);
        var context = mock(BrowserContext.class);
        when(listing.context()).thenReturn(context);
        when(context.newPage()).thenReturn(detail);
        when(detail.url()).thenReturn("wrong-id".equals(scenario) ? job.getJobUrl().replace("fixture", "different") : job.getJobUrl());
        Locator states = mock(Locator.class), button = mock(Locator.class), input = mock(Locator.class), send = mock(Locator.class);
        when(detail.locator(anyString())).thenReturn(states);
        when(detail.locator("a.btn-startchat, a.op-btn-chat")).thenReturn(button);
        when(detail.locator("div.send-message, button[type='send'].btn-send, button.btn-send")).thenReturn(send);
        when(states.allTextContents()).thenReturn(java.util.List.of("closed".equals(scenario) ? "该职位已关闭" : "招聘中"));
        if ("failed".equals(scenario)) when(detail.navigate(anyString(), any())).thenReturn(mock(Response.class));
        when(button.count()).thenReturn(1);
        when(button.first()).thenReturn(button);
        when(button.isVisible()).thenReturn(true);
        when(button.textContent()).thenReturn(repeat ? "继续沟通" : "立即沟通");
        when(input.first()).thenReturn(input);
        when(input.evaluate(anyString())).thenReturn("edited-input".equals(scenario) ? "网页改动了内容" : message);
        when(send.count()).thenReturn(1);
        when(send.first()).thenReturn(send);
        if ("send-timeout".equals(scenario)) doThrow(new IllegalStateException("lost response")).when(send).click();
        boss.setPage(listing);
        try (var pacer = mockStatic(HumanBehaviorPacer.class);
             var navigators = mockConstruction(BossChatNavigator.class, (navigator, ignored) ->
                     when(navigator.open(any(), anyBoolean(), anyBoolean(), any(), anyLong()))
                             .thenReturn("chat-timeout".equals(scenario) ? null : new BossChatNavigator.Chat(detail, input, repeat)))) {
            if ("stale-second".equals(scenario)) {
                var second = new JobMatchCandidateEntity();
                second.setId(8L);
                second.setPlatform("boss");
                second.setJobUrl(job.getJobUrl().replace("fixture", "another"));
                second.setDeliveryReview(job.getDeliveryReview());
                when(pool.findCandidatesByIds(java.util.List.of(7L, 8L))).thenReturn(java.util.List.of(job));
                assertEquals(0, boss.deliverCandidates(java.util.List.of(job, second)));
                assertNotNull(boss.report("selected", null).stopReason());
                verify(context, never()).newPage();
                verify(send, never()).click();
                return;
            }
            assertEquals(clicked ? 1 : 0, boss.deliverCandidates(java.util.List.of(job)));
            if ("duplicate".equals(scenario)) {
                assertTrue(navigators.constructed().isEmpty());
                verify(context, never()).newPage();
                var report = boss.report("selected", null);
                assertEquals(0, report.details());
                assertEquals(1, report.reasons().get("已跨平台操作"));
                return;
            }
            var navigator = navigators.constructed().getFirst();
            verify(navigator).close();
            verify(navigator, times(entered ? 1 : 0)).open(any(), anyBoolean(), anyBoolean(), any(), anyLong());
            if (entered) {
                var order = inOrder(pool, navigator);
                if (repeat) order.verify(pool).reserveRepeatChat(java.util.List.of(job));
                else order.verify(pool).reserveDelivery("boss", java.util.List.of(job));
                order.verify(navigator).open(any(), anyBoolean(), anyBoolean(), any(), anyLong());
            }
            pacer.verify(() -> HumanBehaviorPacer.typeGreetingNaturally(eq(detail), eq(input), eq(message), any()),
                    times(clicked || afterOpen ? 1 : 0));
        }
        verify(send, times(clicked || "send-timeout".equals(scenario) ? 1 : 0)).click();
        verify(pool, times(reserved && !repeat ? 1 : 0)).reserveDelivery("boss", java.util.List.of(job));
        verify(pool, times(reserved && repeat ? 1 : 0)).reserveRepeatChat(java.util.List.of(job));
        verify(pool, times(clicked && !"write-failed".equals(scenario) ? 1 : 0)).finishDelivery("fixture");
        verify(pool, never()).cancelBeforeClick(any());
        verify(pool, times(clicked ? 1 : 0)).markCandidateAction(job);
        verify(service, times("closed".equals(scenario) ? 1 : 0)).observeBossJob(argThat(
                observation -> "fixture".equals(observation.getEncryptId()) && "该职位已关闭".equals(observation.getRecruitmentStatus())));
        var report = boss.report("selected", null);
        assertEquals(1, report.details());
        assertEquals(clicked ? 1 : 0, report.initiated());
        assertEquals(reserved ? 1 : 0, report.eligible());
        if (reserved && !clicked) assertTrue(guard.isTripped());
        if (afterOpen || "stale-before-chat".equals(scenario)) assertNotNull(report.stopReason());
        if ("closed".equals(scenario)) assertEquals(1, report.reasons().get("岗位已关闭"));
        if ("write-failed".equals(scenario)) assertTrue(report.stopReason().contains("记录失败"));
    }

    @Test
    void selectsOnlyNonBlankLinesAndKeepsUserText() {
        BossConfig config = new BossConfig();
        config.setRepeatChatMessages("\r\n 第一条 \r\n\t\r\n第二条？\r\n");
        for (int i = 0; i < 100; i++) {
            assertTrue(java.util.Set.of("第一条", "第二条？").contains(config.randomRepeatChatMessage()));
        }
        config.setRepeatChatMessages(" \n\t\r\n");
        assertNull(config.randomRepeatChatMessage());
        config.setRepeatChatMessages(null);
        assertNull(config.randomRepeatChatMessage());
    }

    @Test
    void includesSixDefaultFollowUpMessages() {
        BossConfig config = new BossConfig();
        assertEquals(6, config.getRepeatChatMessages().lines().count());
        assertTrue(config.getRepeatChatMessages().contains("请问贵公司还招人吗？"));
    }
}
