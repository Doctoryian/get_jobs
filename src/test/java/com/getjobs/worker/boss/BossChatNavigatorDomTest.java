package com.getjobs.worker.boss;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.BossResumeImageService;
import com.getjobs.application.service.BossService;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.worker.common.DeliveryAttempt;
import com.getjobs.worker.common.DeliverySafetyGuard;
import com.getjobs.worker.common.HumanBehaviorPacer;
import com.getjobs.worker.common.PlatformFeedback;
import com.getjobs.application.service.SelectedDeliveryQueue.Reason;
import com.getjobs.worker.utils.Job;
import com.getjobs.worker.utils.PlaywrightUtil;
import com.microsoft.playwright.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 仅使用路由拦截的模拟网页，不连接招聘网站，也不发送任何消息。 */
@EnabledIfEnvironmentVariable(named = "BOSS_CHAT_DOM_TEST", matches = "true")
class BossChatNavigatorDomTest {
    static Playwright playwright;
    static Browser browser;
    BrowserContext context;
    Page page;

    @BeforeAll static void launch() {
        var environment = new java.util.HashMap<>(System.getenv());
        environment.put("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1");
        playwright = Playwright.create(new Playwright.CreateOptions().setEnv(environment));
        String chrome = System.getenv("BOSS_TEST_CHROME");
        var options = new BrowserType.LaunchOptions().setHeadless(true);
        if (chrome != null) options.setExecutablePath(Path.of(chrome));
        browser = playwright.chromium().launch(options);
    }
    @AfterAll static void shutdown() {
        if (browser != null) browser.close();
        if (playwright != null) playwright.close();
    }
    @BeforeEach void setup() { context = browser.newContext(); page = context.newPage(); }
    @AfterEach void cleanup() { context.close(); }

    // 安装包驱动不会向 Playwright 转发 console.log。离线 Chromium 直接读取模拟页的原始事件，
    // 不改写页面行为；每个事件仍按原顺序记一次，包含导航前的动作和隐藏按钮误点的数字标记。
    private static void recordPageActions(Page tab, List<String> events) {
        var session = tab.context().newCDPSession(tab);
        session.on("Runtime.consoleAPICalled", event -> {
            if (!"log".equals(event.get("type").getAsString())) return;
            var args = event.getAsJsonArray("args");
            assertEquals(1, args.size(), "模拟动作必须只有一个标记");
            events.add(args.get(0).getAsJsonObject().get("value").getAsString());
        });
        session.send("Runtime.enable");
    }

    private void recordBatchActions(List<String> events) {
        context.pages().forEach(tab -> recordPageActions(tab, events));
        context.onPage(tab -> recordPageActions(tab, events));
    }

    @Test void actionRecorderObservesNavigationAndNewTabsExactlyOnce() {
        context.setOffline(true);
        var events = new ArrayList<String>();
        recordBatchActions(events);
        context.route("**/*", route -> route.fulfill(new Route.FulfillOptions()
                .setContentType("text/html")
                .setBody("<button onclick=\"console.log('entry');location.href='/next'\">open</button>")));
        page.navigate("https://fixture.invalid/start");
        page.locator("button").click();
        page.waitForURL("**/next");
        page.evaluate("() => console.log('text')");
        try (var second = context.newPage()) {
            second.setContent("<button onclick='console.log(0)'>other</button>");
            second.locator("button").click();
        }
        assertEquals(List.of("entry", "text", "0"), events);
    }

    @ParameterizedTest
    @CsvSource({"ok,1", "write-failed,0", "stop-during-write,0", "excluded,0"})
    void detailQuotaMustBeRecordedBeforeAnAutomaticClick(String scenario, int clicks) {
        var events = new ArrayList<String>();
        var stopped = new AtomicBoolean();
        context.setOffline(true);
        context.route("**/*", route -> {
            if (route.request().url().startsWith("https://www.zhipin.com/web/geek/jobs?")) {
                route.fulfill(new Route.FulfillOptions().setContentType("text/html; charset=utf-8").setBody("""
                        <ul class="rec-job-list"><li class="job-card-box"
                          onclick="console.log('click'); fetch('/wapi/zpgeek/job/detail.json')">
                          <a href="/job_detail/skip_this.html" onclick="event.preventDefault()">合成岗位</a></li></ul>
                        """));
            } else if (route.request().url().endsWith("/wapi/zpgeek/job/detail.json")) {
                route.fulfill(new Route.FulfillOptions().setContentType("application/json").setBody("{\"code\":-1}"));
            } else route.abort();
        });
        recordPageActions(page, events);
        var pool = mock(ResumeMatchService.class);
        var guard = new DeliverySafetyGuard().withExternalCardClickTracker(() -> 0, () -> {
            events.add("reserve");
            if ("write-failed".equals(scenario)) throw new IllegalStateException("合成写入失败");
            if ("stop-during-write".equals(scenario)) stopped.set(true);
        });
        when(pool.createSafetyGuard(null)).thenReturn(guard);
        when(pool.isPostingExcluded(eq("boss"), eq("skip_this"), anyString()))
                .thenReturn("excluded".equals(scenario));
        var worker = new Boss(mock(BossService.class), null, null);
        ReflectionTestUtils.setField(worker, "resumeMatchService", pool);
        var config = new BossConfig();
        config.setCityCode(List.of("101010100"));
        config.setKeywords(List.of("fixture"));
        worker.setConfig(config);
        worker.setScanOnlyMode(true);
        worker.setScanMaxJobsPerKeyword(1);
        worker.setPage(page);
        worker.setShouldStopCallback(stopped::get);
        worker.prepare();
        var waits = mockStatic(PlaywrightUtil.class);
        try (waits; var pacer = mockStatic(HumanBehaviorPacer.class)) {
            pacer.when(() -> HumanBehaviorPacer.shuffledCopy(config.getKeywords())).thenReturn(config.getKeywords());
            assertEquals(0, worker.execute());
        }
        boolean excluded = "excluded".equals(scenario);
        assertEquals(excluded ? List.of() : clicks == 1 ? List.of("reserve", "click") : List.of("reserve"), events);
        var report = worker.report("scan", null);
        assertEquals(clicks, report.details());
        if (excluded) {
            verify(pool).isPostingExcluded(eq("boss"), eq("skip_this"), anyString());
            verify(pool, never()).recordCandidate(any());
        } else if (clicks == 0) assertNotNull(report.stopReason());
        verify(pool, never()).reserveDelivery(anyString(), anyList());
    }

