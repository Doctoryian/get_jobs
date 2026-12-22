package com.getjobs.worker.boss;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.BossResumeImageService;
import com.getjobs.application.service.BossService;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.worker.common.DeliverySafetyGuard;
import com.getjobs.worker.common.HumanBehaviorPacer;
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
            "pending-text,false,false", "replaced-image,true,false"})
    void attachmentNeverReopensChatOrUsesAnotherThread(String scenario, boolean uploaded, boolean confirmed,
                                                        @TempDir Path dir) throws Exception {
        String url = "https://www.zhipin.com/job_detail/fixture.html";
        String html = """
                <a class="btn-startchat" onclick="console.log('entry')">立即沟通</a>
                <textarea class="input-area"></textarea>
                <div class="chat-record"></div>
                <button class="btn-send" onclick="greet()">发送</button>
                <div aria-label="发送图片"><input type="file" hidden onchange="upload()"></div>
                <script>
                  const scenario = '%s';
                  const record = document.querySelector('.chat-record');
                  const control = document.querySelector('[aria-label]');
                  if (scenario === 'no-control') control.remove();
                  if (scenario === 'ambiguous') document.body.append(control.cloneNode(true));
                  function add(content, atStart = false) {
                    const item = document.createElement('li');
                    item.className = 'message-item item-myself';
                    item.innerHTML = '<div class="message-content">' + content + '</div>';
                    if (atStart) record.prepend(item); else record.append(item);
                  }
                  add('合成问候');
                  function greet() {
                    console.log('text');
                    if (scenario !== 'no-echo') add(scenario === 'other-text' ? '其他消息' : document.querySelector('textarea').value);
                    if (scenario === 'pending-text') record.lastChild.classList.add('sending');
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
        worker.setConfig(settings);
        var row = new JobMatchCandidateEntity();
        row.setId(9L);
        row.setPlatform("boss");
        row.setDelivered(0);
        row.setJobUrl(url);
        if ("selected".equals(scenario) || "stale-image".equals(scenario)) {
            var image = images.snapshot().orElseThrow();
            row.setDeliveryReview(new JobMatchCandidateEntity.DeliveryReview("a".repeat(64), settings.getSayHi(),
                    null, image.name(), image.bytes().length, image.digest(), null));
            when(pool.isSelectionCurrent(row)).thenReturn(true);
            when(pool.isAttachmentCurrent(row)).thenReturn(!"stale-image".equals(scenario));
        }
        when(pool.reserveDelivery("boss", List.of(row))).thenReturn(new ResumeMatchService.DeliveryReservation("hold", java.util.Map.of()));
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
                    .thenAnswer(call -> { call.<Locator>getArgument(1).fill(call.getArgument(2)); return null; });
            Boolean sent = ReflectionTestUtils.invokeMethod(worker, "deliverOnDetailPage", "合成", new Job(), url, null, page, row);
            assertEquals(Boolean.TRUE, sent, "已经点击文字发送");
        }
        assertEquals(uploaded ? List.of("entry", "text", "image") : List.of("entry", "text"), events);
        verify(pool).reserveDelivery("boss", List.of(row));
        verify(pool).markCandidateAction(row);
        verify(pool, never()).cancelBeforeClick(any());
        verify(pool, times(confirmed ? 1 : 0)).finishDelivery("hold");
        assertEquals(confirmed ? 1 : 0, worker.report("deliver", null).imageConfirmed());
        if (!confirmed) assertNotNull(worker.report("deliver", null).stopReason());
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

    @Test void confirmationDoesNotChangeFirstContactIntoRepeatChat() {
        fixture(false, true, true, true);
        try (var navigator = new BossChatNavigator(page)) {
            var chat = navigator.open(page.locator("#job-button"), false, true, null, 5_000);
            assertNotNull(chat);
            assertFalse(chat.repeat());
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
