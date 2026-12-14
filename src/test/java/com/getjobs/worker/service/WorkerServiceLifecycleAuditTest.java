package com.getjobs.worker.service;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.ConfigService;
import com.getjobs.application.service.NotificationService;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.worker.dto.JobProgressMessage;
import com.getjobs.worker.job51.Job51;
import com.getjobs.worker.job51.Job51Config;
import com.getjobs.worker.liepin.Liepin;
import com.getjobs.worker.liepin.LiepinConfig;
import com.getjobs.worker.manager.PlaywrightManager;
import com.getjobs.worker.zhilian.ZhiLian;
import com.getjobs.worker.zhilian.ZhilianConfig;
import com.microsoft.playwright.Page;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WorkerServiceLifecycleAuditTest {

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T instance) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(instance);
        return provider;
    }

    private static PlaywrightManager readyManager(String platform, Page page) {
        PlaywrightManager pm = mock(PlaywrightManager.class);
        when(pm.isLoggedIn(platform)).thenReturn(true);
        if ("liepin".equals(platform)) when(pm.getLiepinPage()).thenReturn(page);
        if ("51job".equals(platform)) when(pm.getJob51Page()).thenReturn(page);
        if ("zhilian".equals(platform)) when(pm.getZhilianPage()).thenReturn(page);
        when(pm.callOnPlaywright(any())).thenAnswer(inv -> {
            Callable<?> c = inv.getArgument(0);
            return c.call();
        });
        return pm;
    }

    @Test
    void allPlatformsReleaseCancelledRunsWithoutBrowserOrNotificationSideEffects() {
        var browser = mock(PlaywrightManager.class);
        var cfg = mock(ConfigService.class);
        var pool = mock(ResumeMatchService.class);
        var notify = mock(NotificationService.class);
        var gate = new JobStartGate();
        List<JobPlatformService> workers = List.of(
                new BossJobService(browser, cfg, notify, pool, null, gate),
                new Job51JobService(browser, null, cfg, pool, notify, gate),
                new LiepinJobService(browser, cfg, pool, notify, null, gate),
                new ZhilianJobService(browser, null, cfg, pool, notify, gate));
        for (var worker : workers) {
            var progress = new ArrayList<JobProgressMessage>();
            assertEquals(0, worker.executeSelectedDelivery(List.of(new JobMatchCandidateEntity()), progress::add, () -> true));
            assertFalse(worker.isRunning());
            assertEquals(0, worker.executeDeliveryWithOptions(false, 1, null, progress::add, () -> true));
            assertFalse(worker.isRunning());
            assertEquals(0, worker.executeDeliveryWithOptions(true, null, 5, progress::add, () -> true));
            assertFalse(worker.isRunning());
            assertTrue(progress.isEmpty(), worker.getPlatformName());
        }
        assertTrue(gate.closeIfIdle(() -> workers.stream().anyMatch(JobPlatformService::isRunning)));
        for (var worker : workers) {
            var blocked = new ArrayList<JobProgressMessage>();
            assertEquals(0, worker.executeSelectedDelivery(List.of(new JobMatchCandidateEntity()), blocked::add));
            assertEquals(0, worker.executeDeliveryWithOptions(true, null, 5, blocked::add));
            assertFalse(worker.isRunning());
            assertEquals(2, blocked.size(), worker.getPlatformName());
        }
        verifyNoInteractions(browser, cfg, pool, notify);
    }

    @Test
    void cancellationWhileWaitingForTheBrowserPreventsThePlatformAction() {
        var browser = readyManager("liepin", mock(Page.class));
        var cancelled = new AtomicBoolean();
        doAnswer(inv -> {
            cancelled.set(true);
            return inv.<Callable<?>>getArgument(0).call();
        }).when(browser).callOnPlaywright(any());
        var pool = mock(ResumeMatchService.class);
        var platform = mock(Liepin.class);
        var worker = new LiepinJobService(browser, mock(ConfigService.class), pool,
                mock(NotificationService.class), providerOf(platform), new JobStartGate());
        assertEquals(0, worker.executeSelectedDelivery(List.of(new JobMatchCandidateEntity()), m -> {}, cancelled::get));
        assertTrue(cancelled.get());
        assertFalse(worker.isRunning());
        verify(platform, never()).deliverCandidates(anyList());
        verify(browser).resumeLiepinMonitoring();
        verifyNoInteractions(pool);
    }

    @Test
    void liepinServiceEmitsLifecycleNotificationsOnlyOnNonScanDeliveries() {
        Page page = mock(Page.class);
        PlaywrightManager pm = readyManager("liepin", page);
        ConfigService cfg = mock(ConfigService.class);
        when(cfg.getLiepinConfig()).thenReturn(new LiepinConfig());
        ResumeMatchService rms = mock(ResumeMatchService.class);
        NotificationService notify = mock(NotificationService.class);

        Liepin liepin = mock(Liepin.class);
        when(liepin.execute()).thenReturn(2);

        LiepinJobService svc = new LiepinJobService(pm, cfg, rms, notify, providerOf(liepin), new JobStartGate());
        List<JobProgressMessage> progress = new ArrayList<>();

        int sent = svc.executeDeliveryWithLimit(5, progress::add);
        assertEquals(2, sent);
        verify(notify, times(1)).onTaskStart("liepin");
        verify(rms, times(1)).incrementTodayDeliveredCount(2);
        verify(notify, times(1)).onTaskFinish(eq("liepin"), eq(2), anyString());

        reset(notify, rms);
        int scanned = svc.executeScan(10, progress::add);
        assertEquals(2, scanned);
        verifyNoInteractions(notify);
        verify(rms, never()).incrementTodayDeliveredCount(anyInt());
    }

    @Test
    void job51AndZhilianSelectedDeliveriesEmitNotificationsAndDailyCounts() {
        Page p51 = mock(Page.class);
        PlaywrightManager pm51 = readyManager("51job", p51);
        ConfigService cfg51 = mock(ConfigService.class);
        when(cfg51.getJob51Config()).thenReturn(new Job51Config());
        ResumeMatchService rms51 = mock(ResumeMatchService.class);
        NotificationService notify51 = mock(NotificationService.class);
        Job51 job51 = mock(Job51.class);
        when(job51.deliverCandidates(anyList())).thenReturn(1);

        Job51JobService s51 = new Job51JobService(pm51, providerOf(job51), cfg51, rms51, notify51, new JobStartGate());
        JobMatchCandidateEntity c51 = new JobMatchCandidateEntity();
        c51.setId(1L);
        assertEquals(1, s51.executeSelectedDelivery(List.of(c51), m -> {}));
        verify(notify51).onTaskStart("51job");
        verify(rms51).incrementTodayDeliveredCount(1);
        verify(notify51).onTaskFinish(eq("51job"), eq(1), anyString());

        Page pz = mock(Page.class);
        PlaywrightManager pmz = readyManager("zhilian", pz);
        ConfigService cfgz = mock(ConfigService.class);
        when(cfgz.getZhilianConfig()).thenReturn(new ZhilianConfig());
        ResumeMatchService rmsz = mock(ResumeMatchService.class);
        NotificationService notifyz = mock(NotificationService.class);
        ZhiLian zhilian = mock(ZhiLian.class);
        when(zhilian.deliverCandidates(anyList())).thenReturn(1);

        ZhilianJobService sz = new ZhilianJobService(pmz, providerOf(zhilian), cfgz, rmsz, notifyz, new JobStartGate());
        JobMatchCandidateEntity cz = new JobMatchCandidateEntity();
        cz.setId(2L);
        assertEquals(1, sz.executeSelectedDelivery(List.of(cz), m -> {}));
        verify(notifyz).onTaskStart("zhilian");
        verify(rms51, never()).incrementTodayDeliveredCount(2);
        verify(rmsz).incrementTodayDeliveredCount(1);
        verify(notifyz).onTaskFinish(eq("zhilian"), eq(1), anyString());
    }
}