    @ParameterizedTest
    @CsvSource({"auto,true,true", "selected,true,true", "no-control,false,false", "ambiguous,false,false",
            "stop,false,false", "takeover,false,false", "closed,false,false", "changed-url,false,false",
            "switched-thread,false,false", "no-echo,false,false", "other-text,false,false",
            "stale-image,false,false", "failed,true,false", "history,true,false", "left-after-upload,true,false",
            "pending-text,false,false", "replaced-image,true,false", "post-text-refusal,false,false",
            "text-ok,false,false", "text-fail,false,false", "text-sending,false,false", "text-no-echo,false,false",
            "text-challenge-no-echo,false,false", "text-irrelevant-challenge,false,false", "text-empty-status,false,false",
            "text-limit-no-echo,false,false", "text-login-no-echo,false,false",
            "text-flash-verify-no-echo,false,false", "text-flash-plain-no-echo,false,false",
            "text-flash-sync-no-echo,false,false", "image-flash-sync,false,false", "text-flash-sync-plain-no-echo,false,false",
            "text-flash-sync-status-no-echo,false,false", "text-flash-sync-child-no-echo,false,false",
            "text-flash-sync-char-no-echo,false,false", "text-flash-login-contents-no-echo,false,false",
            "image-flash-open,false,false", "image-flash-title,false,false", "text-flash-sync-title-no-echo,false,false",
            "text-flash-route-no-echo,false,false",
            "text-repeat-flash-limit-no-echo,false,false", "text-flash-unknown,false,false", "text-flash-contents-no-echo,false,false",
            "text-last-sample,false,false", "text-repeat-last-sample,false,false",
            "image-flash-before,false,false", "image-flash-after,true,false", "image-flash-unconfirmed,true,false",
            "text-late-fail,false,false", "text-unrelated-decline,false,false", "suppressed-fail,false,false",
            "attachment-declined,false,false", "text-draft,false,false", "text-preexisting,false,false",
            "text-switch-during-input,false,false", "text-switch-composer,false,false",
            "text-first-same,false,false", "text-first-different,false,false", "text-first-sending,false,false",
            "text-first-image,false,false", "text-first-permitted,false,false", "text-first-late,false,false",
            "text-first-before-input,false,false", "text-first-before-input-risk,false,false",
            "text-first-late-item,false,false", "text-first-late-replaced-list,false,false",
            "text-first-late-plain,false,false", "first-late-plain-image,false,false",
            "text-first-late-pulse,false,false", "text-first-late-pulse-dialog,false,false",
            "text-first-late-pulse-plain,false,false", "first-late-pulse-image,false,false",
            "first-late-pulse-auto,false,false", "text-late-pulse-incoming,false,false",
            "first-auto,false,false", "first-with-image,false,false", "text-incoming,false,false",
            "text-repeat-authorized,false,false", "text-repeat-no-echo,false,false",
            "text-late-record,false,false", "text-late-send-button,false,false", "text-late-visible,false,false"})
    void attachmentNeverReopensChatOrUsesAnotherThread(String scenario, boolean uploaded, boolean confirmed,
                                                        @TempDir Path dir) throws Exception {
        String url = "https://www.zhipin.com/job_detail/fixture.html";
        String html = """
                <a class="btn-startchat" onclick="openChat()">立即沟通</a>
                <div id="mount"></div>
                <button class="btn-send" onclick="greet()">发送</button>
                <div aria-label="发送图片"><input type="file" hidden onchange="upload()"></div>
                <script>
                  const scenario = '%s';
                  let record;
                  if (scenario === 'text-empty-status' || /^text-flash-sync-(status|child|char)-/.test(scenario))
                    document.body.insertAdjacentHTML('beforeend','<div role="status"></div>');
                  if (scenario === 'image-flash-open')
                    document.body.insertAdjacentHTML('beforeend','<dialog role="dialog">请在手机端核对</dialog>');
                  if (scenario.endsWith('-sync-char-no-echo'))
                    document.querySelector('[role=status]').append(document.createTextNode(''));
                  if (scenario.startsWith('text-repeat-')) document.querySelector('a').textContent = '继续沟通';
                  if (scenario === 'text-preexisting')
                    document.body.insertAdjacentHTML('beforeend','<textarea class="input-area">先前的会话</textarea>');
                  function openChat() {
                    console.log('entry');
                    document.querySelector('#mount').innerHTML = '<textarea class="input-area"></textarea><div class="chat-record"></div>';
                    record = document.querySelector('.chat-record');
                    if (scenario === 'text-late-record') {
                      record.remove();
                      setTimeout(() => document.querySelector('#mount').append(record), 650);
                    }
                    if (scenario === 'text-late-send-button') {
                      const button = document.querySelector('.btn-send');
                      button.remove();
                      setTimeout(() => document.body.append(button), 650);
                    }
                    if (scenario === 'text-late-visible') {
                      const button = document.querySelector('.btn-send');
                      button.hidden = true;
                      setTimeout(() => button.hidden = false, 650);
                    }
                    if (['text-first-same', 'text-first-permitted', 'first-auto', 'first-with-image'].includes(scenario)) add('合成问候');
                    if (scenario === 'text-first-different') add('平台已发出的其他消息');
                    if (scenario === 'text-first-sending') record.innerHTML = '<div class="message-item item-myself sending"></div>';
                    if (scenario === 'text-first-image') add('<span class="message-image"></span>');
                    if (scenario.startsWith('text-repeat-')) {
                      history.replaceState(null, '', '/web/geek/chat');
                      document.body.insertAdjacentHTML('beforeend', '<div class="chat-header"><a href="/job_detail/fixture.html">原岗位</a></div>');
                      add('核对过的后续话术');
                    }
                    if (scenario === 'text-incoming') record.innerHTML = '<li class="message-item">对方的消息</li>';
                    const input = document.querySelector('.input-area');
                    if (scenario.startsWith('text-first-before-input')) {
                      input.remove();
                      add('输入框挂载前的本人消息');
                      setTimeout(() => record.replaceChildren(), 200);
                      if (scenario.endsWith('-risk')) setTimeout(() =>
                        document.body.insertAdjacentHTML('beforeend','<div role="alert">请完成安全验证</div>'), 250);
                      setTimeout(() => document.querySelector('#mount').append(input), 650);
                    }
                    if (scenario === 'text-first-late-item' || scenario === 'text-first-late-replaced-list') input.oninput = () => {
                      if (scenario.endsWith('-list')) {
                        record.replaceWith(record.cloneNode(false));
                        record = document.querySelector('.chat-record');
                      }
                      add('输入期间出现本人消息');
                    };
                    if (scenario === 'text-first-late') input.oninput = () => {
                      record.innerHTML = '<div class="message-item item-myself">输入期间平台出现本人消息</div>';
                    };
                    if (scenario.includes('first-late-plain')) input.oninput = () => {
                      document.body.insertAdjacentHTML('beforeend', '<div><strong>已向BOSS发送消息</strong><span>留在此页</span>'
                        + '<button onclick="console.log(1)">继续沟通</button></div>');
                    };
                    if (scenario.includes('late-pulse')) input.oninput = () => {
                      const pulse = document.createElement('div');
                      pulse.className = scenario.endsWith('dialog') ? 'greet-boss-dialog'
                          : scenario.endsWith('plain') ? '' : scenario.endsWith('incoming') ? 'message-item' : 'message-item item-myself';
                      pulse.innerHTML = scenario.endsWith('plain') ? '<strong>已向BOSS发送消息</strong><span>留在此页</span><button>继续沟通</button>'
                          : scenario.endsWith('image') ? '<span class="message-image"></span>' : '模拟短暂提示';
                      record.append(pulse);
                      window.pulseShown = true;
                      setTimeout(() => { pulse.remove(); window.pulseGone = true; }, 500);
                    };
                    if (scenario === 'text-draft') input.value = '人工草稿';
                    if (scenario === 'text-switch-during-input') input.oninput = () => record.replaceWith(record.cloneNode(true));
                    if (scenario === 'text-switch-composer') input.oninput = () => input.replaceWith(input.cloneNode(true));
                  }
                  const control = document.querySelector('[aria-label]');
                  if (scenario === 'no-control') control.remove();
                  if (scenario === 'ambiguous') document.body.append(control.cloneNode(true));
                  function add(content, atStart = false) {
                    const item = document.createElement('li');
                    item.className = 'message-item item-myself';
                    item.innerHTML = '<div class="message-content">' + content + '</div>';
                    if (atStart) record.prepend(item); else record.append(item);
                  }
                  function flash(text, role, duration) {
                    const layer = document.createElement('div');
                    if (role) layer.setAttribute('role', role);
                    if (scenario.endsWith('-contents-no-echo')) layer.style.display = 'contents';
                    layer.textContent = text;
                    document.body.append(layer);
                    if (duration === 0) layer.remove();
                    else if (duration) setTimeout(() => layer.remove(), duration);
                    else queueMicrotask(() => layer.remove());
                  }
                  function greet() {
                    console.log('text');
                    if (scenario.endsWith('last-sample')) return;
                    if (scenario === 'text-flash-verify-no-echo') flash('请完成安全验证', 'alert', 200);
                    if (scenario === 'text-flash-sync-no-echo') flash('请完成验证', 'alert', 0);
                    if (scenario === 'text-flash-sync-plain-no-echo') flash('请重新登录', '', 0);
                    if (scenario === 'text-flash-login-contents-no-echo') flash('请重新登录', '', 150);
                    if (scenario === 'text-flash-sync-status-no-echo' || scenario === 'text-flash-sync-child-no-echo') {
                      const status = document.querySelector('[role=status]');
                      status.innerHTML = scenario.includes('-child-') ? '<b>请确认</b>' : '请在手机端核对';
                      status.replaceChildren();
                    }
                    if (scenario === 'text-flash-sync-char-no-echo') {
                      const text = document.querySelector('[role=status]').firstChild;
                      text.data = '请在手机端核对';
                      text.data = '';
                    }
                    if (scenario === 'image-flash-open') {
                      const popup = document.querySelector('dialog');
                      setTimeout(() => popup.open = true, 60);
                      setTimeout(() => popup.open = false, 200);
                    }
                    if (scenario === 'image-flash-title' || scenario === 'text-flash-sync-title-no-echo') {
                      document.title = '安全验证';
                      if (scenario === 'image-flash-title') setTimeout(() => document.title = '沟通', 150);
                      else document.title = '沟通';
                    }
                    if (scenario === 'text-flash-route-no-echo') {
                      const job = location.href;
                      history.replaceState(null, '', '/verify.html');
                      history.replaceState(null, '', job);
                    }
                    if (scenario === 'image-flash-sync') flash('请在手机端核对', 'dialog', 0);
                    if (scenario === 'text-flash-plain-no-echo') flash('请重新登录', '', 150);
                    if (scenario === 'text-repeat-flash-limit-no-echo') flash('今日沟通次数已达上限', 'status', 150);
                    if (['text-flash-unknown','text-flash-contents-no-echo'].includes(scenario))
                      flash('请查看新提示', 'dialog', 150);
                    if (scenario === 'image-flash-before') flash('今日次数已用完', 'alert', 150);
                    if (scenario === 'text-challenge-no-echo')
                      document.body.insertAdjacentHTML('beforeend','<div>请完成安全验证</div>');
                    if (scenario === 'text-limit-no-echo')
                      document.body.insertAdjacentHTML('beforeend','<div>今日次数已用完</div>');
                    if (scenario === 'text-login-no-echo')
                      document.body.insertAdjacentHTML('beforeend','<div>请重新登录</div>');
                    if (scenario === 'text-irrelevant-challenge') {
                      document.title = '芯片安全验证工程师 - BOSS直聘';
                      setTimeout(() => document.title = '沟通', 150);
                      const template = document.createElement('div');
                      template.innerHTML = '<span hidden role="alert">请完成安全验证</span>'
                        + '<span class="job-sec-text">请重新登录</span><div style="display:none"><div class="toast">隐藏提示</div></div>';
                      document.body.append(template);
                      template.remove();
                      record.insertAdjacentHTML('beforeend','<li class="message-item">请完成安全验证，请重新登录</li>');
                      document.body.insertAdjacentHTML('beforeend','<div class="job-sec-text">操作太频繁，今日次数已用完</div>'
                        + '<div role="alert" hidden>拖动滑块，今日沟通次数已达上限</div><input value="向右滑动完成验证">'
                        + '<div>查看沟通次数上限 · 账号登录设置</div>');
                    }
                    if (scenario === 'post-text-refusal')
                      document.body.insertAdjacentHTML('beforeend', '<div role="alert">工作经历与岗位不符，无法发起沟通</div>');
                    if (!scenario.endsWith('no-echo')) add(scenario === 'other-text' ? '其他消息' : document.querySelector('textarea').value);
                    if (scenario === 'pending-text') record.lastChild.classList.add('sending');
                    if (scenario === 'text-sending') record.lastChild.classList.add('sending');
                    if (scenario === 'text-fail' || scenario === 'suppressed-fail') record.lastChild.classList.add('send-fail');
                    if (scenario === 'text-late-fail') setTimeout(() => record.lastChild.classList.add('send-error'), 650);
                    if (scenario === 'attachment-declined' || scenario === 'text-unrelated-decline')
                      document.body.insertAdjacentHTML('beforeend', '<div class="toast">对方拒收图片简历</div>');
                  }
                  function upload() {
                    console.log('image');
                    if (scenario.startsWith('image-flash-')) flash('出现新提示', 'alert');
                    if (scenario === 'image-flash-unconfirmed') return;
                    add('<span class="message-image"></span>', scenario === 'history');
                    if (scenario === 'failed') record.lastChild.classList.add('upload-fail');
                    if (scenario === 'left-after-upload') history.replaceState(null, '', '/job_detail/other.html');
                  }
                </script>
                """.formatted(scenario);
        context.setOffline(true);
        context.route("**/*", route -> {
            if (url.equals(route.request().url())) route.fulfill(new Route.FulfillOptions()
                    .setContentType("text/html; charset=utf-8").setBody(html));
            else route.abort();
        });
        var events = new ArrayList<String>();
        recordPageActions(page, events);
        page.navigate(url);
        var pool = mock(ResumeMatchService.class);
        var service = mock(BossService.class);
        var stopped = new AtomicBoolean();
        var images = spy(new BossResumeImageService());
        var file = Files.write(dir.resolve("resume.png"), new byte[]{1, 2, 3});
        // 在最后读图期间模拟停止、换页等变化，始终只提供临时目录中的合成字节。
        doAnswer(inv -> {
            switch (scenario) {
                case "stop" -> stopped.set(true);
                case "takeover" -> when(pool.takeoverBlock()).thenReturn("需本人接管");
                case "closed" -> when(service.isPostingClosed("fixture")).thenReturn(true);
                case "changed-url" -> page.evaluate("history.replaceState(null, '', '/job_detail/other.html')");
                case "switched-thread" -> page.locator(".chat-record").evaluate("el => el.replaceWith(el.cloneNode(true))");
                default -> { /* 会话保持不变 */ }
            }
            return java.util.Optional.of(file);
        }).when(images).getCurrentImagePath();
        var worker = new Boss(service, null, images);
        ReflectionTestUtils.setField(worker, "resumeMatchService", pool);
        worker.setShouldStopCallback(stopped::get);
        var settings = new BossConfig();
        settings.setEnableAI(false);
        settings.setSayHi("合成问候");
        settings.setSendImgResume(true);
        boolean repeat = scenario.startsWith("text-repeat-");
        boolean allowed = repeat || scenario.equals("text-first-permitted");
        settings.setAllowRepeatChat(allowed);
        worker.setConfig(settings);
        var row = new JobMatchCandidateEntity();
        row.setId(9L);
        row.setPlatform("boss");
        row.setDelivered(0);
        row.setJobUrl(url);
        boolean textOnly = scenario.startsWith("text-");
        if ("suppressed-fail".equals(scenario))
            ReflectionTestUtils.setField(worker, "safetyGuard", DeliverySafetyGuard.fromPreset("recovery", 1));
        if (textOnly || scenario.startsWith("image-flash-") || List.of("selected", "stale-image", "post-text-refusal", "suppressed-fail",
                "attachment-declined", "first-with-image", "first-late-plain-image", "first-late-pulse-image").contains(scenario)) {
            row.setSelectedBatchId("synthetic");
            var image = images.snapshot().orElseThrow();
            row.setDeliveryReview(textOnly
                    ? new JobMatchCandidateEntity.DeliveryReview("a".repeat(64), settings.getSayHi(),
                            allowed ? "核对过的后续话术" : null, null, 0, null, null)
                    : new JobMatchCandidateEntity.DeliveryReview("a".repeat(64), settings.getSayHi(),
                    null, image.name(), image.bytes().length, image.digest(), null));
            when(pool.isSelectionCurrent(row)).thenReturn(true);
            when(pool.isAttachmentCurrent(row)).thenReturn(!"stale-image".equals(scenario));
        }
        when(pool.reserveDelivery("boss", List.of(row))).thenReturn(new ResumeMatchService.DeliveryReservation("hold", java.util.Map.of()));
        if (repeat) when(pool.reserveRepeatChat(List.of(row)))
                .thenReturn(new ResumeMatchService.DeliveryReservation("hold", java.util.Map.of()));
        when(pool.markCandidateAction(row)).thenReturn(true);
        boolean deferredText = scenario.endsWith("last-sample")
                || List.of("text-no-echo", "text-repeat-no-echo", "text-sending", "text-fail",
                "text-late-fail", "suppressed-fail").contains(scenario);
        var waits = mockStatic(PlaywrightUtil.class);
        try (waits; var pacer = mockStatic(HumanBehaviorPacer.class)) {
            if ("replaced-image".equals(scenario)) {
                waits.when(() -> PlaywrightUtil.sleep(1)).thenAnswer(call -> {
                    if (!page.isClosed() && events.contains("image")) {
                        page.locator(".chat-record li").last().evaluate("el => el.replaceWith(el.cloneNode(true))");
                    }
                    return null;
                });
            }
            pacer.when(() -> HumanBehaviorPacer.typeGreetingNaturally(any(), any(), anyString(), any()))
                    .thenAnswer(call -> {
                        call.<Locator>getArgument(1).fill(call.getArgument(2));
                        if (scenario.contains("late-pulse")) {
                            page.waitForTimeout(700);
                            assertEquals(true, page.evaluate("() => window.pulseShown && window.pulseGone"));
                            assertEquals(0, page.locator(".chat-record > *").count());
                        }
                        return null;
                    });
            boolean existing = "text-preexisting".equals(scenario);
            boolean hasDraft = existing || "text-draft".equals(scenario);
            Page detail = page;
            var samples = new AtomicInteger();
            if (scenario.endsWith("last-sample")) {
                // 按实际轮询次数注入，不使用容易受机器速度影响的毫秒定时器。
                detail = mock(Page.class, org.mockito.AdditionalAnswers.delegatesTo(page));
                doAnswer(call -> {
                    if (!events.contains("text")) page.waitForTimeout(call.getArgument(0));
                    else if (samples.incrementAndGet() == 5) page.evaluate("add(document.querySelector('textarea').value)");
                    return null;
                }).when(detail).waitForTimeout(anyDouble());
            }
            if (hasDraft) {
                // 导航器退出时会关闭详情页；在真正关闭前核对原内容，不在已销毁的页面上查询。
                detail = mock(Page.class, org.mockito.AdditionalAnswers.delegatesTo(page));
                doAnswer(call -> {
                    assertEquals(existing ? "先前的会话" : "人工草稿", page.locator("textarea").inputValue());
                    page.close();
                    return null;
                }).when(detail).close();
            }
            Boolean sent = ReflectionTestUtils.invokeMethod(worker, "deliverOnDetailPage", "合成", new Job(), url, null, detail, row);
            boolean outgoing = scenario.startsWith("text-first-") || scenario.startsWith("first-");
            if (hasDraft || scenario.startsWith("text-switch-") || outgoing) {
                assertEquals(Boolean.FALSE, sent);
                assertEquals(existing ? List.of() : List.of("entry"), events);
                if (hasDraft) verify(detail).close();
                if (hasDraft || outgoing) {
                    pacer.verify(() -> HumanBehaviorPacer.typeGreetingNaturally(any(), any(), anyString(), any()),
                            times(scenario.contains("first-late") ? 1 : 0));
                }
                // 原页已有会话时应在预留前隔离，不能先占额度再撤销；新开后才出现的草稿仍保留占位。
                verify(pool, times(existing ? 0 : 1)).reserveDelivery("boss", List.of(row));
                verify(pool, never()).reserveRepeatChat(anyList());
                verify(pool, never()).cancelBeforeClick(any());
                verify(pool, never()).markCandidateAction(row);
                verify(pool, never()).noteSelectedSignal(any(), any());
                verify(pool, never()).finishDelivery(any());
                verify(pool, never()).finishRefused(any(), any());
                boolean isolated = List.of("text-first-same", "text-first-different", "text-first-sending",
                        "text-first-image", "text-first-permitted", "text-first-late", "text-first-late-pulse",
                        "text-first-before-input", "text-first-late-item", "first-with-image", "text-draft",
                        "text-first-late-plain", "first-late-plain-image", "text-first-late-pulse-plain",
                        "first-late-pulse-image").contains(scenario);
                verify(pool, times(isolated ? 1 : 0)).deferDelivery("hold", Reason.ENTRY_UNVERIFIED, row);
                var report = worker.report("deliver", null);
                assertEquals(!existing && !isolated, report.stopReason() != null);
                if (existing) assertEquals(1, report.reasons().get("沟通入口或原有会话未就绪，未点击"));
                return;
            }
            if (scenario.endsWith("last-sample")) assertEquals(5, samples.get());
            assertEquals(!deferredText, sent, "待核实不计成已确认操作");
            verify(pool, times(deferredText ? 1 : 0)).deferDelivery("hold", Reason.TEXT_UNVERIFIED, row);
            if (scenario.contains("-flash-")) verify(pool, never()).deferDelivery(any(), any(), any());
            if (repeat) pacer.verify(() -> HumanBehaviorPacer.typeGreetingNaturally(any(), any(), eq("核对过的后续话术"), any()));
        }
        assertEquals(uploaded ? List.of("entry", "text", "image") : List.of("entry", "text"), events);
        verify(pool, times(repeat ? 0 : 1)).reserveDelivery("boss", List.of(row));
        verify(pool, times(repeat ? 1 : 0)).reserveRepeatChat(List.of(row));
        verify(pool).markCandidateAction(row);
        verify(pool, never()).cancelBeforeClick(any());
        boolean declined = "attachment-declined".equals(scenario);
        boolean safeToFinish = confirmed || declined || List.of("text-ok", "text-irrelevant-challenge", "text-empty-status",
                "text-incoming", "text-repeat-authorized",
                "text-late-pulse-incoming", "text-late-record", "text-late-send-button", "text-late-visible").contains(scenario);
        verify(pool, times(safeToFinish ? 1 : 0)).finishDelivery("hold");
        if (row.getSelectedBatchId() != null) {
            verify(pool).noteSelectedSignal(row, Reason.TEXT);
            verify(pool, times(confirmed ? 1 : 0)).noteSelectedSignal(row, Reason.IMAGE);
            verify(pool, times(declined ? 1 : 0)).noteSelectedSignal(row, Reason.ATTACHMENT_DECLINED);
            verify(pool, never()).finishRefused(any(), any());
        }
        assertEquals(confirmed ? 1 : 0, worker.report("deliver", null).imageConfirmed());
        if (deferredText) {
            assertNull(worker.report("deliver", null).stopReason());
        } else if (!safeToFinish) assertNotNull(worker.report("deliver", null).stopReason());
    }

