package com.getjobs.worker.service;

import com.getjobs.application.service.ConfigService;
import com.getjobs.application.service.NotificationService;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.worker.job51.Job51;
import com.getjobs.worker.manager.PlaywrightManager;
import com.microsoft.playwright.Page;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class Job51JobService extends StandardJobService {
    private final ConfigService config;
    private final ObjectProvider<Job51> provider;

    public Job51JobService(PlaywrightManager browser, ObjectProvider<Job51> provider, ConfigService config,
                           ResumeMatchService pool, NotificationService notifications, JobStartGate gate) {
        super("51job", browser, pool, notifications, gate);
        this.config = config;
        this.provider = provider;
    }

    @Override protected Page page() { return playwrightManager.getJob51Page(); }

    @Override protected void monitoring(boolean enabled) {
        if (enabled) playwrightManager.resume51jobMonitoring();
        else playwrightManager.pause51jobMonitoring();
    }

    @Override protected Worker createWorker(Page page, Progress progress) {
        var worker = provider.getObject();
        worker.setPage(page);
        worker.setConfig(config.getJob51Config());
        worker.setProgressCallback(progress::send);
        return worker;
    }
}
