package com.getjobs.worker.service;

import com.getjobs.application.service.ConfigService;
import com.getjobs.application.service.NotificationService;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.worker.zhilian.ZhiLian;
import com.getjobs.worker.manager.PlaywrightManager;
import com.microsoft.playwright.Page;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class ZhilianJobService extends StandardJobService {
    private final ConfigService config;
    private final ObjectProvider<ZhiLian> provider;

    public ZhilianJobService(PlaywrightManager browser, ObjectProvider<ZhiLian> provider, ConfigService config,
                           ResumeMatchService pool, NotificationService notifications, JobStartGate gate) {
        super("zhilian", browser, pool, notifications, gate);
        this.config = config;
        this.provider = provider;
    }

    @Override protected Page page() { return playwrightManager.getZhilianPage(); }

    @Override protected void monitoring(boolean enabled) {
        if (enabled) playwrightManager.resumeZhilianMonitoring();
        else playwrightManager.pauseZhilianMonitoring();
    }

    @Override protected Worker createWorker(Page page, Progress progress) {
        var worker = provider.getObject();
        worker.setPage(page);
        worker.setConfig(config.getZhilianConfig());
        worker.setProgressCallback(progress::send);
        return worker;
    }
}