    @ParameterizedTest
    @CsvSource({"inline,1,true", "linked,1,true", "unlinked,1,false", "wrong-header,1,false",
            "duplicate-links,1,false", "other-job,1,false", "two-inputs,1,false", "two-popups,1,false",
            "preexisting,0,false", "duplicate-entry,0,false", "history,0,false", "automatic-notice,1,true",
            "automatic-notice-staged,1,true",
            "repeat-old,1,false", "repeat-hash,1,false", "repeat-transition,1,true", "repeat-unlinked,1,false",
            "late-header,1,true", "late-wrong-header,1,false", "repeat-confirm,1,true",
            "wrong-before-input,1,false", "duplicate-before-input,1,false", "wrong-url-first,1,false",
            "repeat-confirm-limit,1,false", "repeat-confirm-sent,1,false", "repeat-confirm-unknown,1,false"})
    void selectedChatRequiresUniqueBindingBeforeTyping(String scenario, int expectedEntries, boolean accepted) {
        String url = "https://www.zhipin.com/job_detail/fixture.html";
        String html = """
                <a class="btn-startchat" onclick="enter()">立即沟通</a>
                <script>
                  let attempts = 0;
                  const scenario = '%s';
                  const input = '<textarea class="input-area"></textarea>';
                  const add = content => document.body.insertAdjacentHTML('beforeend',content);
                  if (scenario.startsWith('repeat-')) document.querySelector('a').textContent = '继续沟通';
                  if (scenario === 'preexisting') add(input);
                  if (scenario === 'history') add('<div class="chat-record">其他会话</div>');
                  if (scenario === 'duplicate-entry') document.body.append(document.querySelector('a').cloneNode(true));
                  function enter() {
                    attempts++;
                    if (scenario === 'two-popups') { window.open('about:blank'); window.open('about:blank'); }
                    if (scenario === 'other-job') history.replaceState(null,'','/job_detail/other.html');
                    if (['linked','unlinked','duplicate-links','late-header','late-wrong-header'].includes(scenario))
                      history.replaceState(null,'','/web/geek/chat');
                    const link = '<div class="chat-header"><a href="/job_detail/fixture.html">本岗</a></div>';
                    if (scenario === 'wrong-url-first') {
                      history.replaceState(null, '', '/job_detail/other.html');
                      setTimeout(() => {
                        history.replaceState(null, '', '/web/geek/chat');
                        add(link + input);
                      }, 650);
                      return;
                    }
                    if (scenario.endsWith('-before-input')) {
                      history.replaceState(null,'','/web/geek/chat');
                      add(scenario.startsWith('wrong') ? link.replace('fixture','other') : link + link);
                      setTimeout(() => {
                        document.querySelectorAll('.chat-header').forEach(node => node.remove());
                        add(link + input);
                      }, 650);
                      return;
                    }
                    if (scenario.startsWith('late-')) setTimeout(() => add(scenario === 'late-header'
                      ? link : link.replace('fixture','other')), 650);
                    if (scenario.startsWith('repeat-confirm')) {
                      const heading = scenario.endsWith('sent') ? '已向BOSS发送消息'
                        : scenario.endsWith('unknown') ? '请阅读其他要求' : '已沟通过';
                      add('<section role="dialog"><p>'+heading+'</p><button>留在此页</button><button id="confirm">继续沟通</button></section>');
                      if (scenario.endsWith('limit')) add('<div class="toast">今日次数已用完</div>');
                      document.querySelector('#confirm').onclick = () => {
                        window.confirmed = true;
                        document.querySelector('section').remove();
                        history.replaceState(null, '', '/web/geek/chat');
                        add(link + '<textarea id="bound" class="input-area"></textarea>');
                      };
                      return;
                    }
                    if (scenario === 'repeat-hash') history.replaceState(null, '', '#unrelated');
                    if (scenario === 'repeat-unlinked') history.replaceState(null, '', '/web/geek/chat');
                    if (scenario === 'repeat-transition') setTimeout(() => {
                      document.querySelector('textarea').remove();
                      history.replaceState(null, '', '/web/geek/chat');
                      add(link + '<textarea id="bound" class="input-area"></textarea>');
                    }, 320);
                    if (scenario === 'linked') add(link);
                    if (scenario === 'duplicate-links') add(link+link);
                    if (scenario === 'wrong-header') add(link.replace('fixture','other'));
                    if (scenario === 'automatic-notice') add('<div role="alert">已向BOSS发送消息</div>');
                    if (scenario === 'automatic-notice-staged') {
                      add('<div id="receipt" role="status">已向BOSS发送消息</div>');
                      setTimeout(() => document.querySelector('#receipt').insertAdjacentHTML('beforeend',
                        '<span style="display:none">非反馈布局节点</span>'), 20);
                      return;
                    }
                    if (scenario === 'two-inputs') add(input);
                    add(input);
                  }
                </script>
                """.formatted(scenario);
        context.setOffline(true);
        context.route("**/*", route -> {
            if (url.equals(route.request().url())) route.fulfill(new Route.FulfillOptions()
                    .setContentType("text/html; charset=utf-8").setBody(html));
            else route.abort();
        });
        page.navigate(url);
        var row = new JobMatchCandidateEntity();
        row.setPlatform("boss");
        row.setJobUrl(url);
        if (scenario.startsWith("automatic-notice")) row.setSelectedBatchId("synthetic");
        try (var navigator = new BossChatNavigator(page)) {
            var guard = DeliverySafetyGuard.fromPreset("balanced", 2);
            navigator.monitorSelection(row, guard);
            boolean repeat = scenario.startsWith("repeat-");
            var chat = navigator.open(page.locator("a.btn-startchat:visible"), repeat, repeat, null, 1_500);
            assertEquals(accepted, chat != null);
            if (scenario.endsWith("-before-input") || "wrong-url-first".equals(scenario)) assertTrue(guard.isTripped());
            if (scenario.startsWith("automatic-notice")) {
                assertTrue(chat.platformGreetingSent());
                assertNull(chat.input(), "平台已代发，不能获得可再次输入的会话");
            }
            if (accepted && repeat) assertEquals("bound", chat.input().getAttribute("id"));
            if (scenario.startsWith("repeat-confirm"))
                assertEquals(accepted, page.evaluate("() => !!window.confirmed"));
            assertEquals(expectedEntries, page.evaluate("attempts"));
        }
    }

    @ParameterizedTest
    @CsvSource({"refused,true", "chat,false", "changed,false", "contradiction,false", "unknown,false", "verification,false",
            "second-input,false", "wrong-action,false", "outgoing,false", "changed-button,false", "transient-chat,false",
            "refusal-flash,false"})
    void selectedEntryRequiresBoundVisibleAndUnambiguousNoSend(String scenario, boolean definitive) {
        String url = "https://www.zhipin.com/job_detail/fixture.html";
        String html = """
                <div>工作经历与岗位不符，无法发起沟通</div>
                <div role="alert" hidden>登录失效</div>
                <a class="btn-startchat" onclick="enter()">立即沟通</a>
                <script>
                  function enter() {
                    const scenario = '%s';
                    const message = scenario === 'unknown' ? '请先阅读说明' : scenario === 'wrong-action'
                      ? '工作经历与岗位不符，无法投递简历' : '工作经历与岗位不符，无法发起沟通';
                    document.body.insertAdjacentHTML('beforeend', '<div role="alert">'+message+'</div>');
                    if (scenario === 'chat') document.body.insertAdjacentHTML('beforeend','<textarea class="input-area"></textarea>');
                    if (scenario === 'second-input') document.body.insertAdjacentHTML('beforeend',
                      '<textarea class="input-area" hidden></textarea><textarea class="input-area"></textarea>');
                    if (scenario === 'outgoing') document.body.insertAdjacentHTML('beforeend',
                      '<li class="message-item item-myself">已发消息</li>');
                    if (scenario === 'changed-button') document.querySelector('a').textContent = '继续沟通';
                    if (scenario === 'transient-chat') {
                      document.body.insertAdjacentHTML('beforeend','<textarea class="input-area"></textarea>');
                      setTimeout(() => document.querySelector('textarea').remove(), 230);
                    }
                    if (scenario === 'changed') history.replaceState(null,'','/job_detail/other.html');
                    if (scenario === 'contradiction') document.body.insertAdjacentHTML('beforeend','<div class="toast">投递成功</div>');
                    if (scenario === 'verification') document.body.insertAdjacentHTML('beforeend','<div class="toast">请完成安全验证</div>');
                    if (scenario === 'refusal-flash') setTimeout(() => {
                      const toast = document.createElement('div');
                      toast.className = 'toast';
                      toast.textContent = '请完成安全验证';
                      document.body.append(toast);
                      setTimeout(() => toast.remove(), 90);
                    }, 80);
                  }
                </script>
                """.formatted(scenario);
        context.setOffline(true);
        context.route("**/*", route -> {
            if (url.equals(route.request().url())) route.fulfill(new Route.FulfillOptions()
                    .setContentType("text/html; charset=utf-8").setBody(html));
            else route.abort();
        });
        page.navigate(url);
        var row = new JobMatchCandidateEntity();
        row.setPlatform("boss");
        row.setJobUrl(url);
        var guard = DeliverySafetyGuard.fromPreset("balanced", 2);
        try (var navigator = new BossChatNavigator(page)) {
            navigator.monitorSelection(row, guard);
            assertEquals(PlatformFeedback.Signal.CLEAR, PlatformFeedback.inspect(page, "boss"));
            if (definitive) assertThrows(PlatformFeedback.Refused.class,
                    () -> navigator.open(page.locator("a"), false, false, null, 3_000));
            else assertNull(navigator.open(page.locator("a"), false, false, null, 3_000));
            assertEquals(!definitive, guard.isTripped());
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"职位已关闭", "该岗位已关闭\n关闭", "该职位已下线\n我知道了"})
    void closingAFeedbackLayerIsNotPartOfThePostingStatus(String status) {
        page.setContent("<div role=\"alert\"></div>");
        page.locator("[role=alert]").evaluate("(el, status) => el.innerText = status", status);
        assertEquals(PlatformFeedback.Signal.CLOSED, PlatformFeedback.inspect(page, "boss"));
    }

    @ParameterizedTest
    @CsvSource({"51job,denied", "zhilian,denied", "51job,conflict", "zhilian,wrong-action",
            "51job,verification", "zhilian,unknown", "51job,success", "zhilian,success",
            "51job,silent", "zhilian,silent", "liepin,silent", "liepin,success", "liepin,irrelevant",
            "liepin,wrong-action", "liepin,denied"})
    void applicationFeedbackMustMatchTheSelectedAction(String platform, String scenario) {
        String url = switch (platform) {
            case "51job" -> "https://jobs.51job.com/shanghai/123.html";
            case "liepin" -> "https://www.liepin.com/job/100.shtml";
            default -> "https://www.zhaopin.com/jobdetail/abc123.htm";
        };
        String html = """
                <button onclick="apply(this)">申请职位</button>
                <script>
                  let attempts = 0;
                  const contact = '%s' === 'liepin';
                  if (contact) document.querySelector('button').textContent = '聊一聊';
                  function apply(button) {
                    attempts++;
                    const scenario = '%s';
                    if (scenario === 'silent') return;
                    if (scenario === 'irrelevant') {
                      document.body.insertAdjacentHTML('beforeend','<div contenteditable=true>无关正文</div>');
                      return;
                    }
                    const text = scenario === 'wrong-action' ? (contact ? '工作经历与岗位不符，无法投递简历' : '工作经历与岗位不符，无法发起沟通')
                      : scenario === 'success' ? (contact ? '已发起沟通' : '申请成功') : scenario === 'unknown' ? '请仔细阅读提示'
                      : contact ? '学历不符合该岗位要求，不能发起沟通' : '学历不符合该岗位要求，不能投递简历';
                    document.body.insertAdjacentHTML('beforeend', '<div role="alert">'+text+'</div>');
                    if (scenario === 'conflict') button.textContent = '已申请';
                    if (scenario === 'verification') document.title = '安全验证';
                  }
                </script>
                """.formatted(platform, scenario);
        context.setOffline(true);
        context.route("**/*", route -> {
            if (url.equals(route.request().url())) route.fulfill(new Route.FulfillOptions()
                    .setContentType("text/html; charset=utf-8").setBody(html));
            else route.abort();
        });
        page.navigate(url);
        var pool = mock(ResumeMatchService.class);
        var row = new JobMatchCandidateEntity();
        row.setId(1L);
        row.setPlatform(platform);
        row.setJobUrl(url);
        row.setSelectedBatchId("synthetic");
        var guard = DeliverySafetyGuard.fromPreset("balanced", 2);
        when(pool.reserveDelivery(platform, List.of(row))).thenReturn(
                new ResumeMatchService.DeliveryReservation("hold", java.util.Map.of()));
        when(pool.markCandidateAction(row)).thenReturn(true);
        boolean success = scenario.equals("success");
        boolean refused = scenario.equals("denied");
        assertEquals(success, DeliveryAttempt.clickSelected(pool, guard, row, () -> false, () -> true,
                page, page.locator("button"), () -> false));
        assertEquals(1, page.evaluate("attempts"));
        assertEquals(!success && !refused, guard.isTripped());
        verify(pool, times(refused ? 1 : 0)).finishRefused("hold", Reason.EDUCATION);
        verify(pool, times(success && !"liepin".equals(platform) ? 1 : 0)).noteSelectedSignal(row, Reason.APPLICATION);
        verify(pool, times(success ? 1 : 0)).markCandidateAction(row);
        verify(pool, times(success ? 1 : 0)).finishDelivery("hold");
        verify(pool, never()).cancelBeforeClick(any());
    }

