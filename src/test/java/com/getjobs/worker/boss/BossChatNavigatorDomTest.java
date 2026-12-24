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
        page.onConsoleMessage(msg -> { if ("log".equals(msg.type())) events.add(msg.text()); });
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
            "text-late-fail,false,false", "text-unrelated-decline,false,false", "suppressed-fail,false,false",
            "attachment-declined,false,false", "text-draft,false,false", "text-preexisting,false,false",
            "text-switch-during-input,false,false", "text-switch-composer,false,false",
            "text-first-same,false,false", "text-first-different,false,false", "text-first-sending,false,false",
            "text-first-image,false,false", "text-first-permitted,false,false", "text-first-late,false,false",
            "text-first-late-plain,false,false", "first-late-plain-image,false,false",
            "text-first-late-pulse,false,false", "text-first-late-pulse-dialog,false,false",
            "text-first-late-pulse-plain,false,false", "first-late-pulse-image,false,false",
            "first-late-pulse-auto,false,false", "text-late-pulse-incoming,false,false",
            "first-auto,false,false", "first-with-image,false,false", "text-incoming,false,false",
            "text-repeat-authorized,false,false", "text-repeat-no-echo,false,false"})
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
                  if (scenario.startsWith('text-repeat-')) document.querySelector('a').textContent = '继续沟通';
                  if (scenario === 'text-preexisting')
                    document.body.insertAdjacentHTML('beforeend','<textarea class="input-area">先前的会话</textarea>');
                  function openChat() {
                    console.log('entry');
                    document.querySelector('#mount').innerHTML = '<textarea class="input-area"></textarea><div class="chat-record"></div>';
                    record = document.querySelector('.chat-record');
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
                  function greet() {
                    console.log('text');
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
        page.onConsoleMessage(msg -> { if ("log".equals(msg.type())) events.add(msg.text()); });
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
        if (textOnly || List.of("selected", "stale-image", "post-text-refusal", "suppressed-fail",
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
                verify(pool).reserveDelivery("boss", List.of(row));
                verify(pool, never()).reserveRepeatChat(anyList());
                verify(pool, times(existing ? 1 : 0)).cancelBeforeClick(any());
                verify(pool, never()).markCandidateAction(row);
                verify(pool, never()).noteSelectedSignal(any(), any());
                verify(pool, never()).finishDelivery(any());
                verify(pool, never()).finishRefused(any(), any());
                assertNotNull(worker.report("deliver", null).stopReason());
                return;
            }
            assertEquals(Boolean.TRUE, sent, "已经点击文字发送");
            if (repeat) pacer.verify(() -> HumanBehaviorPacer.typeGreetingNaturally(any(), any(), eq("核对过的后续话术"), any()));
        }
        assertEquals(uploaded ? List.of("entry", "text", "image") : List.of("entry", "text"), events);
        verify(pool, times(repeat ? 0 : 1)).reserveDelivery("boss", List.of(row));
        verify(pool, times(repeat ? 1 : 0)).reserveRepeatChat(List.of(row));
        verify(pool).markCandidateAction(row);
        verify(pool, never()).cancelBeforeClick(any());
        boolean declined = "attachment-declined".equals(scenario);
        boolean safeToFinish = confirmed || declined || List.of("text-ok", "text-incoming", "text-repeat-authorized",
                "text-late-pulse-incoming").contains(scenario);
        verify(pool, times(safeToFinish ? 1 : 0)).finishDelivery("hold");
        if (row.getSelectedBatchId() != null) {
            verify(pool).noteSelectedSignal(row, Reason.TEXT);
            verify(pool, times(confirmed ? 1 : 0)).noteSelectedSignal(row, Reason.IMAGE);
            verify(pool, times(declined ? 1 : 0)).noteSelectedSignal(row, Reason.ATTACHMENT_DECLINED);
            verify(pool, never()).finishRefused(any(), any());
        }
        assertEquals(confirmed ? 1 : 0, worker.report("deliver", null).imageConfirmed());
        if (!safeToFinish) assertNotNull(worker.report("deliver", null).stopReason());
    }

    @ParameterizedTest
    @CsvSource({"inline,1,true", "linked,1,true", "unlinked,1,false", "wrong-header,1,false",
            "duplicate-links,1,false", "other-job,1,false", "two-inputs,1,false", "two-popups,1,false",
            "preexisting,0,false", "duplicate-entry,0,false", "history,0,false", "automatic-notice,1,true",
            "repeat-old,1,false", "repeat-hash,1,false", "repeat-transition,1,true", "repeat-unlinked,1,false"})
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
                    if (['linked','unlinked','duplicate-links'].includes(scenario)) history.replaceState(null,'','/web/geek/chat');
                    const link = '<div class="chat-header"><a href="/job_detail/fixture.html">本岗</a></div>';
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
        try (var navigator = new BossChatNavigator(page)) {
            navigator.monitorSelection(row, DeliverySafetyGuard.fromPreset("balanced", 2));
            boolean repeat = scenario.startsWith("repeat-");
            var chat = navigator.open(page.locator("a.btn-startchat:visible"), repeat, repeat, null, 1_500);
            assertEquals(accepted, chat != null);
            if ("automatic-notice".equals(scenario)) {
                assertTrue(chat.platformGreetingSent());
                assertNull(chat.input(), "平台已代发，不能获得可再次输入的会话");
            }
            if (accepted && repeat) assertEquals("bound", chat.input().getAttribute("id"));
            assertEquals(expectedEntries, page.evaluate("attempts"));
        }
    }

    @ParameterizedTest
    @CsvSource({"refused,true", "chat,false", "changed,false", "contradiction,false", "unknown,false", "verification,false",
            "second-input,false", "wrong-action,false", "outgoing,false", "changed-button,false", "transient-chat,false"})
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
        page.onConsoleMessage(msg -> { if ("log".equals(msg.type())) events.add(msg.text()); });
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

    @Test void platformReceiptsSettleOneAtATimeAndContinueWithoutTypingOrSendingImages() {
        var pool = mock(ResumeMatchService.class);
        var worker = new Boss(mock(BossService.class), null, mock(BossResumeImageService.class));
        ReflectionTestUtils.setField(worker, "resumeMatchService", pool);
        when(pool.createSafetyGuard(null)).thenReturn(new DeliverySafetyGuard(4, 4, 0, 0, 3));
        worker.setPage(page);
        var settings = new BossConfig();
        settings.setEnableAI(false);
        settings.setSendImgResume(true);
        worker.setConfig(settings);
        worker.prepare();
        var rows = new ArrayList<JobMatchCandidateEntity>();
        for (long i = 1; i <= 2; i++) {
            var row = new JobMatchCandidateEntity();
            row.setId(i);
            row.setJobUrl("https://www.zhipin.com/job_detail/test" + i + ".html");
            row.setPlatform("boss");
            row.setDecision("MATCH");
            row.setDelivered(0);
            row.setSelectedBatchId("synthetic");
            row.setGreetingDraft("未发出的个人草稿");
            row.setDeliveryReview(new JobMatchCandidateEntity.DeliveryReview("f".repeat(64), "个人问候", null,
                    "resume.png", 3, "a".repeat(64), null));
            rows.add(row);
            when(pool.isSelectionCurrent(row)).thenReturn(true);
            when(pool.reserveDelivery("boss", List.of(row)))
                    .thenReturn(new ResumeMatchService.DeliveryReservation("hold" + i, java.util.Map.of()));
            when(pool.markCandidateAction(row)).thenReturn(true);
        }
        when(pool.findCandidatesByIds(List.of(1L, 2L))).thenReturn(rows);
        var events = new ArrayList<String>();
        context.setOffline(true);
        context.onConsoleMessage(message -> { if ("log".equals(message.type())) events.add(message.text()); });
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
                    }</script>
                    """.formatted(quote(receipt))));
        });
        try (var waits = mockStatic(PlaywrightUtil.class); var pacer = mockStatic(HumanBehaviorPacer.class)) {
            assertEquals(2, worker.deliverCandidates(rows));
            pacer.verify(() -> HumanBehaviorPacer.typeGreetingNaturally(any(), any(), anyString(), any()), never());
        }
        assertEquals(List.of("/job_detail/test1.html", "/job_detail/test2.html"), events);
        var order = inOrder(pool);
        for (var row : rows) {
            order.verify(pool).reserveDelivery("boss", List.of(row));
            order.verify(pool).markCandidateAction(row);
            order.verify(pool).finishDelivery("hold" + row.getId());
            assertNull(row.getGreetingDraft());
        }
        verify(pool, never()).noteSelectedSignal(any(), any());
        verify(pool, never()).cancelBeforeClick(any());
        var report = worker.report("selected", null);
        assertEquals(2, report.initiated());
        assertEquals(0, report.imageConfirmed());
        assertNull(report.stopReason());
    }

    @Test void firstContactObservationStartsBeforeEntryClick() {
        var events = new ArrayList<String>();
        page.setContent("""
                <strong>已向BOSS发送消息</strong>
                <button id="start" onclick="console.log('entry')">立即沟通</button>
                """);
        page.onConsoleMessage(msg -> { if ("log".equals(msg.type())) events.add(msg.text()); });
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
        page.onConsoleMessage(msg -> { if ("log".equals(msg.type())) events.add(msg.text()); });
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
    @org.junit.jupiter.params.provider.ValueSource(strings = {"persistent", "origin-pulse", "popup-pulse"})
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
            assertNotNull(chat);
            assertNotSame(page, chat.page());
            assertFalse(navigator.pauseForOutgoing(chat.page(), false));
            var surface = kind.equals("popup-pulse") ? chat.page() : page;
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
