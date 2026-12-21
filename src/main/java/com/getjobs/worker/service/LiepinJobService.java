package com.getjobs.worker.service;

import com.getjobs.application.service.ConfigService;
import com.getjobs.application.service.NotificationService;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.worker.liepin.Liepin;
import com.getjobs.worker.manager.PlaywrightManager;
import com.microsoft.playwright.Page;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class LiepinJobService extends StandardJobService {
    private final ConfigService config;
    private final ObjectProvider<Liepin> provider;

    public LiepinJobService(PlaywrightManager browser, ConfigService config, ResumeMatchService pool,
                            NotificationService notifications, ObjectProvider<Liepin> provider, JobStartGate gate) {
        super("liepin", browser, pool, notifications, gate);
        this.config = config;
        this.provider = provider;
    }

    @Override protected Page page() { return playwrightManager.getLiepinPage(); }

    @Override protected void monitoring(boolean enabled) {
        if (enabled) playwrightManager.resumeLiepinMonitoring();
        else playwrightManager.pauseLiepinMonitoring();
    }

    @Override protected Worker createWorker(Page page, Progress progress) {
        var worker = provider.getObject();
        worker.setPage(page);
        worker.setConfig(config.getLiepinConfig());
        worker.setProgressCallback(progress::send);
        return worker;
    }
}