    @Test void onlyVisibleExplicitPostingStatusCanCloseAJob() {
        page.setContent("<div class='job-sec-text'>该职位已关闭</div>"
                + "<div class='job-banner'><div class='job-status' hidden>职位已下线</div></div>"
                + "<a class='btn-startchat'>登录后沟通</a>");
        assertNull(Boss.closedStatus(page));
        page.locator(".job-status").evaluate("el => el.hidden=false");
        assertEquals("职位已下线", Boss.closedStatus(page));
        page.setContent("<a class='op-btn-chat' aria-disabled='true'> 该职位已关闭 </a>");
        assertEquals("该职位已关闭", Boss.closedStatus(page));
        page.setContent("<div class='job-banner'><span class='job-status'>暂时加载失败</span></div>");
        assertNull(Boss.closedStatus(page));
        assertEquals("id_9-a", Boss.extractEncryptId("https://www.zhipin.com/job_detail/id_9-a.html?ref=fixture"));
        assertNull(Boss.extractEncryptId("https://other.test/job_detail/id_9-a.html"));
        assertNull(Boss.extractEncryptId("https://www.zhipin.com/job_detail/../other.html"));
    }

    void fixture(boolean popup, boolean showModal, boolean navigate, boolean showInput) {
        String target = popup ? "window.open('/chat', '_blank')" : "location.href='/chat'";
        String go = navigate ? "setTimeout(()=>{" + target + "},200)" : "";
        String modal = """
                <div id="confirm-dialog" class="greet-boss-dialog">
                  <div class="greet-boss-layer"></div><div class="greet-boss-container">
                  <div class="greet-boss-header"><h3>已向BOSS发送消息</h3></div>
                  <div class="greet-boss-body"><p class="greet-con">测试消息</p></div>
                  <div class="greet-boss-footer"><a href="javascript:;" class="default-btn cancel-btn">留在此页</a>
                    <a href="javascript:;" class="default-btn sure-btn" id="continue" onclick="document.querySelector('#confirm-dialog').remove();%s">继续沟通</a>
                  </div></div>
                </div>
                """.formatted(go);
        // 弹框确认后，原页面下方也有可见输入框；必须等新聊天页，不能使用它。
        String onclick = showModal
                ? "setTimeout(()=>{document.querySelector('#modal').innerHTML=" + quote(modal)
                    + ";document.querySelector('#old-input').style.display='block'},100)"
                : go;
        String job = "<button id='job-button' onclick=\"" + onclick.replace("&", "&amp;").replace("\"", "&quot;")
                + "\">继续沟通</button><div id='modal'></div>"
                + "<textarea class='input-area' id='old-input' style='display:none'></textarea>";
        String chat = showInput
                ? "<p>新的聊天页面</p><div id='mount'></div><script>setTimeout(()=>{document.querySelector('#mount').innerHTML=\"<textarea class='input-area' id='new-input'></textarea>\"},150)</script>"
                : "<p>聊天页还没加载出输入框</p>";
        context.route("http://getjobs.test/**", route -> route.fulfill(new Route.FulfillOptions()
                .setContentType("text/html; charset=utf-8")
                .setBody(route.request().url().endsWith("/chat") ? chat : job)));
        page.navigate("http://getjobs.test/job");
    }

    static String quote(String text) {
        return org.json.JSONObject.quote(text);
    }

    @Test void firstContactCanStillUseInlineChatWithoutNavigation() {
        page.setContent("<button id='start' onclick=\"document.querySelector('#mount').innerHTML=&#34;&lt;textarea class='input-area'&gt;&lt;/textarea&gt;&#34;\">立即沟通</button><div id='mount'></div>");
        try (var navigator = new BossChatNavigator(page)) {
            var chat = navigator.open(page.locator("#start"), false, false, null, 3_000);
            assertNotNull(chat);
            assertFalse(chat.repeat());
            assertEquals(page, chat.page());
        }
    }

    @ParameterizedTest
    @CsvSource({"false,true", "true,true", "false,false", "true,false"})
    void entersReadyChatInSameTabOrPopup(boolean popup, boolean modal) {
        fixture(popup, modal, true, true);
        try (var navigator = new BossChatNavigator(page)) {
            var chat = navigator.open(page.locator("#job-button"), true, true, null, 5_000);
            assertNotNull(chat);
            assertTrue(chat.repeat());
            assertEquals("http://getjobs.test/chat", chat.page().url());
            assertEquals("new-input", chat.input().getAttribute("id"));
            assertEquals(popup, chat.page() != page);
        }
        assertTrue(context.pages().isEmpty());
    }

    @Test void firstContactWithPlatformSentNoticeMustNotChangeIntoRepeatChat() {
        fixture(false, true, true, true);
        try (var navigator = new BossChatNavigator(page)) {
            assertNull(navigator.open(page.locator("#job-button"), false, true, null, 5_000));
            assertTrue(page.locator("#confirm-dialog").isVisible());
            assertEquals("http://getjobs.test/job", page.url());
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"plain-dialog", "status-message", "unbound",
            "wrong-job", "wrong-header", "unclear", "limit", "verification", "outgoing", "pulse", "popup",
            "duplicated", "in-history", "late-conflict", "before-click", "late-outgoing", "modal-limit",
            "transient-conflict", "changed-receipt"})
    void firstContactOnlyAcceptsANewBoundReceiptWithoutConflicts(String kind) {
        if (!"unbound".equals(kind)) {
            context.setOffline(true);
            context.route("**/*", route -> route.fulfill(new Route.FulfillOptions().setBody("<html></html>")));
            page.navigate("https://www.zhipin.com/job_detail/fixture.html");
        }
        page.setContent("""
                <button id="start" onclick="openChat()">立即沟通</button>
                <script>
                  const kind = '%s';
                  const receipt = '<div role="alert">已向BOSS发送消息</div>';
                  const add = html => document.body.insertAdjacentHTML('beforeend', html);
                  if (kind === 'before-click') document.querySelector('button').onmousedown = () => add(receipt);
                  function openChat() {
                    const text = kind === 'plain-dialog'
                      ? '<div><strong>已向BOSS发送消息</strong><span>留在此页</span><button onclick="window.clicked=true">继续沟通</button></div>'
                      : kind === 'unclear' ? '<div role="alert"><span>留在此页</span>继续沟通</div>'
                      : kind === 'in-history' ? '<div class="message-item">'+receipt+'</div>'
                      : kind === 'modal-limit' ? '<div class="greet-boss-dialog"><div class="greet-boss-header">'
                        + '<h3>已向BOSS发送消息</h3></div><p class="greet-con">请完成安全验证</p>'
                        + '<div class="greet-boss-footer">留在此页 继续沟通</div></div>'
                      : kind === 'before-click' ? '' : receipt;
                    add(text+'<textarea class="input-area"></textarea>');
                    if (kind === 'wrong-job') history.replaceState(null, '', '/job_detail/other.html');
                    if (kind === 'wrong-header') add('<div class="chat-header"><a href="/job_detail/other.html">其他岗位</a></div>');
                    if (kind === 'limit') add('<div class="toast">今日次数已用完</div>');
                    if (kind === 'verification') document.title = '安全验证';
                    if (kind === 'outgoing') add('<div class="message-item item-myself">本人已发送</div>');
                    if (kind === 'duplicated') add(receipt);
                    if (kind === 'popup') window.open('about:blank');
                    if (kind === 'pulse') setTimeout(() => document.querySelector('[role=alert]').remove(), 120);
                    if (kind === 'late-conflict') setTimeout(() => add('<div class="toast">请完成验证</div>'), 120);
                    if (kind === 'transient-conflict') setTimeout(() => {
                      add('<div class="toast">请完成验证</div>');
                      setTimeout(() => document.querySelector('.toast').remove(), 70);
                    }, 80);
                    if (kind === 'changed-receipt') setTimeout(() => {
                      const layer = document.querySelector('[role=alert]');
                      layer.textContent = '发送失败';
                      setTimeout(() => layer.textContent = '已向BOSS发送消息', 70);
                    }, 80);
                    if (kind === 'late-outgoing') setTimeout(() => {
                      add('<div class="message-item item-myself">发送中</div>');
                      setTimeout(() => document.querySelector('.item-myself').remove(), 70);
                    }, 80);
                  }
                </script>
                """.formatted(kind));
        try (var navigator = new BossChatNavigator(page)) {
            var chat = navigator.open(page.locator("#start"), false, true, null, 1500);
            if ("status-message".equals(kind)) {
                assertNotNull(chat);
                assertTrue(chat.platformGreetingSent());
                assertNull(chat.input());
            } else {
                assertNull(chat);
            }
            assertEquals(1, page.locator("textarea").count());
            assertNotEquals(true, page.evaluate("() => window.clicked === true"));
        }
    }

    @ParameterizedTest
    @CsvSource({"sent,1,true", "multiple,0,false", "limit,1,false", "status-limit,1,false", "protected,0,false"})
    void automaticEntryHonorsProtectionAndOnlySettlesAnExplicitReceipt(String scenario, int clicks, boolean settled) {
        String url = "https://www.zhipin.com/job_detail/fixture.html";
        var events = new ArrayList<String>();
        context.setOffline(true);
        context.route("**/*", route -> {
            if (!url.equals(route.request().url())) {
                route.abort();
                return;
            }
            String entry = "<a class='btn-startchat' onclick='enter()'>立即沟通</a>";
            route.fulfill(new Route.FulfillOptions().setContentType("text/html; charset=utf-8").setBody(
                    entry.repeat("multiple".equals(scenario) ? 2 : 1) + """
                    <script>function enter() {
                      console.log('entry');
                      document.body.insertAdjacentHTML('beforeend', '<div role="%s">%s</div>');
                    }</script>
                    """.formatted("status-limit".equals(scenario) ? "status" : "alert",
                            scenario.endsWith("limit") ? "今日次数已达上限" : "已向BOSS发送消息")));
        });
        recordPageActions(page, events);
        page.navigate(url);
        var pool = mock(ResumeMatchService.class);
        var images = mock(BossResumeImageService.class);
        var worker = new Boss(mock(BossService.class), null, images);
        ReflectionTestUtils.setField(worker, "resumeMatchService", pool);
        var settings = new BossConfig();
        settings.setEnableAI(false);
        settings.setSayHi("本地问候");
        settings.setSendImgResume(true);
        worker.setConfig(settings);
        var row = new JobMatchCandidateEntity();
        row.setId(9L);
        row.setPlatform("boss");
        row.setDelivered(0);
        row.setJobUrl(url);
        when(pool.protectedFromAutomaticDelivery(9L)).thenReturn("protected".equals(scenario));
        when(pool.reserveDelivery("boss", List.of(row)))
                .thenReturn(new ResumeMatchService.DeliveryReservation("hold", java.util.Map.of()));
        when(pool.markCandidateAction(row)).thenReturn(true);
        try (var waits = mockStatic(PlaywrightUtil.class); var pacer = mockStatic(HumanBehaviorPacer.class)) {
            Boolean result = ReflectionTestUtils.invokeMethod(worker, "deliverOnDetailPage", "合成", new Job(), url, null, page, row);
            assertEquals(settled, result);
            pacer.verify(() -> HumanBehaviorPacer.typeGreetingNaturally(any(), any(), anyString(), any()), never());
        }
        assertEquals(clicks == 0 ? List.of() : List.of("entry"), events);
        verify(pool, times(clicks)).reserveDelivery("boss", List.of(row));
        verify(pool, times(settled ? 1 : 0)).markCandidateAction(row);
        verify(pool, times(settled ? 1 : 0)).finishDelivery("hold");
        verify(pool, never()).cancelBeforeClick(any());
        verifyNoInteractions(images);
        if (scenario.endsWith("limit")) assertTrue(worker.report("deliver", null).stopReason().contains("次数限制"));
        if (settled) assertNull(worker.report("deliver", null).stopReason());
    }

    private record BatchFixture(Boss worker, List<JobMatchCandidateEntity> rows) {}

    private BatchFixture selectedBatch(ResumeMatchService pool, BossResumeImageService images, int count) {
        var worker = new Boss(mock(BossService.class), null, images);
        ReflectionTestUtils.setField(worker, "resumeMatchService", pool);
        when(pool.createSafetyGuard(null)).thenReturn(new DeliverySafetyGuard(count + 1, count + 1, 0, 0, 3));
        worker.setPage(page);
        var settings = new BossConfig();
        settings.setEnableAI(false);
        settings.setSendImgResume(true);
        worker.setConfig(settings);
        worker.prepare();
        var rows = new ArrayList<JobMatchCandidateEntity>();
        for (long i = 1; i <= count; i++) {
            var row = new JobMatchCandidateEntity();
            row.setId(i);
            row.setJobUrl("https://www.zhipin.com/job_detail/test" + i + ".html");
            row.setPlatform("boss");
            row.setDecision("MATCH");
            row.setDelivered(0);
            row.setSelectedBatchId("synthetic");
            row.setGreetingDraft("未发出的个人草稿");
            row.setDeliveryReview(new JobMatchCandidateEntity.DeliveryReview("f".repeat(64), "个人问候" + i, null,
                    "resume.png", 3, "a".repeat(64), null));
            rows.add(row);
            when(pool.isSelectionCurrent(row)).thenReturn(true);
            when(pool.reserveDelivery("boss", List.of(row)))
                    .thenReturn(new ResumeMatchService.DeliveryReservation("hold" + i, java.util.Map.of()));
            when(pool.markCandidateAction(row)).thenReturn(true);
        }
        when(pool.findCandidatesByIds(rows.stream().map(JobMatchCandidateEntity::getId).toList())).thenReturn(rows);
        when(pool.isAttachmentCurrent(any())).thenReturn(true);
        return new BatchFixture(worker, rows);
    }

    @ParameterizedTest
    @CsvSource({"multiline,complete", "hidden-button,complete", "late-text,complete", "late-image,complete",
            "two-buttons,defer", "nested-refusal,refused", "nested-risk,stop", "independent-layers,stop",
            "wrong-job,stop", "two-jobs,stop", "competing-text,stop-text", "switched-record,stop-text",
            "switched-input,stop-text", "switched-empty,stop-text", "multiline-lf,complete",
            "other-panel-send,stop", "other-panel-upload,stop-text", "same-panel,complete", "rich-text,complete",
            "replaced-placeholder,stop-text", "failed-placeholder,stop-text", "early-picture,stop-text"})
    void selectedBatchWaitsOnlyForTheBoundActionAndContinuesSafeJobs(String scenario, String outcome) throws Exception {
        var pool = mock(ResumeMatchService.class);
        var images = mock(BossResumeImageService.class);
        when(images.snapshot()).thenReturn(java.util.Optional.of(new BossResumeImageService.ImageSnapshot(
                "resume.png", "image/png", new byte[]{1, 2, 3}, "a".repeat(64))));
        var batch = selectedBatch(pool, images, 2);
        var rows = batch.rows();
        var first = rows.getFirst();
        var message = switch (scenario) {
            case "multiline" -> "您好，\r\n这是第二行";
            case "multiline-lf", "rich-text" -> "您好，\n这是第二行";
            default -> "个人问候1";
        };
        boolean textOnly = "switched-record".equals(scenario) || "switched-empty".equals(scenario);
        first.setDeliveryReview(new JobMatchCandidateEntity.DeliveryReview("f".repeat(64), message, null,
                textOnly ? null : "resume.png", textOnly ? 0 : 3, textOnly ? null : "a".repeat(64), null));
        when(pool.selectionSettled(anyList())).thenReturn(true);
        var events = new ArrayList<String>();
        context.setOffline(true);
        recordBatchActions(events);
        context.route("**/*", route -> {
            var row = rows.stream().filter(r -> r.getJobUrl().equals(route.request().url())).findFirst();
            if (row.isEmpty()) { route.abort(); return; }
            route.fulfill(new Route.FulfillOptions().setContentType("text/html; charset=utf-8").setBody("""
                    <a class="btn-startchat" onclick="enter()">立即沟通</a>
                    <script>
                    const id = %d, mode = id === 1 ? '%s' : 'normal';
                    const show = html => document.body.insertAdjacentHTML('beforeend', html);
                    function enter() {
                      console.log('entry:'+id);
                      if (mode.startsWith('nested-') || mode === 'independent-layers') {
                        const msg = '工作经历与该岗位不符，无法发起沟通';
                        const inner = '<div class="dialog-content">'+msg+'</div>';
                        if (mode === 'independent-layers') show(inner+inner);
                        else show('<div class="dialog-wrap"><div class="dialog-container">'+inner
                          + (mode === 'nested-risk' ? '<span>请完成安全验证</span>' : '')+'</div></div>');
                        return;
                      }
                      const link = '<div class="chat-header"><a href="/job_detail/test1.html">本岗</a></div>';
                      if (mode === 'wrong-job') show(link.replace('test1','other'));
                      if (mode === 'two-jobs') show(link+link);
                      if (mode.endsWith('-button') || mode === 'two-buttons')
                        show('<button class="btn-send" '+(mode === 'two-buttons' ? '' : 'hidden')+' onclick="console.log(0)">旧按钮</button>');
                      show('<textarea class="input-area"></textarea><ul class="chat-record"></ul>'
                        + '<button class="btn-send" onclick="greet()">发送</button>'
                        + '<div aria-label="发送图片"><input type="file" hidden onchange="upload()"></div>');
                      if (mode.includes('panel')) {
                        show('<section class="chat-window"></section><section class="chat-window"></section>');
                        const [here, other] = document.querySelectorAll('.chat-window');
                        here.append(document.querySelector('textarea'), document.querySelector('.chat-record'));
                        (mode === 'other-panel-send' ? other : here).append(document.querySelector('.btn-send'));
                        (mode === 'other-panel-upload' ? other : here).append(document.querySelector('[aria-label="发送图片"]'));
                      }
                      if (mode === 'rich-text') document.querySelector('textarea').outerHTML =
                        '<div id="chat-input" class="chat-input" style="min-height:24px" contenteditable="true"></div>';
                      document.querySelector('textarea, #chat-input').onkeydown = e => {
                        if (e.key === 'Enter') { e.preventDefault(); console.log('early-enter'); greet(); }
                      };
                    }
                    function add(text) {
                      const li = document.createElement('li');
                      li.className = 'message-item item-myself';
                      li.innerHTML = '<div class="message-content" style="white-space:pre-wrap"></div>';
                      li.firstChild.textContent = text;
                      document.querySelector('.chat-record').append(li);
                      return li;
                    }
                    function greet() {
                      const input = document.querySelector('textarea, #chat-input');
                      const text = input.value ?? input.innerText;
                      console.log('text:'+text);
                      if (mode === 'competing-text') add('另一条本人消息');
                      if (mode.endsWith('-placeholder') || mode === 'late-text') {
                        const li = add('');
                        li.classList.add('sending');
                        window.paint = () => {
                          if (mode === 'replaced-placeholder') { li.remove(); add(text); return; }
                          li.classList.remove('sending');
                          if (mode === 'failed-placeholder') li.classList.add('send-fail');
                          li.firstChild.textContent = text;
                        };
                        return;
                      }
                      if (mode === 'switched-input' || mode === 'switched-empty') {
                        document.querySelector('textarea').hidden = true;
                        show('<textarea class="input-area"></textarea>');
                      }
                      if (mode !== 'switched-empty') add(text);
                      if (mode === 'early-picture') add('').firstChild.innerHTML = '<img>';
                      const list = document.querySelector('.chat-record');
                      if (mode === 'switched-record' || mode === 'switched-empty') list.replaceWith(list.cloneNode(true));
                    }
                    function upload() {
                      console.log('image:'+id);
                      const li = add('');
                      if (mode === 'late-image') {
                        li.classList.add('uploading');
                        window.paint = () => { li.classList.remove('uploading'); li.firstChild.innerHTML = '<img>'; };
                      } else li.firstChild.innerHTML = '<img>';
                    }
                    </script>
                    """.formatted(row.get().getId(), scenario)));
        });
        // 保留真实输入和发送事件。仅去掉休息时间，在下一次轮询前填充同一节点，不依赖机器速度。
        try (var waits = mockStatic(PlaywrightUtil.class); var pacer = mockStatic(HumanBehaviorPacer.class, CALLS_REAL_METHODS)) {
            pacer.when(() -> HumanBehaviorPacer.sampleHumanDelayMillis(anyLong(), anyLong())).thenReturn(0L);
            waits.when(() -> PlaywrightUtil.sleep(1)).thenAnswer(call -> {
                for (Page tab : context.pages()) if (tab != page)
                    tab.evaluate("() => { window.paint?.(); delete window.paint; }");
                return null;
            });
            batch.worker().deliverCandidates(rows);
        }
        var report = batch.worker().report("selected", null);
        var expected = new ArrayList<>(List.of("entry:1"));
        boolean complete = "complete".equals(outcome);
        if (complete || "stop-text".equals(outcome)) expected.add("text:" + message.replace("\r\n", "\n"));
        if (complete) expected.add("image:1");
        if (!outcome.startsWith("stop")) expected.addAll(List.of("entry:2", "text:个人问候2", "image:2"));
        assertEquals(expected, events, report.toString());
        assertEquals(outcome.startsWith("stop"), report.stopReason() != null, report.toString());
        assertEquals(complete ? 2 : outcome.startsWith("stop") ? 0 : 1, report.imageConfirmed());
        verify(pool, times(complete ? 1 : 0)).finishDelivery("hold1");
        verify(pool, times("defer".equals(outcome) ? 1 : 0)).deferDelivery("hold1", Reason.ENTRY_UNVERIFIED, first);
        verify(pool, times("refused".equals(outcome) ? 1 : 0)).finishRefused("hold1", Reason.EXPERIENCE);
        verify(pool, times(outcome.startsWith("stop") ? 0 : 1)).finishDelivery("hold2");
        verify(pool, never()).cancelBeforeClick(any());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void selectedBatchKeepsMovingUntilAnAccountGateAndSendsOnlyTheConfirmedMaterials(boolean flashAfterText) throws Exception {
        var pool = mock(ResumeMatchService.class);
        var images = mock(BossResumeImageService.class);
        when(images.snapshot()).thenReturn(java.util.Optional.of(new BossResumeImageService.ImageSnapshot(
                "resume.png", "image/png", new byte[]{1, 2, 3}, "a".repeat(64))));
        var batch = selectedBatch(pool, images, 5);
        var rows = batch.rows();
        var deferred = new ArrayList<String>();
        doAnswer(call -> deferred.add(call.getArgument(0) + ":" + call.getArgument(1)))
                .when(pool).deferDelivery(anyString(), any(), any());
        when(pool.selectionSettled(anyList())).thenAnswer(call -> {
            var row = call.<List<JobMatchCandidateEntity>>getArgument(0).getFirst();
            return deferred.stream().anyMatch(record -> record.startsWith("hold" + row.getId() + ":"));
        });
        var events = new ArrayList<String>();
        context.setOffline(true);
        recordBatchActions(events);
        context.route("**/*", route -> {
            var id = rows.stream().filter(row -> row.getJobUrl().equals(route.request().url()))
                    .map(JobMatchCandidateEntity::getId).findFirst();
            if (id.isEmpty()) { route.abort(); return; }
            route.fulfill(new Route.FulfillOptions().setContentType("text/html; charset=utf-8").setBody("""
                    <a class="btn-startchat" onclick="enter()">立即沟通</a><div id="mount"></div>
                    <script>
                    const id = %d, flashAfterText = %b;
                    function enter() {
                      console.log('entry:'+id);
                      if (id === 4 && !flashAfterText) {
                        document.body.insertAdjacentHTML('beforeend','<div role="alert">请完成安全验证</div>');
                        return;
                      }
                      document.querySelector('#mount').innerHTML = '<textarea class="input-area"></textarea>'
                        + '<div class="chat-record"></div><button class="btn-send" onclick="send()">发送</button>'
                        + '<div aria-label="发送图片"><input type="file" onchange="upload()"></div>';
                      if (id === 1) add('已存在的本人消息');
                    }
                    function add(value) {
                      document.querySelector('.chat-record').insertAdjacentHTML('beforeend',
                        '<li class="message-item item-myself"><div class="message-content">'+value+'</div></li>');
                    }
                    function send() {
                      const value = document.querySelector('textarea').value;
                      console.log('text:'+value);
                      if (id === 4 && flashAfterText) {
                        const gate = document.createElement('div');
                        gate.setAttribute('role', 'alert');
                        gate.textContent = '请完成安全验证';
                        document.body.append(gate);
                        setTimeout(() => gate.remove(), 200);
                        return;
                      }
                      if (id !== 2) add(value);
                    }
                    function upload() { console.log('image:'+id); add('<img>'); }
                    </script>
                    """.formatted(id.get(), flashAfterText)));
        });
        try (var waits = mockStatic(PlaywrightUtil.class); var pacer = mockStatic(HumanBehaviorPacer.class)) {
            pacer.when(() -> HumanBehaviorPacer.typeGreetingNaturally(any(), any(), anyString(), any()))
                    .thenAnswer(call -> { call.<Locator>getArgument(1).fill(call.getArgument(2)); return null; });
            // 文字已点击时保留其操作记录，但只有第 3 岗可完成本次占位。
            assertEquals(flashAfterText ? 2 : 1, batch.worker().deliverCandidates(rows));
        }
        assertEquals(List.of("hold1:ENTRY_UNVERIFIED", "hold2:TEXT_UNVERIFIED"), deferred);
        var expected = new ArrayList<>(List.of("entry:1", "entry:2", "text:个人问候2", "entry:3", "text:个人问候3",
                "image:3", "entry:4"));
        if (flashAfterText) expected.add("text:个人问候4");
        assertEquals(expected, events);
        verify(pool).finishDelivery("hold3");
        verify(pool, times(1)).finishDelivery(anyString());
        verify(pool, never()).checkSelectedItem(rows.getLast());
        verify(pool, never()).cancelBeforeClick(any());
        assertNotNull(batch.worker().report("selected", null).stopReason());
        assertEquals(1, batch.worker().report("selected", null).imageConfirmed());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"visible", "same-turn", "wrapper", "notice",
            "detached-progress", "nested-notice", "cleared-notice", "class-pulse", "class-on-input",
            "class-detached", "class-removed-on-input"})
    void selectedBatchDefersAnUnconfirmedOwnMessageAndContinuesTheNext(String scenario) {
        var pool = mock(ResumeMatchService.class);
        var batch = selectedBatch(pool, mock(BossResumeImageService.class), 2);
        var rows = batch.rows();
        rows.getLast().setDeliveryReview(new JobMatchCandidateEntity.DeliveryReview(
                "f".repeat(64), "个人问候2", null, null, 0, null, null));
        when(pool.selectionSettled(anyList())).thenReturn(true);
        var events = new ArrayList<String>();
        context.setOffline(true);
        recordBatchActions(events);
        context.route("**/*", route -> {
            var id = rows.stream().filter(row -> row.getJobUrl().equals(route.request().url()))
                    .map(JobMatchCandidateEntity::getId).findFirst();
            if (id.isEmpty()) { route.abort(); return; }
            route.fulfill(new Route.FulfillOptions().setContentType("text/html; charset=utf-8").setBody("""
                    <a class="btn-startchat" onclick="enter()">立即沟通</a>
                    <script>
                    const id = %d;
                    function enter() {
                      console.log('entry:'+id);
                      if (id === 1) {
                        const scenario = '%s';
                        const own = '<li class="message-item item-myself">平台发送状态不明</li>';
                        if (scenario.startsWith('class-')) {
                          document.body.insertAdjacentHTML('beforeend', '<textarea class="input-area"></textarea>'
                            + '<div class="chat-record"><span></span></div><button class="btn-send" onclick="send()">发送</button>');
                          const pulse = () => {
                            const icon = document.querySelector('.chat-record span');
                            icon.classList.add('sending');
                            if (scenario !== 'class-removed-on-input') icon.classList.remove('sending');
                            if (scenario === 'class-detached' || scenario === 'class-removed-on-input') icon.remove();
                          };
                          if (scenario.endsWith('on-input')) document.querySelector('textarea').oninput = pulse;
                          else pulse();
                          return;
                        } else if (scenario === 'detached-progress') {
                          document.body.insertAdjacentHTML('beforeend', '<div class="chat-record"></div>');
                          const record = document.body.lastElementChild;
                          record.insertAdjacentHTML('beforeend','<span class="sending">发送中</span>');
                          record.lastElementChild.remove();
                          record.remove();
                        } else if (scenario === 'cleared-notice') {
                          document.body.insertAdjacentHTML('beforeend', '<strong>等待中</strong>');
                          const label = document.body.lastElementChild.firstChild;
                          label.data = '已向 BOSS 发送消息';
                          label.data = '继续浏览';
                        } else {
                          document.body.insertAdjacentHTML('beforeend', scenario === 'wrapper'
                            ? '<ul class="chat-record">'+own+'</ul>' : scenario === 'notice'
                            ? '<strong>已向 BOSS 发送消息</strong>' : scenario === 'nested-notice'
                            ? '<div><strong>已向 BOSS 发送消息</strong><span>知道了</span></div>' : own);
                          if (scenario === 'visible') return;
                          document.body.lastElementChild.remove();
                        }
                      }
                      document.body.insertAdjacentHTML('beforeend','<textarea class="input-area"></textarea>'
                        + '<div class="chat-record"></div><button class="btn-send" onclick="send()">发送</button>');
                    }
                    function send() {
                      const input = document.querySelector('textarea');
                      document.querySelector('.chat-record').insertAdjacentHTML('beforeend',
                        '<li class="message-item item-myself"><div class="message-content">'+input.value+'</div></li>');
                      console.log('text:'+input.value);
                    }
                    </script>
                    """.formatted(id.get(), scenario)));
        });
        try (var waits = mockStatic(PlaywrightUtil.class); var pacer = mockStatic(HumanBehaviorPacer.class)) {
            pacer.when(() -> HumanBehaviorPacer.typeGreetingNaturally(any(), any(), anyString(), any()))
                    .thenAnswer(call -> { call.<Locator>getArgument(1).fill(call.getArgument(2)); return null; });
            int delivered = batch.worker().deliverCandidates(rows);
            assertEquals(1, delivered, batch.worker().report("selected", null).toString());
        }
        assertEquals(List.of("entry:1", "entry:2", "text:个人问候2"), events);
        verify(pool).deferDelivery("hold1", Reason.ENTRY_UNVERIFIED, rows.getFirst());
        verify(pool).finishDelivery("hold2");
        verify(pool, never()).deferDelivery("hold2", Reason.ENTRY_UNVERIFIED, rows.getLast());
        assertNull(batch.worker().report("selected", null).stopReason());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"missing", "extra-label", "existing-input", "missing-page", "no-ai"})
    void selectedBatchContinuesWhenAJobHasNoUsableChatEntryBeforeSending(String scenario) throws Exception {
        var pool = mock(ResumeMatchService.class);
        var batch = selectedBatch(pool, mock(BossResumeImageService.class), 2);
        var rows = batch.rows();
        if ("no-ai".equals(scenario)) {
            rows.forEach(row -> {
                row.setDecision("NO_AI");
                row.setScore(0);
            });
            when(pool.isManualReviewCandidate(any())).thenCallRealMethod();
            when(pool.findCandidatesByIds(List.of(1L, 2L))).thenReturn(List.of());
            when(pool.findCandidatesByIds(List.of(1L, 2L), true)).thenReturn(rows);
        }
        rows.getLast().setDeliveryReview(new JobMatchCandidateEntity.DeliveryReview(
                "f".repeat(64), "个人问候2", null, null, 0, null, null));
        var settlementChecks = new java.util.concurrent.atomic.AtomicInteger();
        when(pool.deferBeforeAttempt(rows.getFirst())).thenReturn(true);
        when(pool.selectionSettled(anyList())).thenAnswer(call ->
                settlementChecks.incrementAndGet() > 1);
        var events = new ArrayList<String>();
        context.setOffline(true);
        recordBatchActions(events);
        context.route("**/*", route -> {
            var id = rows.stream().filter(row -> row.getJobUrl().equals(route.request().url()))
                    .map(JobMatchCandidateEntity::getId).findFirst();
            if (id.isEmpty()) { route.abort(); return; }
            String body = id.get() == 1L ? switch (scenario) {
                case "extra-label" -> "<a class='btn-startchat' onclick='console.log(1)'>立即沟通（在线）</a>";
                case "existing-input" -> "<a class='btn-startchat' onclick='console.log(1)'>立即沟通</a>"
                        + "<textarea class='input-area'></textarea>";
                default -> "<div class='job-sec-text'>岗位职责说明</div>";
            } : """
                    <a class="btn-startchat" onclick="enter()">立即沟通</a>
                    <script>
                    function enter() {
                      console.log('entry:2');
                      document.body.insertAdjacentHTML('beforeend','<textarea class="input-area"></textarea>'
                        + '<div class="chat-record"></div><button class="btn-send" onclick="send()">发送</button>');
                    }
                    function send() {
                      const input = document.querySelector('textarea');
                      console.log('text:'+input.value);
                      document.querySelector('.chat-record').insertAdjacentHTML('beforeend',
                        '<li class="message-item item-myself"><div class="message-content">'+input.value+'</div></li>');
                    }
                    </script>
                    """;
            route.fulfill(new Route.FulfillOptions().setContentType("text/html; charset=utf-8")
                    .setStatus(id.get() == 1L && "missing-page".equals(scenario) ? 404 : 200)
                    .setBody("<html><body>" + body + "</body></html>"));
        });
        try (var waits = mockStatic(PlaywrightUtil.class); var pacer = mockStatic(HumanBehaviorPacer.class)) {
            pacer.when(() -> HumanBehaviorPacer.typeGreetingNaturally(any(), any(), anyString(), any()))
                    .thenAnswer(call -> { call.<Locator>getArgument(1).fill(call.getArgument(2)); return null; });
            assertEquals(1, batch.worker().deliverCandidates(rows), batch.worker().report("selected", null).toString());
        }
        assertEquals(List.of("entry:2", "text:个人问候2"), events);
        verify(pool, never()).reserveDelivery("boss", List.of(rows.getFirst()));
        verify(pool).reserveDelivery("boss", List.of(rows.getLast()));
        verify(pool).deferBeforeAttempt(rows.getFirst());
        assertEquals(2, settlementChecks.get(), "先识别本岗未结算，再确认隔离后已结算");
        assertNull(batch.worker().report("selected", null).stopReason());
    }

    @ParameterizedTest
    @CsvSource({"LIMIT,额度,false", "RESTRICTED,验证,false", "UNKNOWN,平台反馈,false", "READ_FAILURE,状态无法核实,false",
            "LIMIT,额度,true", "RESTRICTED,验证,true", "UNKNOWN,平台反馈,true"})
    void selectedEntryKeepsFirstPreflightRiskEvenIfNextReadIsClear(String kind, String expected, boolean afterReserve) {
        var pool = mock(ResumeMatchService.class);
        var batch = selectedBatch(pool, mock(BossResumeImageService.class), 2);
        var row = batch.rows().getFirst();
        var armed = new AtomicBoolean();
        var observed = new AtomicBoolean();
        var events = new ArrayList<String>();
        context.setOffline(true);
        recordBatchActions(events);
        context.route("**/*", route -> route.fulfill(new Route.FulfillOptions().setContentType("text/html; charset=utf-8")
                .setBody("<a class='btn-startchat' onclick='console.log(1)'>立即沟通</a>")));
        // Inject the warning once, on either side of the reservation boundary.
        var hold = new ResumeMatchService.DeliveryReservation("hold1", java.util.Map.of());
        when(pool.reserveDelivery("boss", List.of(row))).thenAnswer(call -> {
            armed.set(true);
            return hold;
        });
        when(pool.isSelectionCurrent(row)).thenAnswer(call -> {
            if (!afterReserve && context.pages().size() > 1) armed.set(true);
            return true;
        });
        try (var waits = mockStatic(PlaywrightUtil.class); var pacer = mockStatic(HumanBehaviorPacer.class);
             var feedback = mockStatic(PlatformFeedback.class, call -> {
                 if ("inspect".equals(call.getMethod().getName()) && armed.get() && observed.compareAndSet(false, true)) {
                     if ("READ_FAILURE".equals(kind)) throw new PlaywrightException("private-fixture");
                     return PlatformFeedback.Signal.valueOf(kind);
                 }
                 return call.callRealMethod();
             })) {
            assertEquals(0, batch.worker().deliverCandidates(batch.rows()));
        }
        assertTrue(observed.get());
        var stop = batch.worker().report("selected", null).stopReason();
        assertTrue(stop != null && stop.contains(expected) && !stop.contains("private-fixture"), stop);
        assertTrue(events.isEmpty(), events.toString());
        verify(pool, times(afterReserve ? 1 : 0)).reserveDelivery(any(), any());
        verify(pool, times(afterReserve ? 1 : 0)).cancelBeforeClick(hold);
        verify(pool, never()).deferBeforeAttempt(any());
        verify(pool, never()).skipSelected(any(), any());
        verify(pool, never()).checkSelectedItem(batch.rows().getLast());
    }

    @Test void selectedEntryDisappearingAfterReservationDoesNotConsumeQuota() {
        var pool = mock(ResumeMatchService.class);
        var batch = selectedBatch(pool, mock(BossResumeImageService.class), 2);
        var row = batch.rows().getFirst();
        var events = new ArrayList<String>();
        context.setOffline(true);
        recordBatchActions(events);
        context.route("**/*", route -> route.fulfill(new Route.FulfillOptions().setContentType("text/html; charset=utf-8")
                .setBody("<a class='btn-startchat' onclick='console.log(1)'>立即沟通</a>")));
        var hold = new ResumeMatchService.DeliveryReservation("hold1", java.util.Map.of());
        var reserved = new AtomicBoolean();
        when(pool.reserveDelivery("boss", List.of(row))).thenAnswer(call -> { reserved.set(true); return hold; });
        when(pool.isSelectionCurrent(row)).thenAnswer(call -> {
            if (reserved.getAndSet(false)) context.pages().getLast().locator("a").evaluate("el => el.remove()");
            return true;
        });
        try (var waits = mockStatic(PlaywrightUtil.class)) {
            assertEquals(0, batch.worker().deliverCandidates(batch.rows()));
        }
        assertTrue(events.isEmpty(), events.toString());
        verify(pool).cancelBeforeClick(hold);
        verify(pool, never()).deferDelivery(any(), any(), any());
        verify(pool, never()).finishDelivery(any());
        verify(pool, never()).checkSelectedItem(batch.rows().getLast());
        assertTrue(batch.worker().report("selected", null).stopReason().contains("未点击"));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {404, 503})
    void unavailableErrorPageCannotBeTreatedAsAnIsolatedMissingJob(int status) {
        var pool = mock(ResumeMatchService.class);
        var batch = selectedBatch(pool, mock(BossResumeImageService.class), 2);
        context.setOffline(true);
        context.route("**/*", route -> route.fulfill(new Route.FulfillOptions().setStatus(status).setBody("Denied")));
        try (var waits = mockStatic(PlaywrightUtil.class); var feedback = mockStatic(PlatformFeedback.class)) {
            feedback.when(() -> PlatformFeedback.inspect(any(Page.class), eq("boss")))
                    .thenThrow(new PlaywrightException("private-fixture"));
            assertEquals(0, batch.worker().deliverCandidates(batch.rows()));
            feedback.verify(() -> PlatformFeedback.inspect(any(Page.class), eq("boss")));
        }
        var stop = batch.worker().report("selected", null).stopReason();
        assertTrue(stop != null && stop.contains("状态无法核实") && !stop.contains("private-fixture"), stop);
        verify(pool, never()).reserveDelivery(any(), any());
        verify(pool, never()).deferBeforeAttempt(any());
        verify(pool, never()).checkSelectedItem(batch.rows().getLast());
    }

    @ParameterizedTest
    @CsvSource({"401,登录", "403,访问受限", "429,请求频率", "404-验证,验证", "404-未知,平台反馈",
            "503,503", "503-验证,验证", "限额,额度", "验证,验证", "跨文档,观察中断",
            "代发后失败,冲突", "代发后状态闪现,冲突", "代发后顶层失败,冲突", "代发后嵌套失败,冲突", "代发后撤回节点,冲突",
            "两个弹层,弹层", "更换文档,观察中断", "消失的限额,额度", "消失的验证,验证",
            "瞬时限额,额度", "瞬时验证,验证", "瞬时未知,弹层", "先未知再限额,额度"})
    void selectedBatchReportsSpecificGateWithoutLeakingContent(String kind, String expected) {
        var pool = mock(ResumeMatchService.class);
        var batch = selectedBatch(pool, mock(BossResumeImageService.class), 2);
        int status = Character.isDigit(kind.charAt(0)) ? Integer.parseInt(kind.substring(0, 3)) : 200;
        String errorPage = kind.endsWith("-验证") ? "<div role='alert'>请验证身份</div>"
                : kind.endsWith("-未知") ? "<div role='alert'>private-fixture</div>" : "Denied";
        if (kind.startsWith("代发后")) batch.rows().getFirst().setDeliveryReview(
                new JobMatchCandidateEntity.DeliveryReview("f".repeat(64), "个人问候1", null, null, 0, null, null));
        context.setOffline(true);
        context.route("**/*", route -> route.fulfill(new Route.FulfillOptions().setStatus(status)
                .setContentType("text/html; charset=utf-8").setBody(status != 200 ? errorPage : """
                    <a class="btn-startchat" onclick="enter()">立即沟通</a>
                    <script>function enter() {
                      const kind = '%s';
                      if (kind === '跨文档') { location.href = '/web/geek/chat'; return; }
                      if (kind.startsWith('代发后')) {
                        document.body.insertAdjacentHTML('beforeend','<div role="status">已向BOSS发送消息</div>'
                          + '<div class="chat-record"><span></span></div>');
                        setTimeout(() => {
                          const record = document.querySelector('.chat-record');
                          if (kind === '代发后顶层失败' || kind === '代发后嵌套失败') {
                            const failure = '<li class="message-item item-myself send-fail">失败</li>';
                            document.body.insertAdjacentHTML('beforeend', kind === '代发后顶层失败'
                              ? failure : '<div><ul>' + failure + '</ul></div>');
                            document.body.lastElementChild.remove();
                          } else if (kind === '代发后失败') {
                            record.insertAdjacentHTML('beforeend','<i class="item-myself send-fail">失败</i>');
                            record.lastElementChild.remove();
                          } else {
                            record.firstChild.className = 'send-error';
                            record.firstChild.className = '';
                            if (kind === '代发后撤回节点') record.firstChild.remove();
                          }
                        }, 80);
                        return;
                      }
                      if (kind === '更换文档') {
                        document.documentElement.replaceWith(document.documentElement.cloneNode(true));
                        return;
                      }
                      const text = kind.endsWith('限额') ? '今日沟通次数已达上限'
                        : kind.endsWith('验证') ? '请完成安全验证' : kind;
                      if (kind.startsWith('先未知')) {
                        document.body.insertAdjacentHTML('beforeend','<div role="alert">未知提示</div>');
                        document.body.lastElementChild.remove();
                      }
                      document.body.insertAdjacentHTML('beforeend', '<div role="alert">private-fixture'+text+'</div>');
                      if (kind.startsWith('消失')) queueMicrotask(() => document.body.lastElementChild.remove());
                      if (kind.startsWith('瞬时') || kind.startsWith('先未知')) document.body.lastElementChild.remove();
                      if (kind === '两个弹层') document.body.insertAdjacentHTML('beforeend','<div role="status">未知</div>');
                    }</script>
                    """.formatted(kind))));
        try (var waits = mockStatic(PlaywrightUtil.class); var pacer = mockStatic(HumanBehaviorPacer.class)) {
            assertEquals(0, batch.worker().deliverCandidates(batch.rows()));
        }
        var stop = batch.worker().report("selected", null).stopReason();
        assertTrue(stop != null && stop.contains(expected), stop);
        assertFalse(stop.contains("private-fixture") || stop.contains("或观察已中断"), stop);
        verify(pool, times(status == 200 ? 1 : 0)).reserveDelivery(any(), any());
        verify(pool, never()).noteSelectedSignal(any(), any());
        verify(pool, never()).markCandidateAction(any());
        verify(pool, never()).checkSelectedItem(batch.rows().getLast());
        verify(pool, never()).cancelBeforeClick(any());
        verify(pool, never()).finishDelivery(any());
        verify(pool, never()).deferDelivery(any(), any(), any());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"<div role=\"status\">留在此页</div>",
            "<div role=\"status\">已发送</div>", "<div role=\"status\">发送成功</div>",
            "<div class=\"greet-boss-dialog\"><div class=\"greet-boss-header\"><h3>已向BOSS发送消息</h3></div>发送失败</div>",
            "<div class=\"message-item\"><div role=\"status\">已向BOSS发送消息</div></div>"})
    void disappearingWeakNoticeIsNotProofOfPlatformGreeting(String notice) {
        var pool = mock(ResumeMatchService.class);
        var batch = selectedBatch(pool, mock(BossResumeImageService.class), 1);
        context.setOffline(true);
        context.route("**/*", route -> route.fulfill(new Route.FulfillOptions()
                .setContentType("text/html; charset=utf-8").setBody("""
                    <a class="btn-startchat" onclick="enter()">立即沟通</a>
                    <script>function enter() {
                      document.body.insertAdjacentHTML('beforeend', '%s');
                      queueMicrotask(() => document.body.lastElementChild.remove());
                    }</script>
                    """.formatted(notice))));
        try (var waits = mockStatic(PlaywrightUtil.class); var pacer = mockStatic(HumanBehaviorPacer.class)) {
            assertEquals(0, batch.worker().deliverCandidates(batch.rows()));
            pacer.verify(() -> HumanBehaviorPacer.typeGreetingNaturally(any(), any(), anyString(), any()), never());
        }
        verify(pool).reserveDelivery("boss", batch.rows());
        verify(pool, never()).noteSelectedSignal(any(), any());
        verify(pool, never()).markCandidateAction(any());
        verify(pool, never()).cancelBeforeClick(any());
        verify(pool, never()).finishDelivery(any());
    }

    @Test void selectedBatchWithoutImageDefersAnUnconfirmedTextAndContinuesTheNext() {
        var pool = mock(ResumeMatchService.class);
        var batch = selectedBatch(pool, mock(BossResumeImageService.class), 2);
        var rows = batch.rows();
        var settings = (BossConfig) ReflectionTestUtils.getField(batch.worker(), "config");
        settings.setSendImgResume(false);
        for (var row : rows) row.setDeliveryReview(new JobMatchCandidateEntity.DeliveryReview(
                "f".repeat(64), "个人问候" + row.getId(), null, null, 0, null, null));
        when(pool.selectionSettled(anyList())).thenReturn(true);
        var events = new ArrayList<String>();
        context.setOffline(true);
        recordBatchActions(events);
        context.route("**/*", route -> {
            var id = rows.stream().filter(row -> row.getJobUrl().equals(route.request().url()))
                    .map(JobMatchCandidateEntity::getId).findFirst();
            if (id.isEmpty()) { route.abort(); return; }
            route.fulfill(new Route.FulfillOptions().setContentType("text/html; charset=utf-8").setBody("""
                    <a class="btn-startchat" onclick="enter()">立即沟通</a>
                    <script>
                    const id = %d;
                    function enter() {
                      console.log('entry:'+id);
                      document.body.insertAdjacentHTML('beforeend','<textarea class="input-area"></textarea>'
                        + '<div class="chat-record"></div><button class="btn-send" onclick="send()">发送</button>');
                    }
                    function send() {
                      const input = document.querySelector('textarea');
                      console.log('text:'+input.value);
                      if (id === 1) document.querySelector('.chat-record').replaceWith(
                        document.querySelector('.chat-record').cloneNode(false));
                      if (id === 2) document.querySelector('.chat-record').insertAdjacentHTML('beforeend',
                        '<li class="message-item item-myself"><div class="message-content">'+input.value+'</div></li>');
                    }
                    </script>
                    """.formatted(id.get())));
        });
        try (var waits = mockStatic(PlaywrightUtil.class); var pacer = mockStatic(HumanBehaviorPacer.class)) {
            pacer.when(() -> HumanBehaviorPacer.typeGreetingNaturally(any(), any(), anyString(), any()))
                    .thenAnswer(call -> { call.<Locator>getArgument(1).fill(call.getArgument(2)); return null; });
            assertEquals(1, batch.worker().deliverCandidates(rows), batch.worker().report("selected", null).toString());
        }
        assertEquals(List.of("entry:1", "text:个人问候1", "entry:2", "text:个人问候2"), events);
        verify(pool).deferDelivery("hold1", Reason.TEXT_UNVERIFIED, rows.getFirst());
        verify(pool).finishDelivery("hold2");
        assertNull(batch.worker().report("selected", null).stopReason());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void unboundPlatformReceiptsAreKeptForReviewAndNeverCauseBlindImagesOrRepeatedText(boolean transientToast) {
        var pool = mock(ResumeMatchService.class);
        var batch = selectedBatch(pool, mock(BossResumeImageService.class), 2);
        var worker = batch.worker();
        var rows = batch.rows();
        when(pool.selectionSettled(anyList())).thenReturn(true);
        var events = new ArrayList<String>();
        context.setOffline(true);
        recordBatchActions(events);
        context.route("**/*", route -> {
            String url = route.request().url();
            if (rows.stream().noneMatch(row -> row.getJobUrl().equals(url))) {
                route.abort();
                return;
            }
            String receipt = url.equals(rows.getFirst().getJobUrl()) ? "<div role='status'>已向 BOSS 发送消息</div>" : """
                    <div class='greet-boss-dialog'>
                      <div class='greet-boss-header'><h3>已向BOSS发送消息</h3></div>
                      <p class='greet-con'>平台默认问候</p>
                      <div class='greet-boss-footer'><button>留在此页</button><a class='sure-btn'
                        onclick="console.log('continue')">继续沟通</a></div>
                    </div>
                    """;
            route.fulfill(new Route.FulfillOptions().setContentType("text/html; charset=utf-8").setBody("""
                    <a class="btn-startchat" onclick="enter()">立即沟通</a>
                    <button class="btn-send" onclick="console.log('text')">发送</button>
                    <div aria-label="发送图片"><input type="file" onchange="console.log('image')"></div>
                    <script>function enter() {
                      console.log(location.pathname);
                      document.body.insertAdjacentHTML('beforeend', %s);
                      if (%b && document.querySelector('[role=status]'))
                        queueMicrotask(() => document.querySelector('[role=status]').remove());
                    }</script>
                    """.formatted(quote(receipt), transientToast)));
        });
        try (var waits = mockStatic(PlaywrightUtil.class); var pacer = mockStatic(HumanBehaviorPacer.class)) {
            assertEquals(0, worker.deliverCandidates(rows), "未核实附件不报完整操作");
            pacer.verify(() -> HumanBehaviorPacer.typeGreetingNaturally(any(), any(), anyString(), any()), never());
        }
        assertEquals(List.of("/job_detail/test1.html", "/job_detail/test2.html"), events);
        var order = inOrder(pool);
        for (var row : rows) {
            order.verify(pool).reserveDelivery("boss", List.of(row));
            order.verify(pool).noteSelectedSignal(row, Reason.PLATFORM_TEXT);
            order.verify(pool).markCandidateAction(row);
            order.verify(pool).deferDelivery("hold" + row.getId(), Reason.PLATFORM_NO_IMAGE, row);
            assertNull(row.getGreetingDraft());
        }
        verify(pool, never()).finishDelivery(any());
        verify(pool, never()).noteSelectedSignal(any(), eq(Reason.IMAGE));
        verify(pool, never()).cancelBeforeClick(any());
        var report = worker.report("selected", null);
        assertEquals(0, report.initiated());
        assertEquals(0, report.imageConfirmed());
        assertNull(report.stopReason());
    }

    @ParameterizedTest
    @CsvSource({"verified,true,true", "wrong-job,false,false", "two-threads,false,false", "different-text,false,false",
            "risk,false,false", "changed-material,false,false", "existing-image,false,false",
            "no-image-echo,true,false", "disabled,false,true", "declined,false,true", "declined-then-gone,false,true",
            "no-view,false,false", "late-greeting,true,true", "pending-greeting,true,true",
            "replaced-greeting,false,false", "late-risk,false,false",
            "lost-inline-job,false,false", "wrong-before-input,false,false", "duplicate-before-input,false,false",
            "plain-challenge,false,false", "plain-limit,false,false", "plain-login,false,false",
            "wrong-url-first,false,false", "flash-before-image,false,false", "flash-after-image,true,false"})
    void platformGreetingOnlyAllowsAnImageInTheNewVerifiedConversation(String scenario, boolean upload,
                                                                      boolean settled, @TempDir Path dir) throws Exception {
        var events = new ArrayList<String>();
        String url = "https://www.zhipin.com/job_detail/fixture.html";
        context.setOffline(true);
        recordPageActions(page, events);
        context.route("**/*", route -> {
            if (!url.equals(route.request().url())) { route.abort(); return; }
            route.fulfill(new Route.FulfillOptions().setContentType("text/html; charset=utf-8").setBody("""
                    <a class="btn-startchat" onclick="enter()">立即沟通</a>
                    <div id="mount"></div>
                    <script>
                    const scenario = '%s', mount=document.querySelector('#mount');
                    function enter() {
                      console.log('entry');
                      mount.innerHTML = '<div class="greet-boss-dialog"><div class="greet-boss-container">'
                        + '<div class="greet-boss-header"><h3>已向BOSS发送消息</h3></div>'
                        + '<div class="greet-boss-body"><p class="greet-con">平台问候</p></div>'
                        + '<div class="greet-boss-footer"><a class="default-btn cancel-btn">留在此页</a>'
                        + '<a class="default-btn sure-btn" onclick="navigateChat()">继续沟通</a></div></div></div>';
                    }
                    function navigateChat() {
                      console.log('view');
                      if (scenario === 'no-view') return;
                      if (scenario === 'wrong-url-first') {
                        mount.replaceChildren();
                        history.replaceState(null, '', '/job_detail/other.html');
                        setTimeout(() => {
                          history.replaceState(null, '', '/web/geek/chat');
                          ready();
                        }, 650);
                        return;
                      }
                      if (scenario !== 'lost-inline-job') history.replaceState(null, '', '/web/geek/chat');
                      if (scenario.endsWith('-before-input')) {
                        const link = '<div class="chat-header"><a href="/job_detail/fixture.html">沟通岗位</a></div>';
                        mount.innerHTML = scenario.startsWith('wrong') ? link.replace('fixture','other') : link + link;
                        setTimeout(ready, 650);
                      } else ready();
                    }
                    function ready() {
                      const id = scenario === 'wrong-job' ? 'other' : 'fixture';
                      mount.innerHTML = '<div class="chat-header"><a href="/job_detail/'+id+'.html">沟通岗位</a></div>'
                        + '<textarea class="input-area"></textarea><div class="chat-record"></div>'
                        + '<button class="btn-send" onclick="console.log(1)">发送</button>'
                        + '<div aria-label="发送图片"><input type="file" onchange="upload()"></div>';
                      add(scenario === 'different-text' ? '旧消息' : '平台问候');
                      if (['late-greeting', 'pending-greeting', 'replaced-greeting', 'late-risk'].includes(scenario)) {
                        const li = document.querySelector('.item-myself');
                        li.classList.add('sending');
                        if (scenario !== 'pending-greeting') li.firstChild.textContent = '';
                        setTimeout(() => {
                          if (scenario === 'late-risk') flash();
                          li.firstChild.textContent = '平台问候';
                          li.classList.remove('sending');
                          if (scenario === 'replaced-greeting') li.replaceWith(li.cloneNode(true));
                        }, 750);
                      }
                      if (scenario === 'two-threads') mount.insertAdjacentHTML('beforeend','<div class="chat-record"></div>');
                      if (scenario === 'risk') mount.insertAdjacentHTML('beforeend','<div role="alert">请完成安全验证</div>');
                      if (scenario === 'plain-challenge') mount.insertAdjacentHTML('beforeend','<div>请完成安全验证</div>');
                      if (scenario === 'plain-limit') mount.insertAdjacentHTML('beforeend','<div>今日沟通次数<span>已达上限</span></div>');
                      if (scenario === 'plain-login') mount.insertAdjacentHTML('beforeend','<div>登录已失效</div>');
                      if (scenario === 'flash-before-image') flash();
                      if (scenario === 'existing-image') add('<img>');
                      if (scenario.startsWith('declined'))
                        mount.insertAdjacentHTML('beforeend','<div class="toast">对方拒收图片简历</div>');
                      if (scenario === 'lost-inline-job') setTimeout(() => document.querySelector('.chat-header').remove(), 300);
                    }
                    function add(value) {
                      document.querySelector('.chat-record').insertAdjacentHTML('beforeend',
                        '<li class="message-item item-myself"><div class="message-content">'+value+'</div></li>');
                    }
                    function flash() {
                      const alert = document.createElement('div');
                      alert.className = 'toast';
                      alert.textContent = '请完成安全验证';
                      mount.append(alert);
                      queueMicrotask(() => alert.remove());
                    }
                    function upload() {
                      console.log('image');
                      if (scenario === 'flash-after-image') flash();
                      if (scenario !== 'no-image-echo') add('<img>');
                    }
                    </script>
                    """.formatted(scenario)));
        });
        page.navigate(url);
        var pool = mock(ResumeMatchService.class);
        var images = spy(new BossResumeImageService());
        var file = Files.write(dir.resolve("resume.png"), new byte[]{1, 2, 3});
        doReturn(java.util.Optional.of(file)).when(images).getCurrentImagePath();
        var image = images.snapshot().orElseThrow();
        var worker = new Boss(mock(BossService.class), null, images);
        ReflectionTestUtils.setField(worker, "resumeMatchService", pool);
        var config = new BossConfig();
        config.setSendImgResume(!"disabled".equals(scenario));
        worker.setConfig(config);
        var row = new JobMatchCandidateEntity();
        row.setPlatform("boss");
        row.setId(11L);
        row.setJobUrl(url);
        row.setDelivered(0);
        row.setSelectedBatchId("synthetic");
        row.setDeliveryReview(new JobMatchCandidateEntity.DeliveryReview("a".repeat(64), "本地开场白", null,
                config.getSendImgResume() ? image.name() : null, config.getSendImgResume() ? image.bytes().length : 0,
                config.getSendImgResume() ? image.digest() : null, null));
        when(pool.isSelectionCurrent(row)).thenReturn(true);
        when(pool.isAttachmentCurrent(row)).thenReturn(!"changed-material".equals(scenario));
        when(pool.reserveDelivery("boss", List.of(row))).thenReturn(new ResumeMatchService.DeliveryReservation("one", java.util.Map.of()));
        when(pool.markCandidateAction(row)).thenReturn(true);
        try (var waits = mockStatic(PlaywrightUtil.class); var pacer = mockStatic(HumanBehaviorPacer.class)) {
            Page detail = page;
            if ("declined-then-gone".equals(scenario)) {
                // 已在唯一会话确认明确拒收，等候补图时提示消失也不能改成发送或整批暂停。
                detail = mock(Page.class, org.mockito.AdditionalAnswers.delegatesTo(page));
                doAnswer(call -> page.evaluate("document.querySelector('.toast').remove()"))
                        .when(detail).waitForTimeout(450);
            }
            ReflectionTestUtils.invokeMethod(worker, "deliverOnDetailPage", "合成", new Job(), url, null, detail, row);
            pacer.verify(() -> HumanBehaviorPacer.typeGreetingNaturally(any(), any(), anyString(), any()), never());
        }
        assertEquals(1, java.util.Collections.frequency(events, "entry"));
        assertFalse(events.contains("1"));
        assertEquals(upload ? 1 : 0, java.util.Collections.frequency(events, "image"));
        assertEquals(List.of("disabled", "changed-material").contains(scenario) ? 0 : 1, java.util.Collections.frequency(events, "view"));
        verify(pool).noteSelectedSignal(row, Reason.PLATFORM_TEXT);
        verify(pool, times(scenario.startsWith("declined") ? 1 : 0)).noteSelectedSignal(row, Reason.ATTACHMENT_DECLINED);
        verify(pool, times(upload && settled ? 1 : 0)).noteSelectedSignal(row, Reason.PLATFORM_IMAGE);
        verify(pool, times(settled ? 1 : 0)).finishDelivery("one");
        verify(pool, never()).cancelBeforeClick(any());
        if (scenario.startsWith("flash-")) verify(pool, never()).deferDelivery(any(), any(), any());
        if ("no-view".equals(scenario)) {
            verify(pool).deferDelivery("one", Reason.PLATFORM_NO_IMAGE, row);
            assertNull(worker.report("selected", null).stopReason());
        } else if ("no-image-echo".equals(scenario)) {
            verify(pool).deferDelivery("one", Reason.PLATFORM_IMAGE_UNVERIFIED, row);
            assertNull(worker.report("selected", null).stopReason());
        } else if (!settled) assertNotNull(worker.report("selected", null).stopReason());
    }

    @Test void firstContactObservationStartsBeforeEntryClick() {
        var events = new ArrayList<String>();
        page.setContent("""
                <strong>已向BOSS发送消息</strong>
                <button id="start" onclick="console.log('entry')">立即沟通</button>
                """);
        recordPageActions(page, events);
        try (var navigator = new BossChatNavigator(page)) {
            assertNull(navigator.open(page.locator("#start"), false, false, null, 1_500));
        }
        assertEquals(List.of(), events);
    }

    @Test void firstContactNavigationLosesObservationAndKeepsQuotaPaused() {
        String url = "https://www.zhipin.com/job_detail/fixture.html";
        context.setOffline(true);
        context.route("**/*", route -> {
            if (url.equals(route.request().url())) route.fulfill(new Route.FulfillOptions()
                    .setContentType("text/html; charset=utf-8")
                    .setBody("<button id='start' onclick=\"console.log('entry');location.href='/web/geek/chat'\">立即沟通</button>"));
            else if (route.request().url().equals("https://www.zhipin.com/web/geek/chat")) route.fulfill(new Route.FulfillOptions()
                    .setContentType("text/html; charset=utf-8")
                    .setBody("<textarea class='input-area'></textarea>"));
            else route.abort();
        });
        page.navigate(url);
        var events = new ArrayList<String>();
        recordPageActions(page, events);
        var row = new JobMatchCandidateEntity();
        row.setPlatform("boss");
        row.setJobUrl(url);
        var guard = DeliverySafetyGuard.fromPreset("balanced", 2);
        try (var navigator = new BossChatNavigator(page)) {
            navigator.monitorSelection(row, guard);
            assertNull(navigator.open(page.locator("#start"), false, false, null, 2_000));
        }
        assertEquals(List.of("entry"), events);
        assertTrue(guard.isTripped());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"persistent", "origin-pulse", "popup-pulse",
            "origin-verification", "popup-verification"})
    void lateUnstyledNoticeOnOriginalPageAlsoBlocksItsChatPopup(String kind) {
        String url = "https://www.zhipin.com/job_detail/fixture.html";
        context.setOffline(true);
        context.route("**/*", route -> {
            if (url.equals(route.request().url())) route.fulfill(new Route.FulfillOptions()
                    .setContentType("text/html; charset=utf-8").setBody("""
                            <button id="start" onclick="window.open('/web/geek/chat')">立即沟通</button>
                            """));
            else if (route.request().url().equals("https://www.zhipin.com/web/geek/chat"))
                route.fulfill(new Route.FulfillOptions().setContentType("text/html; charset=utf-8").setBody("""
                        <div class="chat-header"><a href="/job_detail/fixture.html">原岗位</a></div>
                        <textarea class="input-area"></textarea>
                        """));
            else route.abort();
        });
        page.navigate(url);
        var row = new JobMatchCandidateEntity();
        row.setPlatform("boss");
        row.setJobUrl(url);
        var guard = DeliverySafetyGuard.fromPreset("balanced", 2);
        try (var navigator = new BossChatNavigator(page)) {
            navigator.monitorSelection(row, guard);
            var chat = navigator.open(page.locator("#start"), false, true, null, 3_000);
            assertNotNull(chat, guard::getTrippedReason);
            assertNotSame(page, chat.page());
            assertFalse(navigator.pauseForOutgoing(chat.page(), false));
            assertTrue(navigator.feedbackIntact(chat.page(), true));
            var surface = kind.startsWith("popup-") ? chat.page() : page;
            if (kind.endsWith("-verification")) {
                surface.evaluate("document.body.insertAdjacentHTML('beforeend','<div role=alert>请完成安全验证</div>')");
                surface.locator("[role=alert]").evaluate("el => el.remove()");
                assertFalse(navigator.feedbackIntact(chat.page(), true));
                assertTrue(guard.isTripped());
                return;
            }
            surface.evaluate("""
                    document.body.insertAdjacentHTML('beforeend',
                      '<div id="transient"><strong>已向BOSS发送消息</strong><span>留在此页</span><button>继续沟通</button></div>')
                    """);
            if (kind.endsWith("-pulse")) {
                surface.locator("#transient").evaluate("el => el.remove()");
                assertEquals(0, surface.locator("#transient").count());
            }
            assertTrue(navigator.pauseForOutgoing(chat.page(), false));
            assertTrue(guard.isTripped());
        }
    }

    @Test void disabledSwitchDoesNotConfirmModal() {
        fixture(false, true, true, true);
        try (var navigator = new BossChatNavigator(page)) {
            assertNull(navigator.open(page.locator("#job-button"), true, false, null, 3_000));
            assertEquals(0, page.locator("#confirm-dialog").count());
            assertEquals("http://getjobs.test/job", page.url());
        }
    }

    @Test void existingChatMustLeaveJobPageEvenIfAnInputIsVisible() {
        page.setContent("<button id='start'>继续沟通</button><textarea class='input-area'></textarea>");
        try (var navigator = new BossChatNavigator(page)) {
            assertNull(navigator.open(page.locator("#start"), true, true, null, 400));
        }
    }

    @Test void stopsLookingForModalAfterOneSecond() {
        page.setContent("""
                <button id="start" onclick="setTimeout(()=>{document.querySelector('#mount').innerHTML=
                '<div class=greet-boss-dialog><div class=greet-boss-footer><a class=sure-btn onclick=window.confirmClicked=true>继续沟通</a></div></div>'},1400)">立即沟通</button>
                <div id="mount"></div>
                """);
        try (var navigator = new BossChatNavigator(page)) {
            assertNull(navigator.open(page.locator("#start"), false, true, null, 2_100));
            assertEquals(1, page.locator(".greet-boss-dialog").count());
            assertNotEquals(true, page.evaluate("() => window.confirmClicked === true"));
        }
    }

    @Test void slowChatInputCanLoadAfterModalDetectionWindowEnds() {
        context.route("http://getjobs.test/slow-chat", route -> route.fulfill(new Route.FulfillOptions()
                .setContentType("text/html")
                .setBody("<div id='mount'></div><script>setTimeout(()=>{document.querySelector('#mount').innerHTML=\"<textarea class='input-area'></textarea>\"},1400)</script>")));
        page.setContent("<button id='start' onclick=\"location.href='http://getjobs.test/slow-chat'\">继续沟通</button>");
        try (var navigator = new BossChatNavigator(page)) {
            assertNotNull(navigator.open(page.locator("#start"), true, true, null, 3_000));
        }
    }

    @Test void doesNotUseOldInputWhenNavigationFails() {
        fixture(false, true, false, true);
        try (var navigator = new BossChatNavigator(page)) {
            assertNull(navigator.open(page.locator("#job-button"), true, true, null, 800));
        }
    }

    @Test void noInputOrStopDoesNotReturnReadyChat() {
        fixture(true, true, true, false);
        try (var navigator = new BossChatNavigator(page)) {
            assertNull(navigator.open(page.locator("#job-button"), true, true, null, 1_000));
        }
        assertTrue(context.pages().isEmpty());
        page = context.newPage();
        fixture(false, true, true, true);
        try (var navigator = new BossChatNavigator(page)) {
            assertNull(navigator.open(page.locator("#job-button"), true, true, () -> true, 1_000));
        }
    }
}
