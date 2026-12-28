"""Run the static export in isolated Chromium with synthetic sources only."""

import argparse
import json
from datetime import date, timedelta
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Thread
from urllib.parse import parse_qsl, urlencode, urlsplit

from playwright.sync_api import expect, sync_playwright

KEY = "get-jobs:workspace:v1"
EXPORT = Path(__file__).resolve().parents[1] / "out"
APPLICATION = "https://example.invalid/job/42"
FULL_SETTINGS = "全局策略与护号"
SEEKER_TABS = ["今天", "岗位雷达", "求职进度", "简历材料", FULL_SETTINGS]
PORTABLE_TABS = [*SEEKER_TABS[:4], "渠道与通知"]
FULL_TOOLS = {"/candidates": "候选总池与漏斗", "/assistant": "AI 求职助理", "/boss": "BOSS 直聘",
              "/liepin": "猎聘", "/51job": "前程无忧", "/zhilian": "智联招聘", "/ai-config": "AI 与通知"}


class StaticExport(SimpleHTTPRequestHandler):
    def end_headers(self):
        self.send_header("Content-Security-Policy", "script-src 'self' 'unsafe-inline'; frame-ancestors 'none'; object-src 'none'")
        super().end_headers()

    def translate_path(self, request):
        resolved = Path(super().translate_path(request))
        html = resolved.with_suffix(".html")
        # Next also exports same-name directories for RSC payloads.
        return str(html if not resolved.is_file() and html.is_file() else resolved)

    def log_message(self, _format, *_args):
        return


def tab(page, name):
    page.get_by_role("tab", name=name, exact=True).click()


def expect_navigation(nav, tabs, tools):
    expect(nav.get_by_role("link")).to_have_count(len(tabs) + len(tools))
    for view, label in zip(("today", "radar", "pipeline", "materials", "channels"), tabs, strict=True):
        expect(nav.get_by_role("link", name=label, exact=True)).to_have_attribute("href", "#" + view)
    for path, label in tools.items():
        expect(nav.get_by_role("link", name=label, exact=True)).to_have_attribute("href", path)


def button(owner, name, exact=True):
    return owner.get_by_role("button", name=name, exact=exact)


def dialog(page):
    return page.get_by_role("dialog")


def close(page):
    button(dialog(page), "关闭窗口").click()
    expect(dialog(page)).to_have_count(0)


def pick(control, value):
    control.click()
    list_id = control.get_attribute("aria-controls")
    listbox = control.page.locator(f'[id="{list_id}"]')
    listbox.locator(f'button[role="option"][data-value="{value}"]').click()


def expect_selected(control, value):
    expect(control).to_have_attribute("data-value", value)


def expect_options(control, labels):
    control.click()
    list_id = control.get_attribute("aria-controls")
    expect(control.page.locator(f'[id="{list_id}"] button[role="option"]')).to_have_text(labels)
    control.page.keyboard.press("Escape")


def state(page):
    return page.evaluate("(key) => JSON.parse(localStorage.getItem(key))", KEY)


def assert_width(page):
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), f"viewport overflows horizontally: {page.url}"


def local_route(context, origin, calls, blocked):
    cities = [{"id": 1, "type": "city", "code": "fixture", "name": "示例城市"}]
    boss_options = {name: [] for name in ("industry", "experience", "jobType", "salary", "degree", "scale", "stage")}
    platform_options = {
        "boss": {"city": cities, **boss_options},
        "liepin": {"city": [*cities, *({"id": number, "type": "city", "code": f"fixture-{number}",
                                      "name": f"合成候选城市 {number:02d}"} for number in range(2, 13))]},
        "51job": {"jobArea": cities, "salary": []},
        "zhilian": {"city": cities},
    }
    chart_keys = ("byStatus", "byCity", "byIndustry", "byCompany", "byExperience", "byDegree", "salaryBuckets")
    # Only the settings view and the four platform pages use the matching service.
    strategy = {
        "/api/match/profile": {"success": True, "data": {"versions": [], "minScore": 70}},
        "/api/match/schedule": {"success": True, "data": {"enabled": False, "platforms": ["boss", "liepin", "51job", "zhilian"], "timesText": "09:30",
                                                         "dailyLimit": 15, "mode": "scan", "weekdaysOnly": True,
                                                         "todayDeliveredCount": 0, "remainingToday": 15, "deliverySlots": 15,
                                                         "deliveryBlockedReason": None, "previewBlockedReason": None,
                                                         "busy": False, "running": False, "scheduleRevision": "fixture-revision"}},
    }
    fixtures = {
        "/api/health": {"status": "UP"},
        "/api/local-access/session": {"configured": True, "authorized": True},
        "/api/config": {"success": True, "data": {"apiKeyConfigured": True, "hookUrlConfigured": True, "botEnabled": False}},
        "/api/ai/config": {"success": True, "data": {}},
        "/api/ai/providers": {"success": True, "providers": [{"key": "fixture", "label": "示例模型",
                                             "baseUrlConfigured": True, "modelConfigured": True, "apiKeyConfigured": True}]},
        "/api/notify/config": {"success": True, "data": {"feishuConfigured": True, "wechatConfigured": True}},
    }
    for platform, options in platform_options.items():
        prefix = "/api/" + platform
        fixtures[prefix + "/config"] = {"config": {}, "options": options}
        fixtures[prefix + "/list"] = {"items": [], "total": 0, "page": 1, "size": 20}
        fixtures[prefix + "/stats"] = {
            "kpi": {"total": 0, "delivered": 0, "pending": 0, "filtered": 0, "failed": 0, "avgMonthlyK": None},
            "charts": {key: [] for key in chart_keys},
        }

    def route_request(route):
        url = route.request.url
        parts = urlsplit(url)
        if url.startswith(origin + "/api/") and route.request.method == "GET":
            calls.append((route.request.method, parts.path))
            view = urlsplit(route.request.frame.url)
            settings = view.path == "/" and view.fragment == "channels"
            platform = view.path.removeprefix("/")
            if parts.path == "/api/jobs/login-status/stream":
                route.fulfill(status=200, content_type="text/event-stream", body="event: connected\ndata: {}\n\n")
            elif (settings or platform in platform_options) and parts.path in strategy and not parts.query:
                route.fulfill(json=strategy[parts.path])
            elif (view.path in {f"/{name}/analysis" for name in platform_options}
                  and parts.path == "/api/match/schedule" and not parts.query):
                # 直达分析页仅增加最近定向任务的本机只读状态，不允许其它策略或任何写请求。
                route.fulfill(json=strategy[parts.path])
            elif (settings or view.path in ("/ai-config", "/boss")) and parts.path == "/api/risk/status" and not parts.query:
                route.fulfill(json={"success": True, "data": {"healthLevel": "healthy", "todayDelivered": 0,
                                                              "dailyLimit": 15, "remainingCardClicks": 33, "remainingDeliveries": 12}})
            elif view.path == "/ai-config" and parts.path == "/api/ai/stats" and not parts.query:
                route.fulfill(json={"success": True, "data": {"totalRequests": 37}})
            elif platform in platform_options and parts.path == f"/api/{platform}/status" and not parts.query:
                route.fulfill(json={"isRunning": False, "status": "stopped"})
            elif (platform in platform_options and parts.path == "/api/match/candidates"
                  and parts.query == f"platform={platform}&size=25&review=true&decision=PENDING"):
                route.fulfill(json={"success": True, "items": [], "total": 0, "minScore": 70})
            elif parts.path in fixtures:
                route.fulfill(status=200, json=fixtures[parts.path])
            else:
                blocked.append((route.request.method, url))
                route.abort()
        elif url.startswith(origin + "/") and not url.startswith(origin + "/api/"):
            route.continue_()
        else:
            blocked.append((route.request.method, url))
            route.abort()

    context.route("**/*", route_request)


def workspace_journey(browser, origin, pictures):
    context = browser.new_context(viewport={"width": 1440, "height": 1024}, service_workers="block")
    calls, external, page_errors = [], [], []
    local_route(context, origin, calls, external)
    page = context.new_page()
    page.on("pageerror", lambda error: page_errors.append(str(error)))
    assert page.goto(origin + "/").status == 200
    expect(page.get_by_role("heading", level=1)).to_have_text("今天", timeout=2500)
    expect(page.get_by_role("tab")).to_have_text(SEEKER_TABS)
    expect_navigation(page.get_by_role("navigation", name="应用导航", exact=True), SEEKER_TABS, FULL_TOOLS)
    expect(button(page, "切到招聘视角")).to_have_count(0)
    expect(page).to_have_title("Get Job · 个人求职工作台")
    journey = page.get_by_role("region", name="求职流程")
    modes = page.get_by_role("region", name="求职操作模式")
    expect(modes).to_contain_text("整理与跟进（手动）")
    expect(modes).to_contain_text("平台任务（自动化）")
    expect(modes.get_by_role("link", name="去候选总池核对")).to_have_attribute("href", "/candidates")
    expect(journey).to_contain_text("AI 匹配（可选）")
    expect(journey.get_by_role("link", name="导入本机简历")).to_have_attribute("href", "/resume-import")
    expect(journey.get_by_role("link", name="打开 AI 求职助理")).to_have_attribute("href", "/assistant")
    expect(journey.get_by_role("link", name="核对候选与投递")).to_have_attribute("href", "/candidates")
    platforms = journey.get_by_role("navigation", name="招聘平台设置")
    expect(platforms.get_by_role("link")).to_have_count(4)
    for path in ("/boss", "/liepin", "/51job", "/zhilian"):
        expect(platforms.locator(f'a[href="{path}"]')).to_contain_text("已收录 0")
    expect(journey).not_to_contain_text("投递中")
    if pictures:
        page.screenshot(path=pictures / "job-seeker-home.png", animations="disabled")
        (pictures / "journey.aria.txt").write_text(journey.aria_snapshot(), encoding="utf-8")
    page.keyboard.press("Tab")
    expect(page.get_by_role("link", name="跳到主要内容")).to_be_focused()
    page.keyboard.press("Enter")
    expect(page.locator("#main-content")).to_be_focused()
    button(journey, "编辑求职偏好", exact=False).press("Enter")
    expect(dialog(page).get_by_role("heading", name="求职偏好", exact=False)).to_be_visible()
    close(page)
    page.get_by_role("tab", name="今天", exact=True).press("ArrowRight")
    expect(page.get_by_role("tab", name="岗位雷达", exact=True)).to_be_focused()
    page.keyboard.press("ArrowLeft")
    expect(page.get_by_role("tab", name="今天", exact=True)).to_be_focused()
    for theme in ("dark", "light"):
        button(page, "切换深色主题" if theme == "dark" else "切换浅色主题").click()
        expect(page.locator("html")).to_have_class(theme)
        for width, height in ((1440, 900), (390, 844), (320, 760)):
            page.set_viewport_size({"width": width, "height": height})
            page.evaluate("window.scrollTo(0, 0)")
            assert_width(page)
            expect(journey).to_be_visible()
            expect(journey.get_by_role("link", name="核对候选与投递")).to_be_in_viewport()
            if pictures:
                page.screenshot(path=pictures / f"journey-{theme}-{width}.png", animations="disabled")
        page.set_viewport_size({"width": 1440, "height": 1024})
    assert not calls and not external and state(page) is None
    button(page, "准备简历").click()
    expect(page).to_have_url(origin + "/#materials")
    expect(page.get_by_role("tab", name="简历材料")).to_have_attribute("aria-selected", "true")
    expect(page.get_by_role("heading", level=1)).to_have_text("简历材料")
    assert not calls and state(page) is None
    button(page, "新建简历版本").click()
    dialog(page).get_by_label("版本名称").fill("导航回归简历")
    button(dialog(page), "保存简历版本").click()
    saved = state(page)
    assert saved["resumes"][0]["name"] == "导航回归简历"

    # Wait for this view's data before changing the URL used to scope local API fixtures.
    stats = page.get_by_text("本轮运行 AI 请求", exact=True).locator("..")
    page.get_by_role("tabpanel", name="简历材料").get_by_role("link", name="AI 与通知", exact=True).click()
    expect(page).to_have_url(origin + "/ai-config?from=materials")
    expect(page.get_by_role("heading", level=1)).to_have_text("AI 与通知")
    expect(stats).to_contain_text("37")
    page.go_back()
    expect(page).to_have_url(origin + "/#materials")
    expect(page.get_by_role("heading", level=1)).to_have_text("简历材料")
    page.go_forward()
    expect(page.get_by_role("heading", level=1)).to_have_text("AI 与通知")
    expect(stats).to_contain_text("37")
    page.reload()
    expect(stats).to_contain_text("37")
    page.get_by_role("link", name="返回简历材料").click()
    expect(page).to_have_url(origin + "/#materials")
    expect(page.get_by_role("tab", name="简历材料")).to_have_attribute("aria-selected", "true")
    expect(page.get_by_role("navigation", name="应用导航", exact=True).get_by_role("link", name="简历材料")).to_have_attribute("aria-current", "page")
    expect(page.get_by_role("heading", name="导航回归简历")).to_be_visible()
    if pictures:
        (pictures / "materials.aria.txt").write_text(page.locator("#main-content").aria_snapshot(), encoding="utf-8")
    page.go_back()
    expect(page.get_by_role("link", name="返回简历材料")).to_be_visible()
    expect(stats).to_contain_text("37")
    page.go_forward()
    expect(page.get_by_role("tab", name="简历材料")).to_have_attribute("aria-selected", "true")
    page.reload()
    expect(page.get_by_role("heading", level=1)).to_have_text("简历材料")

    assert page.goto(origin + "/env-config?from=https%3A%2F%2Fexample.invalid").status == 200
    back = page.get_by_role("link", name="返回" + FULL_SETTINGS)
    expect(back).to_have_attribute("href", "/#channels")
    back.click()
    expect(page.get_by_role("heading", level=1)).to_have_text(FULL_SETTINGS)
    expect(button(page, "刷新状态")).to_be_enabled()
    expect(page.get_by_text("本小时投递 —/—", exact=True)).to_be_visible()
    expect(page.get_by_text("本小时详情点击 —/—", exact=True)).to_be_visible()
    if pictures:
        page.screenshot(path=pictures / "strategy-light.png", animations="disabled")
    expect(page.get_by_role("link", name="BOSS 直聘", exact=True)).to_be_visible()
    page.goto(origin + "/#recruiting")
    expect(page.get_by_role("heading", level=1)).to_have_text("今天")
    page.goto(origin + "/#unknown")
    expect(page.get_by_role("heading", level=1)).to_have_text("今天")
    assert all(method == "GET" for method, _ in calls), calls
    assert not external and not page_errors and state(page) == saved, (external, page_errors)
    button(journey, "编辑求职偏好", exact=False).click()
    dialog(page).get_by_label("目标岗位关键词").fill("数据分析、产品分析、商业分析、资深数据分析工程师")
    dialog(page).get_by_label("期望地点").fill("杭州、上海")
    dialog(page).get_by_label("期望最低月薪（K）").fill("16")
    button(dialog(page), "保存偏好").click()
    page.reload()
    expect(journey).to_contain_text("资深数据分析工程师")
    expect(journey).to_contain_text("杭州、上海")
    expect(journey).to_contain_text("16K")
    page.set_viewport_size({"width": 320, "height": 760})
    assert_width(page)
    assert state(page)["preferences"]["minimumK"] == "16" and not external and not page_errors
    page.evaluate("(key) => localStorage.setItem(key, '{invalid')", KEY)
    page.reload()
    expect(page.get_by_text("本机工作台数据无法读取", exact=False)).to_be_visible()
    expect(journey).to_have_count(0)
    expect(button(page, "管理本机数据")).to_be_enabled()
    assert page.evaluate("(key) => localStorage.getItem(key)", KEY) == "{invalid"
    context.close()
    print("✓ 求职动线：仅五个求职页签，简历与设置可往返，旧招聘链接回到今天", flush=True)


def desktop(browser, origin, pictures):
    context = browser.new_context(
        viewport={"width": 1440, "height": 1024}, timezone_id="Asia/Shanghai", service_workers="block",
        reduced_motion="reduce", accept_downloads=True,
    )
    context.add_init_script("""
        Object.defineProperty(navigator, 'clipboard', {
          value: { writeText: async value => { window.workspaceTestClipboard = value } },
          configurable: true,
        })
        window.print = () => { window.workspaceTestPrinted = true }
    """)
    fixture = {"available": True, "items": [
        {"id": "501", "company": "导入公司（测试）", "title": "数据质量工程师（测试）",
         "salary": "20-25K", "location": "深圳", "sourceApplied": False, "hrName": "不应写入",
         "url": "https://example.invalid/imported/501"},
        {"id": None},
    ], "total": 2}
    calls, external, page_errors = [], [], []

    def route_request(route):
        url = route.request.url
        if url.startswith(origin + "/") and not url.startswith(origin + "/api/"):
            route.continue_()
        elif url == APPLICATION:
            external.append(url)
            route.fulfill(status=200, body="Synthetic destination only")
        else:
            parts = urlsplit(url)
            if url.startswith(origin + "/api/"):
                calls.append((route.request.method, parts.path, parts.query))
                if parts.path == "/api/workspace/history/boss":
                    route.fulfill(status=200, json=fixture)
                elif parts.path == "/api/workspace/history/liepin":
                    route.fulfill(status=200, json={"available": False, "items": [], "total": 0})
                elif parts.path == "/api/workspace/history/zhilian":
                    route.fulfill(status=503, json={"error": "fixture unavailable"})
                elif parts.path == "/api/health":
                    route.fulfill(status=200, json={"status": "UP"})
                elif parts.path == "/api/local-access/session":
                    route.fulfill(status=200, json={"configured": True, "authorized": True})
                elif parts.path == "/api/config":
                    route.fulfill(status=200, json={"success": True, "data": {}})
                else:
                    route.fulfill(status=404, json={"error": "fixture unavailable"})
            else:
                external.append(url)
                route.abort()

    context.route("**/*", route_request)
    page = context.new_page()
    page.on("pageerror", lambda error: page_errors.append(str(error)))
    page.goto(origin + "/")
    tab(page, "岗位雷达")
    expect(page.get_by_role("heading", name="从第一个机会开始")).to_be_visible()
    expect(page.get_by_role("searchbox", name="搜索岗位、公司或技能")).to_be_editable()
    assert not calls and not external and state(page) is None
    assert_width(page)
    print("✓ 静态首屏：空状态、无需后端且不会发请求", flush=True)

    button(page, "体验示例").click()
    expect(page.get_by_text("当前为示例模式", exact=False)).to_be_visible()
    tab(page, "今天")
    expect(page.get_by_role("region", name="求职流程")).to_have_count(0)
    tab(page, FULL_SETTINGS)
    expect(page.get_by_role("heading", name="示例模式不连接招聘平台")).to_be_visible()
    expect(page.get_by_role("link", name="BOSS 直聘", exact=True)).to_have_count(0)
    expect_navigation(page.get_by_role("navigation", name="应用导航", exact=True), SEEKER_TABS, {})
    tab(page, "简历材料")
    expect(button(page, "同步本机核对版")).to_have_count(0)
    tab(page, "岗位雷达")
    expect(page.get_by_text("5 个结果", exact=False)).to_be_visible()
    if pictures:
        page.screenshot(path=pictures / "desktop.png", full_page=True, animations="disabled")
    page.get_by_role("checkbox", name="对比 平台后端工程师", exact=True).check()
    page.get_by_role("checkbox", name="对比 数据产品工程师", exact=True).check()
    button(page, "查看对比").click()
    expect(dialog(page).get_by_text("平台后端工程师", exact=True)).to_be_visible()
    expect(dialog(page).get_by_text("数据产品工程师", exact=True)).to_be_visible()
    page.keyboard.press("Escape")
    expect(dialog(page)).to_have_count(0)
    expect(button(page, "查看对比")).to_be_focused()
    button(page, "更多筛选与排序").click()
    page.get_by_label("工作地点", exact=True).fill("深圳")
    page.get_by_label("最低月薪下限（K）").fill("20")
    button(page, "筛选").click()
    expect(page.get_by_text("2 个结果", exact=False)).to_be_visible()
    page.get_by_label("筛薪时保留没有可比月薪的岗位").check()
    button(page, "筛选").click()
    expect(page.get_by_text("3 个结果", exact=False)).to_be_visible()
    button(page, "保存当前筛选").click()
    dialog(page).get_by_label("筛选名称").fill("深圳精筛")
    button(dialog(page), "保存筛选").click()
    button(page, "清空筛选").click()
    expect(page.get_by_text("5 个结果", exact=False)).to_be_visible()
    button(page, "深圳精筛").click()
    expect(page.get_by_text("3 个结果", exact=False)).to_be_visible()
    expect(page.get_by_role("tab")).to_have_text(SEEKER_TABS)
    assert state(page) is None and not calls
    button(page, "退出示例").click()
    expect_navigation(page.get_by_role("navigation", name="应用导航", exact=True), SEEKER_TABS, FULL_TOOLS)
    tab(page, "岗位雷达")
    expect(page.get_by_text("0 个结果", exact=False)).to_be_visible()
    print("✓ 示例隔离：5 条岗位，筛选、保存、对比与键盘恢复焦点", flush=True)

    button(page, "录入岗位").click()
    form = dialog(page)
    form.get_by_label("公司名称").fill("回环测试公司")
    form.get_by_label("岗位描述（JD）").fill("岗位：本机后端工程师\n公司：不覆盖已有值\n地点：深圳\n薪资：21-27K\n技能：SQL、Java\n岗位职责：测试数据链路。")
    button(form, "从描述填入空白字段").click()
    expect(form.get_by_label("岗位名称")).to_have_value("本机后端工程师")
    expect(form.get_by_label("公司名称")).to_have_value("回环测试公司")
    expect(form.get_by_label("原渠道链接")).to_have_accessible_description("可不填。系统不抓取链接，也不会自动投递。")
    form.get_by_label("原渠道链接").fill("javascript:alert(1)")
    button(form, "保存岗位").click()
    expect(form.get_by_role("alert")).to_contain_text("HTTPS")
    assert state(page) is None
    form.get_by_label("原渠道链接").fill(APPLICATION)
    button(form, "保存岗位").click()
    expect(dialog(page)).to_have_accessible_name("本机后端工程师")
    dialog(page).get_by_label("跟进备注").fill("原渠道打开前的草稿")
    button(dialog(page), "前往原渠道").click()
    expect(dialog(page).get_by_text("example.invalid", exact=True)).to_be_visible()
    assert external == []
    with context.expect_page() as opened:
        dialog(page).get_by_role("link", name="确认打开原渠道").click()
    popup = opened.value
    expect(popup.locator("body")).to_contain_text("Synthetic destination only")
    assert external == [APPLICATION]
    assert state(page)["jobs"][0]["stage"] == "inbox"
    expect(dialog(page).get_by_label("跟进备注")).to_have_value("原渠道打开前的草稿")
    popup.close()
    close(page)
    print("✓ 手工录入：提取字段、拒绝非法链接、二次确认且不自动标投递", flush=True)

    tab(page, "简历材料")
    button(page, "新建简历版本").click()
    dialog(page).get_by_label("版本名称").fill("本地测试简历")
    dialog(page).get_by_label("可证实的技能").fill("SQL、JavaScript")
    dialog(page).get_by_label("项目证据").fill("维护数据链路，复现并处理了一条字段缺失异常。")
    button(dialog(page), "保存简历版本").click()
    button(page, "预览简历").click()
    button(dialog(page), "打印 / 另存 PDF").click()
    assert page.evaluate("window.workspaceTestPrinted")
    page.emulate_media(media="print")
    expect(page.locator(".ws-resume-print")).to_be_visible()
    expect(page.locator(".ws-resume-print")).to_contain_text("本地测试简历")
    expect(page.locator("#main-content")).to_be_hidden()
    assert page.pdf(prefer_css_page_size=True).startswith(b"%PDF-")
    page.emulate_media(media="screen")
    close(page)
    pick(page.get_by_label("选择准备面试的岗位"), state(page)["jobs"][0]["id"])
    expect(page.get_by_text("可核实的结果", exact=False)).to_be_visible()

    tab(page, "岗位雷达")
    button(page, "本机后端工程师").click()
    detail = dialog(page)
    pick(detail.get_by_label("关联简历版本"), state(page)["resumes"][0]["id"])
    detail.get_by_text("逐项核对简历证据", exact=True).click()
    expect(detail.get_by_text("SQL · 找到线索", exact=True)).to_be_visible()
    expect(detail.get_by_text("Java · 待补证据", exact=True)).to_be_visible()
    detail.get_by_text("预览与复制开场文案", exact=True).click()
    button(detail, "复制投递文案").click()
    expect(detail.get_by_text("已复制", exact=True)).to_be_visible()
    assert "回环测试公司" in page.evaluate("window.workspaceTestClipboard")
    detail.get_by_label("核对岗位信息与招聘方").check()
    pick(detail.get_by_label("求职进度"), "applied")
    today = page.evaluate("() => new Date().toLocaleDateString('sv-SE')")
    detail.get_by_label("下一次跟进").fill(today)
    detail.get_by_label("跟进备注").fill("合成测试反馈")
    button(detail, "保存进度与准备").click()
    page.reload()
    tab(page, "求职进度")
    expect(page.get_by_role("heading", name="今天与逾期", exact=False)).to_be_visible()
    due = page.get_by_role("tabpanel", name="求职进度").get_by_role("listitem").filter(
        has=button(page, "本机后端工程师 · 回环测试公司"),
    )
    expect(due.get_by_text("今天", exact=True)).to_be_visible()
    assert state(page)["jobs"][0]["appliedOn"] == today
    assert state(page)["jobs"][0]["prep"] == ["confirmed"]
    print("✓ 简历与跟进：证据线索、PDF 打印排版、文案、日期与刷新保留", flush=True)

    tab(page, "岗位雷达")
    wait_for_jobs = len(state(page)["jobs"])
    button(page, "导入本机记录").click()
    source = dialog(page)
    button(source, "预览本机记录").click()
    expect(source.get_by_text("数据质量工程师（测试）")).to_be_visible()
    assert len(state(page)["jobs"]) == wait_for_jobs
    source.get_by_label("选择本页全部").check()
    button(source, "导入所选（1）").click()
    expect(source.get_by_text("导入 1 条，跳过 0 条重复记录。")).to_be_visible()
    source.get_by_label("选择本页全部").check()
    button(source, "导入所选（1）").click()
    expect(source.get_by_text("导入 0 条，跳过 1 条重复记录。")).to_be_visible()
    imported = next(row for row in state(page)["jobs"] if row["source"] == "boss")
    assert not imported["sourceApplied"] and not imported["appliedOn"] and "不应写入" not in json.dumps(imported, ensure_ascii=False)
    close(page)
    imported_title = imported["title"]
    article = page.get_by_role("article").filter(has=button(page, imported_title))
    button(article, "收藏").click()
    button(article, imported_title).click()
    detail = dialog(page)
    pick(detail.get_by_label("关联简历版本"), state(page)["resumes"][0]["id"])
    for label in ("核对岗位信息与招聘方", "选好简历，检查真实项目证据", "检查附件和投递文案"):
        detail.get_by_label(label).check()
    detail.get_by_label("跟进备注").fill("本机备注不能被来源刷新替换")
    button(detail, "保存进度与准备").click()
    tab(page, "今天")
    worklist = page.get_by_role("region", name="投递待办")
    expect(button(worklist, "待本人投递 · 1")).to_be_visible()
    before = state(page)

    fixture["items"][0].update(sourceApplied=True, salary="25-30K")
    tab(page, "岗位雷达")
    button(page, "导入本机记录").click()
    button(source, "预览本机记录").click()
    expect(source.get_by_text("来源标记已投递", exact=True)).to_be_visible()
    assert state(page) == before
    page.set_viewport_size({"width": 320, "height": 850})
    assert_width(page)
    source.get_by_label("选择本页全部").check()
    button(source, "导入所选（1）").click()
    expect(source.get_by_text("已补充 1 条来源投递线索", exact=False)).to_be_visible()
    assert state(page) == dict(before, jobs=[
        dict(row, sourceApplied=True) if row["id"] == imported["id"] else row for row in before["jobs"]
    ])
    page.set_viewport_size({"width": 1440, "height": 1024})
    pick(source.get_by_label("选择来源"), "liepin")
    button(source, "预览本机记录").click()
    expect(source.get_by_text("当前数据库未保存这个来源的岗位历史。", exact=False)).to_be_visible()
    pick(source.get_by_label("选择来源"), "zhilian")
    button(source, "预览本机记录").click()
    expect(source.get_by_role("alert")).to_contain_text("503")
    close(page)
    tab(page, "今天")
    expect(button(worklist, "待本人投递 · 0")).to_be_visible()
    expect(button(worklist, "先核实 · 1")).to_be_visible()
    expect(button(worklist, "本人确认已投 · 0")).to_be_visible()
    button(worklist, "先核实 · 1").click()
    expect(worklist.get_by_text("历史来源标记曾投递，不等于本人确认。")).to_be_visible()
    assert [call for call in calls if call[1] != "/api/local-access/session"] == [
        ("GET", f"/api/workspace/history/{channel}", "page=1&size=60")
        for channel in ("boss", "boss", "liepin", "zhilian")
    ]
    print("✓ 本机导入：先预览、重复刷新仅补来源线索、移入先核实，失败不写入；320px", flush=True)

    # Old workspaces can contain records from the removed editor. Normal edits must not discard them.
    stamp = "2026-11-28T12:00:00.000Z"
    legacy = {
        "openings": [{"id": "legacy-opening", "title": "旧版保留职位", "team": "", "location": "", "salary": "",
                      "workplace": "unknown", "seats": 1, "stage": "paused", "description": "", "criteria": "", "updatedAt": stamp}],
        "candidates": [{"id": "legacy-candidate", "openingId": "legacy-opening", "alias": "旧版保留代号", "source": "",
                        "stage": "screening", "followUp": "", "evidence": "合成兼容记录", "updatedAt": stamp}],
    }
    page.evaluate("([key, data]) => localStorage.setItem(key, JSON.stringify(data))", [KEY, {**state(page), **legacy}])
    page.reload()
    tab(page, "简历材料")
    button(page, "新建简历版本").click()
    dialog(page).get_by_label("版本名称").fill("保留旧数据测试")
    button(dialog(page), "保存简历版本").click()
    expect(page.get_by_role("heading", name="保留旧数据测试")).to_be_visible()
    backed_up = state(page)
    assert all(backed_up[key] == records for key, records in legacy.items())
    expect(page.get_by_text("旧版保留代号", exact=True)).to_have_count(0)
    print("✓ 旧版数据：编辑求职资料不丢失旧字段，也不展示旧记录", flush=True)

    button(page, "本机数据").click()
    page.evaluate("localStorage.setItem('workspace-test-sentinel', 'keep')")
    with TemporaryDirectory() as temp:
        backup = Path(temp) / "backup.json"
        with page.expect_download() as info:
            button(dialog(page), "下载工作台备份").click()
        info.value.save_as(backup)
        assert json.loads(backup.read_text(encoding="utf-8")) == backed_up
        dialog(page).get_by_label("选择本机备份").set_input_files({"name": "bad.json", "mimeType": "application/json", "buffer": b"{"})
        expect(dialog(page).get_by_role("alert")).to_contain_text("不是有效的 JSON")
        assert state(page) == backed_up
        verify_replacement_conflicts(page, origin, backup, backed_up["jobs"][0])
        button(dialog(page), "清空本机工作台").click()
        button(dialog(page), "确认清空工作台").click()
        assert state(page) is None
        assert page.evaluate("localStorage.getItem('workspace-test-sentinel')") == "keep"
        button(page, "本机数据").click()
        dialog(page).get_by_label("选择本机备份").set_input_files(backup)
        expect(dialog(page).get_by_text("旧版历史记录会随备份一起恢复，不在求职工作台中展示。")).to_be_visible()
        expect(button(dialog(page), "恢复备份")).to_be_disabled()
        dialog(page).get_by_label("我确认使用这份备份覆盖当前工作台。").check()
        button(dialog(page), "恢复备份").click()
        assert state(page) == backed_up
    print("✓ 本机备份：坏文件不覆盖、跨标签过期恢复与清空均拒绝、重新确认可恢复、其他键不变", flush=True)

    page.goto(origin + "/env-config")
    expect(page.get_by_role("navigation", name="应用导航", exact=True).get_by_role("link", name=FULL_SETTINGS)).to_have_attribute("aria-current", "location")
    page.get_by_role("navigation", name="应用导航", exact=True).get_by_role("link", name="今天").click()
    expect(page.get_by_role("heading", level=1)).to_have_text("今天")
    button(page, "查看待跟进").click()
    expect(page.get_by_role("heading", name="今天与逾期", exact=False)).to_be_visible()
    assert not page_errors, page_errors
    assert external == [APPLICATION], external
    assert all(method == "GET" for method, _, _ in calls)
    print("✓ 回归：旧入口仍可访问，工作台无第三方请求或脚本异常", flush=True)
    context.close()


def verify_replacement_conflicts(page, origin, backup, target):
    tools = dialog(page)
    file_input = tools.get_by_label("选择本机备份（JSON）")
    confirm = tools.get_by_label("我确认使用这份备份覆盖当前工作台。")
    restore = button(tools, "恢复备份")
    start_clear = button(tools, "清空本机工作台")
    clear = button(tools, "确认清空工作台")
    stale = tools.get_by_role("alert").filter(has_text="未改动任何记录")
    later = page.context.new_page()

    def save_latest(note):
        later.goto(origin + "/#radar?" + urlencode({"job": target["id"]}))
        listing = dialog(later)
        expect(listing.get_by_role("heading", name=target["title"], exact=True)).to_be_visible()
        listing.get_by_label("跟进备注").fill(note)
        button(listing, "保存进度与准备").click()
        expect(listing).to_have_count(0)
        saved = state(later)
        assert next(row for row in saved["jobs"] if row["id"] == target["id"])["note"] == note
        return saved

    try:
        file_input.set_input_files(backup)
        confirm.check()
        saved = save_latest("在备份预览后从另一标签保存")
        restore.press("Enter")
        expect(stale).to_be_visible()
        expect(file_input).to_be_focused()
        expect(restore).to_have_count(0)
        assert state(page) == saved

        file_input.set_input_files(backup)
        expect(restore).to_be_disabled()
        confirm.check()
        start_clear.click()
        expect(restore).to_have_count(0)
        file_input.set_input_files(backup)
        expect(clear).to_have_count(0)
        expect(restore).to_be_disabled()

        start_clear.click()
        saved = save_latest("在清空预览后从另一标签保存")
        clear.press("Enter")
        expect(stale).to_be_visible()
        expect(start_clear).to_be_focused()
        expect(clear).to_have_count(0)
        assert state(page) == saved
        assert page.evaluate("localStorage.getItem('workspace-test-sentinel')") == "keep"
    finally:
        later.close()


def mobile(browser, origin, pictures):
    context = browser.new_context(viewport={"width": 390, "height": 844}, is_mobile=True, has_touch=True, reduced_motion="reduce", service_workers="block")
    context.route("**/*", lambda route: route.continue_() if route.request.url.startswith(origin + "/") else route.abort())
    page = context.new_page()
    page.goto(origin + "/")
    tab(page, "岗位雷达")
    button(page, "体验示例").click()
    expect(page.get_by_role("tab")).to_have_text(SEEKER_TABS)
    assert_width(page)
    page.get_by_role("tab", name="岗位雷达", exact=True).press("ArrowRight")
    expect(page.get_by_role("tab", name="求职进度", exact=True)).to_have_attribute("aria-selected", "true")
    tab(page, "岗位雷达")
    if pictures:
        page.screenshot(path=pictures / "mobile.png", full_page=True, animations="disabled")
    page.get_by_text("应用菜单", exact=True).click()
    mobile_nav = page.get_by_role("navigation", name="移动端应用导航")
    expect_navigation(mobile_nav, SEEKER_TABS, {})
    channel_link = mobile_nav.get_by_role("link", name=FULL_SETTINGS)
    channel_link.press("Enter")
    expect(page.locator("#main-content")).to_be_focused()
    expect(page.get_by_role("heading", name="示例模式不连接招聘平台")).to_be_visible()
    expect(channel_link).to_be_hidden()
    tab(page, "岗位雷达")
    button(page, "切换深色主题").click()
    expect(page.locator("html")).to_have_class("dark")
    button(page, "平台后端工程师").click()
    expect(dialog(page)).to_be_visible()
    assert dialog(page).evaluate("(item) => item.scrollWidth <= item.clientWidth")
    assert_width(page)
    if pictures:
        page.screenshot(path=pictures / "mobile-dark-detail.png", animations="disabled")
    page.set_viewport_size({"width": 320, "height": 760})
    assert dialog(page).evaluate("(item) => item.scrollWidth <= item.clientWidth")
    assert_width(page)
    context.close()
    print("✓ 手机 390/320px：导航、键盘切换、主题与长内容弹窗无横向溢出", flush=True)


def legacy_city_keyboard(page):
    trigger = page.get_by_label("工作城市")
    trigger.evaluate("item => item.scrollIntoView({block:'center'})")
    dropdown = page.locator(".dropdown-panel")

    # The first Escape can arrive as soon as the portal appears, not after a delayed listener.
    trigger.evaluate("""item => {
      const onceVisible = new MutationObserver(() => {
        if (!document.querySelector('.dropdown-panel')) return;
        onceVisible.disconnect();
        item.dataset.escapeExercised = 'true';
        item.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape', bubbles: true}));
      });
      onceVisible.observe(document.body, {childList: true, subtree: true});
      item.click();
    }""")
    expect(trigger).to_have_attribute("data-escape-exercised", "true")
    expect(dropdown).to_have_count(0)

    trigger.click()
    expect(dropdown.get_by_text("示例城市")).to_be_visible()
    assert dropdown.evaluate("item => item.getBoundingClientRect().bottom <= innerHeight")
    page.keyboard.press("Escape")
    expect(dropdown).to_have_count(0)
    expect(trigger).to_be_focused()
    trigger.press("Enter")
    expect(button(dropdown, "请选择城市")).to_be_focused()
    page.keyboard.press("Tab")
    expect(button(dropdown, "示例城市")).to_be_focused()
    page.keyboard.press("Space")
    expect(dropdown).to_have_count(0)
    expect(trigger).to_have_text("示例城市")
    expect(trigger).to_be_focused()

    trigger.click()
    last_city = button(dropdown, "合成候选城市 12")
    last_city.click()
    expect(trigger).to_have_text("合成候选城市 12")
    # Reopen a new panel, not an exiting portal with the mouse's previous scroll position.
    expect(dropdown).to_have_count(0)
    trigger.press("Enter")
    expect(last_city).to_be_focused()
    assert dropdown.evaluate("""panel => {
      const selected = panel.querySelector('button[aria-pressed="true"]');
      const choice = selected.getBoundingClientRect();
      const top = panel.getBoundingClientRect().top + panel.clientTop;
      return choice.top >= top - 1 && choice.bottom <= top + panel.clientHeight + 1
        && selected.offsetTop >= panel.scrollTop - 1
        && selected.offsetTop + selected.offsetHeight <= panel.scrollTop + panel.clientHeight + 1;
    }"""), "keyboard focused selection is clipped inside the legacy dropdown-panel"
    elsewhere = button(page, "手动输入")
    elsewhere.focus()
    expect(dropdown).to_have_count(0)
    page.keyboard.press("Escape")
    expect(elsewhere).to_be_focused()


def legacy_routes(browser, origin):
    routes = {
        "/": "今天", "/env-config": "环境配置", "/ai-config": "AI 与通知",
        "/boss": "BOSS 直聘", "/liepin": "猎聘配置", "/51job": "51job配置", "/zhilian": "智联招聘配置",
        "/liepin/analysis": "猎聘投递分析", "/boss/analysis": "Boss 投递分析", "/51job/analysis": "51job 投递分析", "/zhilian/analysis": "智联 投递分析",
    }
    for width, height in ((1440, 1024), (390, 844), (320, 760)):
        for theme in ("light", "dark"):
            context = browser.new_context(
                viewport={"width": width, "height": height}, service_workers="block", reduced_motion="reduce",
            )
            context.add_init_script(f"if (location.origin === {json.dumps(origin)}) localStorage.setItem('theme', '{theme}')")
            calls, blocked, page_errors = [], [], []
            local_route(context, origin, calls, blocked)
            context.on("page", lambda tab, errors=page_errors: tab.on("pageerror", lambda error: errors.append(str(error))))
            page = context.new_page()
            for path, title in routes.items():
                previous_reads = len(calls)
                if path == "/":
                    response = page.goto(origin + path)
                else:
                    with page.expect_response(origin + "/api/local-access/session", timeout=6000) as session:
                        response = page.goto(origin + path)
                    assert session.value.ok and session.value.json()["authorized"] is True, (width, theme, path)
                assert response and response.status == 200, path
                expect(page.locator("html")).to_have_class(theme)
                heading = page.get_by_role("heading", level=1)
                expect(heading).to_have_text(title)
                assert heading.evaluate("(item) => !!item.closest('.app-page-header')"), path
                if path == "/":
                    assert not calls, calls
                    shell = page.locator("#main-content").evaluate("item => getComputedStyle(item).backgroundColor")
                    size = heading.evaluate("item => getComputedStyle(item).fontSize")
                else:
                    expect(page.get_by_role("link", name="返回" + FULL_SETTINGS)).to_have_attribute("href", "/#channels")
                    assert page.locator("#main-content").evaluate("item => getComputedStyle(item).backgroundColor") == shell, path
                    assert heading.evaluate("item => getComputedStyle(item).fontSize") == size, path
                if path == "/boss":
                    expect(page.locator("[aria-label='BOSS 可用额度']")).to_contain_text("详情剩余 33 次")
                    expect(button(page, "抓岗预览（AI 可选，不投递）")).to_be_disabled()
                    expect(button(page, "按规则重新找岗并发起沟通")).to_be_disabled()
                if path in ("/boss", "/liepin", "/51job", "/zhilian"):
                    expect(page.get_by_text("暂时无法读取任务进度", exact=False)).to_have_count(0)
                if path == "/env-config":
                    switch = page.get_by_role("switch", name="企业微信发送开关")
                    expect(switch).to_have_attribute("aria-checked", "false")
                    switch.press("Space")
                    expect(switch).to_have_attribute("aria-checked", "true")
                if path == "/ai-config":
                    expect(page.get_by_label("API Key", exact=True)).to_have_attribute("type", "password")
                    expect(button(page, "示例模型")).to_have_attribute("aria-pressed", "true")
                    expect(page.get_by_text("本轮运行 AI 请求", exact=True).locator("..")).to_contain_text("37")
                if path.endswith("/analysis"):
                    expect(page.locator("canvas").first).to_be_visible()
                    assert calls[previous_reads:].count(("GET", "/api/match/schedule")) == 1
                    expect(page.get_by_text("未能读取定向任务", exact=False)).to_have_count(0)
                if path == "/liepin":
                    legacy_city_keyboard(page)
                    tab(page, "投递分析")
                    expect(page.get_by_text("岗位列表", exact=True)).to_be_visible()
                    expect(page.get_by_role("tab", name="投递分析")).to_have_attribute("aria-selected", "true")
                assert_width(page)
            assert not blocked and not page_errors, (width, theme, blocked, page_errors)
            assert state(page) is None
            context.close()
    print("✓ 11 个直达页与猎聘内嵌分析：1440/390/320px × 深浅主题，含原表单与浮层", flush=True)


def delivery_analysis(browser, origin, pictures):
    """A real tab and export under synthetic, read-only platform APIs."""
    context = browser.new_context(viewport={"width": 1536, "height": 1024}, reduced_motion="reduce", service_workers="block")
    page = context.new_page()
    blocked, errors, requests = [], [], []
    local_route(context, origin, [], blocked)
    page.on("pageerror", lambda error: errors.append(str(error)))
    context.add_init_script("if(!localStorage.getItem('theme')) localStorage.setItem('theme','light')")

    def pairs(names, counts):
        return [{"name": name, "value": value} for name, value in zip(names, counts, strict=True)]

    def records(route):
        parts = urlsplit(route.request.url)
        assert route.request.method == "GET"
        query = dict(parse_qsl(parts.query))
        requests.append((parts.path, query.copy()))
        keyword = query.get("keyword")
        total = 1 if keyword else 500
        if parts.path.endswith("/stats"):
            if keyword == "异常样本":
                route.fulfill(json={"kpi": {}, "charts": {}})
                return
            counts = [0, 0, 1, 0, 0] if keyword else [39, 89, 148, 119, 75]
            route.fulfill(json={
                "kpi": {"total": total, "delivered": 1 if keyword else 29, "pending": 0 if keyword else 371,
                        "filtered": 0 if keyword else 100, "failed": 0, "avgMonthlyK": 17.5 if keyword else 20.34},
                "charts": {
                    "byIndustry": pairs(["计算机软件", "互联网", "电子商务", "智能硬件", "电子与半导体", "通信", "智能制造"],
                                        [90, 87, 51, 28, 22, 16, 15]),
                    "byCompany": pairs(["云岚科技", "星河创新", "远山智能"], [9, 8, 4]),
                    "byCity": pairs(["深圳", "广州", "杭州"], [280, 160, 60]),
                    "byExperience": pairs(["3-5年", "5-10年", "1-3年", "经验不限", "10年以上"], [176, 141, 98, 59, 26]),
                    "byDegree": pairs(["本科", "大专", "学历不限", "硕士"], [338, 113, 39, 10]),
                    "hrActivity": [] if keyword else pairs(["今日活跃", "本周活跃"], [98, 61]),
                    "salaryBuckets": [{"bucket": name, "value": count} for name, count in
                                      zip(["0-10K", "10-15K", "15-20K", "20-25K", ">=25K"], counts, strict=True)],
                },
            })
            return
        index, size = int(query["page"]), int(query["size"])
        start = (index - 1) * size
        items = [{"id": n + 1, "jobName": "供应链产品经理" if not n else f"合成岗位 {n + 1}",
                  "companyName": "云岚科技" if not keyword else "=测试公司", "location": "深圳",
                  "salary": "15-20K·14薪", "experience": "3-5年", "degree": "本科", "hrName": "示例 HR",
                  "jobUrl": APPLICATION if n else "javascript:alert(1)", "hrActiveStatus": "刚刚活跃",
                  "deliveryStatus": "已投递" if n < 29 else ("未投递" if n < 400 else "已过滤"),
                  "jobDescription": "双休，五险一金，年度体检。", "recruitmentStatus": "招聘中"}
                 for n in range(start, min(start + size, total))]
        route.fulfill(json={"items": items, "page": index, "size": size, "total": total})

    for name in ("stats", "list"):
        context.route(origin + "/api/boss/" + name + "**", records)
    page.goto(origin + "/boss")
    tab(page, "投递分析")
    panel = page.get_by_role("region", name="投递分析", exact=True)
    expect(panel.get_by_role("region", name="投递概览")).to_contain_text("20.34K")
    expect(panel.get_by_text("5.8%", exact=True)).to_be_visible()
    expect(panel.get_by_text("470 个有效样本")).to_be_visible()
    expect(panel.get_by_text("岗位列表", exact=True)).to_be_visible()
    assert panel.locator("canvas").evaluate("""c => c.getContext('2d').getImageData(0,0,360,360).data.some(x => x)""")
    assert_width(page)
    button(page, "展开侧边栏").click()
    for theme, width, height in (("light", 1536, 1090), ("dark", 1536, 1090), ("light", 390, 850)):
        if page.locator("html").get_attribute("class") != theme:
            button(page, "切换深色主题" if theme == "dark" else "切换浅色主题").click()
            expect(page.locator("html")).to_have_class(theme)
        page.set_viewport_size({"width": width, "height": height})
        assert_width(page)
        page.wait_for_function("""() => {
            const c = document.querySelector('canvas')
            const [r,g,b] = c.getContext('2d').getImageData(330,180,1,1).data
            return getComputedStyle(c.closest('section').querySelectorAll('li i')[1]).backgroundColor ===
                'rgb(' + [r,g,b].join(', ') + ')'
        }""", timeout=4000)
        if pictures:
            page.get_by_role("tab", name="投递分析").evaluate("node => window.scrollTo(0, node.getBoundingClientRect().top + scrollY - 18)")
            page.screenshot(path=pictures / f"analytics-{theme}-{width}.png", animations="disabled")
    page.set_viewport_size({"width": 1536, "height": 1024})
    button(panel, "展开 7 项行业").click()
    expect(panel.get_by_text("智能制造", exact=True)).to_be_visible()
    button(panel, "公司").click()
    expect(panel.get_by_text("远山智能", exact=True)).to_be_visible()
    button(panel, "学历").click()
    expect(panel.get_by_text("学历不限", exact=True)).to_be_visible()
    button(panel, "HR 活跃").click()
    activity = panel.get_by_role("list", name="HR 活跃岗位数")
    expect(activity).to_contain_text("今日活跃98")
    expect(activity).not_to_contain_text("示例 HR")
    expect(panel.get_by_text("按采集时的活跃状态统计，不代表当前在线。")).to_be_visible()
    button(panel, "查看岗位详情：供应链产品经理 · 云岚科技").click()
    expect(dialog(page)).to_contain_text("双休，五险一金")
    expect(dialog(page).get_by_role("link")).to_have_count(0)
    dialog(page).get_by_text("选择或复制岗位原文").click()
    button(dialog(page), "全选").click()
    assert dialog(page).locator("textarea").evaluate("e => e.selectionEnd === e.value.length && !e.selectionStart")
    page.keyboard.press("Escape")
    expect(dialog(page)).to_have_count(0)
    button(panel, "下一页").click()
    expect(panel.get_by_text("合成岗位 21", exact=True)).to_be_visible()
    button(panel, "更多筛选").click()
    panel.get_by_label("最低月薪 (K)").fill("25")
    panel.get_by_label("最高月薪 (K)").fill("20")
    expect(button(panel, "应用筛选")).to_be_disabled()
    expect(button(panel, "导出 CSV")).to_be_disabled()
    panel.get_by_label("最低月薪 (K)").fill("12.5")
    panel.get_by_label("过滤猎头岗位").check()
    panel.get_by_label("城市").fill("深圳")
    button(panel, "已投递").click()
    panel.get_by_label("搜索岗位").fill("供应链")
    for width in (390, 320, 820, 1440):
        page.set_viewport_size({"width": width, "height": 880})
        assert_width(page)
    panel.get_by_label("搜索岗位").press("Enter")
    expect(panel.get_by_role("region", name="投递概览")).to_contain_text("17.5K")
    expect(button(panel, "HR 活跃")).to_have_count(0)
    with page.expect_download() as received:
        button(panel, "导出 CSV").click()
    csv = received.value.path().read_text(encoding="utf-8-sig")
    assert "'=测试公司" in csv and "javascript:" not in csv and len(csv.splitlines()) == 2
    assert {path for path, _ in requests[-3:]} == {"/api/boss/stats", "/api/boss/list"}
    for _, query in requests[-3:]:
        assert query.pop("page", "1") == "1"
        query.pop("size", None)
        assert query == {"minK": "12.5", "maxK": "20", "filterHeadhunter": "true", "keyword": "供应链",
                         "location": "深圳", "statuses": "已投递"}, query
    panel.get_by_label("搜索岗位").fill("异常样本")
    button(panel, "应用筛选").click()
    expect(panel.get_by_role("alert")).to_contain_text("统计数据不完整")
    expect(panel.get_by_role("region", name="投递概览")).to_have_count(0)
    expect(panel.get_by_text("岗位列表", exact=True)).to_be_visible()
    button(panel, "重置").click()
    expect(panel.get_by_role("region", name="投递概览")).to_contain_text("20.34K")
    panel.get_by_role("link", name="查看本人登记的回复与面试", exact=False).click()
    expect(page.locator("#outcomes")).to_have_js_property("open", True)
    expect(page.locator("#outcomes")).to_contain_text("暂无完整观察样本")

    def other_history(route):
        parts = urlsplit(route.request.url)
        assert route.request.method == "GET"
        platform = parts.path.split("/")[2]
        query = dict(parse_qsl(parts.query))
        if parts.path.endswith("/stats"):
            return route.fulfill(json={
                "kpi": {"total": 1, "delivered": 0, "pending": 1, "filtered": 0, "failed": 0, "avgMonthlyK": 17.5},
                "charts": {"byCity": pairs(["成都"], [1]), "byExperience": [], "byDegree": [], "byCompany": [],
                           "byIndustry": [], "hrActivity": pairs(["旧版姓名"], [1]),
                           "salaryBuckets": [{"bucket": "15-20K", "value": 1}]},
            })
        row = {"id": 12, "companyName": "合成公司", "jobName": "合成岗位", "salary": "1.5-2万/月",
               "location": "成都", "deliveryStatus": "未投递"}
        if platform == "liepin":
            row = {"jobId": 27, "compName": "合成公司", "jobTitle": "合成岗位", "jobSalaryText": "1.5-2万/月",
                   "jobArea": "成都", "delivered": 0}
        if platform == "zhilian":
            row["jobTitle"] = row.pop("jobName")
        route.fulfill(json={"items": [row], "page": 1, "size": int(query["size"]), "total": 1})

    for platform in ("liepin", "51job", "zhilian"):
        for name in ("stats", "list"):
            context.route(f"{origin}/api/{platform}/{name}**", other_history)
        page.goto(f"{origin}/{platform}/analysis")
        expect(panel.get_by_role("region", name="投递概览")).to_contain_text("17.5K")
        expect(button(panel, "HR 活跃")).to_have_count(0)
        expect(button(panel, "查看岗位详情：合成岗位 · 合成公司")).to_be_visible()
        button(panel, "城市").click()
        expect(panel.get_by_role("list", name="城市岗位数")).to_contain_text("成都")
        with page.expect_download() as other_file:
            button(panel, "导出 CSV").click()
        exported = other_file.value.path().read_text(encoding="utf-8-sig")
        assert all(text in exported for text in ("合成公司", "合成岗位", "1.5-2万/月", "未投递"))
        assert "旧版姓名" not in exported
        assert_width(page)
    assert not blocked and not errors, (blocked, errors)
    context.close()
    print("✓ 投递分析：深浅主题、四档宽度、图表切换、筛选快照、明细与 CSV、异常响应恢复", flush=True)


def environment_save(browser, origin):
    context = browser.new_context(service_workers="block")
    blocked, saved = [], []
    local_route(context, origin, [], blocked)

    def mock_save(route):
        request = route.request
        if request.method == "POST":
            saved.append(request.post_data_json)
            success = len(saved) != 2
            route.fulfill(status=200 if success else 503, json={"success": success})
        else:
            route.fallback()

    context.route(origin + "/api/config", mock_save)
    page = context.new_page()
    page.goto(origin + "/env-config")
    model = page.get_by_label("AI模型", exact=True)
    expect(model).to_be_editable()
    expect(page.get_by_label("API Key", exact=True)).to_have_value("")
    expect(page.get_by_label("Webhook URL", exact=True)).to_have_value("")
    for value, message in (("fixture-v1", "保存成功"), ("fixture-v2", "保存配置失败：网络或服务异常。")):
        model.fill(value)
        button(page, "保存配置").click()
        expect(dialog(page)).to_contain_text(message)
        button(dialog(page), "知道了").click()
        expect(dialog(page)).to_have_count(0)

    model.fill("")
    page.get_by_label("保存时清除 API 密钥").check()
    button(page, "保存配置").click()
    expect(dialog(page)).to_contain_text("保存成功")
    assert saved == [
        {"MODEL": "fixture-v1", "BOT_IS_SEND": "0"},
        {"MODEL": "fixture-v2", "BOT_IS_SEND": "0"},
        {"API_KEY": "", "BOT_IS_SEND": "0"},
    ]
    assert not blocked, blocked
    context.close()
    print("✓ 环境配置：不回填、留空保留、显式清除及保存失败提示", flush=True)


def authorization(browser, origin, pictures):
    context = browser.new_context(service_workers="block")
    calls, blocked = [], []
    local_route(context, origin, calls, blocked)
    access_code = "synthetic-access-code-" * 2
    session = {"configured": False, "authorized": False}

    def mock_session(route):
        request = route.request
        if request.method == "POST":
            calls.append(("POST", "/api/local-access/session"))
            session["authorized"] = request.post_data_json == {"code": access_code}
        route.fulfill(status=401 if request.method == "POST" and not session["authorized"] else 200, json=session)

    context.route(origin + "/api/local-access/session", mock_session)
    page = context.new_page()
    page.goto(origin + "/ai-config?from=materials")
    expect(page.get_by_role("heading", level=1)).to_have_text("本地授权")
    expect(page.get_by_text("GETJOBS_LOCAL_ACCESS_CODE", exact=True)).to_be_visible()
    expect(page.get_by_label("本地访问码")).to_have_count(0)
    expect(page.get_by_role("link", name="返回简历材料")).to_be_visible()
    assert all(path == "/api/health" for _, path in calls)
    session["configured"] = True
    button(page, "重新检查").click()
    access = page.get_by_label("本地访问码")
    expect(access).to_have_attribute("type", "password")
    expect(access).to_have_attribute("aria-describedby", "local-access-help")
    expect(page.locator("#local-access-help")).to_contain_text("复制访问码")
    expect(page.locator("#local-access-help")).to_contain_text("复制失败")
    if pictures:
        page.screenshot(path=pictures / "local-access.png", animations="disabled")
    access.fill("wrong-synthetic-code-" * 2)
    button(page, "解锁此浏览器").click()
    expect(page.locator("#main-content").get_by_role("alert")).to_have_text("访问码不正确。")
    expect(access).to_have_value("")
    assert all(path in {"/api/health", "/api/local-access/session"} for _, path in calls)
    access.fill(access_code)
    button(page, "解锁此浏览器").click()
    expect(page.get_by_role("heading", level=1)).to_have_text("AI 与通知")
    expect(page.get_by_label("API Key", exact=True)).to_have_value("")
    assert page.evaluate("Object.values(localStorage).every(value => !value.includes('synthetic-access-code'))")
    page.reload()
    expect(page.get_by_role("heading", level=1)).to_have_text("AI 与通知")
    assert not blocked, blocked
    context.close()
    print("✓ 本地授权：未设置提示、拒绝错误码、通过后才加载表单和刷新状态", flush=True)


def notify_save(browser, origin, portable=False):
    context = browser.new_context(service_workers="block")
    blocked, saved = [], []
    local_route(context, origin, [], blocked)
    state = {"feishuConfigured": True, "wechatConfigured": True}

    def mock_notify(route):
        if route.request.method == "PUT":
            payload = route.request.post_data_json
            saved.append(payload)
            if "feishuWebhook" in payload:
                state["feishuConfigured"] = bool(payload["feishuWebhook"])
        route.fulfill(status=200, json={"success": True, "data": state})

    context.route(origin + "/api/notify/config", mock_notify)
    page = context.new_page()
    page.goto(origin + "/ai-config")
    tab(page, "消息通知")
    expect(page.get_by_role("switch", name="微信双向遥控开关")).to_have_count(0 if portable else 1)
    expect(page.get_by_label("飞书 Webhook", exact=True)).to_have_value("")
    expect(page.get_by_label("企业微信 Webhook", exact=True)).to_have_value("")
    button(page, "保存通知配置").click()
    expect(page.get_by_text("通知配置已保存", exact=True)).to_be_visible()
    assert "feishuWebhook" not in saved[0] and "wechatWebhook" not in saved[0]
    assert ("clawbotRemoteEnabled" in saved[0]) == (not portable)
    page.get_by_label("保存时清除飞书 Webhook", exact=True).check()
    button(page, "保存通知配置").click()
    expect(page.get_by_label("保存时清除飞书 Webhook", exact=True)).to_have_count(0)
    assert saved[1]["feishuWebhook"] == "" and "wechatWebhook" not in saved[1]
    assert not blocked, blocked
    context.close()
    print("✓ 通知配置：分别保留与清除两个渠道，不触发发送", flush=True)


def service_settings(browser, origin, portable=False, pictures=None):
    context = browser.new_context(service_workers="block", viewport={"width": 390, "height": 844})
    calls, blocked, actions, errors = [], [], [], []
    local_route(context, origin, calls, blocked)
    service = {"key": "deepseek", "label": "DeepSeek", "apiKeyConfigured": True, "configured": True,
               "baseUrlUpdatedAt": "2026-12-18T08:00:00",
               "baseUrlConfigured": True, "modelConfigured": True, "defaultModel": "deepseek-flash",
               "defaultBaseUrl": "https://api.deepseek.com/v1", "apiKeyUpdatedAt": "2026-12-18T08:01:30"}
    demo = "synthetic-browser-only"
    state = {"enabled": True, "credentialConfigured": True, "available": True}
    jev_checks, registry_writes = [], []
    registry = {"apiUrl": "", "apiHeader": "Authorization", "apiKeyConfigured": False, "configured": False}

    def providers(route):
        request = route.request
        if request.method == "PUT":
            actions.append(("save", request.post_data_json))
            if len(actions) == 2:
                route.fulfill(status=502, json={"success": False, "message": "供应商拒绝了密钥（401）"})
                return
            service["apiKeyUpdatedAt"] = "2026-12-18T08:10:00"
        other = {"key": "custom", "label": "自定义", "configured": False}
        route.fulfill(json={"success": True, "providers": [service, other], "activeProvider": "deepseek",
                            "verified": request.method == "PUT" and request.post_data_json.get("verify") is True})

    def verify(route):
        assert route.request.method == "POST" and not urlsplit(route.request.url).query
        actions.append(("test", route.request.post_data_json))
        route.fulfill(json={"success": True, "message": "模型列表已核对"})

    def jev(route):
        if route.request.method == "PUT":
            enabled = not state["enabled"]
            assert route.request.post_data_json == {"enabled": enabled}
            state.update(enabled=enabled, available=enabled)
        route.fulfill(json=state)

    def check_jev(route):
        assert route.request.method == "POST" and not route.request.post_data
        jev_checks.append(True)
        route.fulfill(json={"success": True, "message": "仅核对 Jev 模型列表"})

    def company(route):
        if route.request.method == "PUT":
            body = route.request.post_data_json
            assert body["apiKey"] != demo
            registry_writes.append(body)
            if len(registry_writes) == 1:
                route.fulfill(status=400, json={"success": False, "message": "工商配置校验未通过"})
                return
            registry.update(apiUrl=body["apiUrl"], apiKeyConfigured=not body["clearKey"], configured=not body["clearKey"])
        route.fulfill(json={"success": True, "data": registry})

    context.route(origin + "/api/ai/providers", providers)
    context.route(origin + "/api/ai/providers/test", verify)
    if not portable:
        context.route(origin + "/api/match/jev/settings", jev)
        context.route(origin + "/api/match/jev/test", check_jev)
        context.route(origin + "/api/company/registry-config", company)
    page = context.new_page()
    page.on("pageerror", lambda e: errors.append(type(e).__name__))
    page.goto(origin + "/ai-config?from=materials")
    key = page.get_by_label("API Key", exact=True)
    expect(key).to_have_value("")
    privacy = page.get_by_role("note").filter(has_text="本机隐私")
    expect(privacy).to_contain_text("明文保存在本机数据库")
    expect(privacy).to_contain_text("删除便携版程序目录不会清除" if portable else "卸载不会清除")
    expect(page.get_by_text("08:01:30", exact=False)).to_be_visible()
    expect(button(page, "保存生成策略")).to_have_count(1)
    if portable:
        expect(page.get_by_role("tab")).to_have_text(["AI 服务商", "消息通知"])
        assert ("GET", "/api/risk/status") not in calls and not blocked and not errors
        context.close()
        print("✓ 便携版设置：仅请求支持的功能", flush=True)
        return
    key.fill(demo)
    button(page, "仅测试").click()
    expect(page.get_by_text("模型列表已核对", exact=False)).to_be_visible()
    expect(key).to_have_value(demo)
    assert len(actions) == 1 and actions[0][0] == "test" and actions[0][1]["apiKey"] == demo
    page.get_by_label("模型名称").fill("deepseek-flash")
    expect(page.get_by_text("模型列表已核对", exact=False)).to_have_count(0)
    button(page, "验证并启用").click()
    expect(page.get_by_text("供应商拒绝了密钥（401）", exact=False)).to_be_visible()
    expect(key).to_have_value(demo)
    expect(page.get_by_text("08:01:30", exact=False)).to_be_visible()
    button(page, "验证并启用").click()
    expect(key).to_have_value("")
    expect(page.get_by_text("08:10:00", exact=False)).to_be_visible()
    assert all(a == "save" and p["verify"] is True and p["apiKey"] == demo for a, p in actions[1:])
    assert all(p["provider"] == "deepseek" for _, p in actions)
    assert all(p["expectedBaseUrlUpdatedAt"] == service["baseUrlUpdatedAt"] for _, p in actions)
    assert page.evaluate("s => ![location.href, ...Object.values(localStorage), ...Object.values(sessionStorage)].join('').includes(s)", demo)
    key.fill("offline-fixture")
    page.once("dialog", lambda dialog: dialog.dismiss())
    button(page, "离线保存并启用").click()
    expect(key).to_have_value("offline-fixture")
    assert len(actions) == 3
    page.once("dialog", lambda dialog: dialog.accept())
    button(page, "离线保存并启用").click()
    expect(key).to_have_value("")
    assert len(actions) == 4 and actions[-1][1]["verify"] is False and actions[-1][1]["apiKey"] == "offline-fixture"
    assert_width(page)
    button(page, "自定义").click()
    key.fill("bound-to-previous-address")
    page.get_by_label("Base URL", exact=True).fill("http://127.0.0.1:1234/v1")
    expect(key).to_have_value("")
    page.get_by_label("模型名称").fill("custom-model")
    key.fill("other-fixture")
    button(page, "仅测试").click()
    expect(page.get_by_text("模型列表已核对", exact=False)).to_be_visible()
    assert actions[-1][1]["provider"] == "custom" and actions[-1][1]["apiKey"] == "other-fixture"
    page.get_by_role("tab", name="Jev 复评").press("Enter")
    expect(page.get_by_text("TYPESAFE_API_KEY", exact=False).first).to_be_visible()
    assert not jev_checks
    button(page, "验证 Jev").click()
    expect(page.get_by_text("仅核对 Jev 模型列表")).to_be_visible()
    button(page, "停用 Jev").click()
    expect(button(page, "启用 Jev")).to_be_visible()
    expect(button(page, "验证 Jev")).to_be_disabled()
    button(page, "启用 Jev").click()
    expect(button(page, "验证 Jev")).to_be_enabled()
    assert jev_checks == [True]
    assert_width(page)
    tab(page, "AI 服务商")
    expect(key).to_have_value("other-fixture")
    page.goto(origin + "/ai-config?from=materials&section=registry")
    expect(page.get_by_role("tab", name="工商 API")).to_have_attribute("aria-selected", "true")
    expect(page.get_by_role("link", name="返回简历材料")).to_be_visible()
    url = page.locator("#company-api-url")
    expect(url).to_be_editable()
    help_panel = page.get_by_role("region", name="免密钥核查")
    expect(help_panel.get_by_text("不用 API，也能核查公司")).to_be_visible()
    expect(help_panel.get_by_role("link", name="去候选池")).to_have_attribute("href", "/candidates")
    expect(page.get_by_text("未配置 · 可跳过", exact=False)).to_be_visible()
    expect(url).to_have_value("")
    instructions = page.locator("summary").filter(has_text="从哪里申请 API")
    instructions.press("Enter")
    expect(page.get_by_text("限企业实名", exact=False)).to_be_visible()
    for name, address in (("企查查企业工商信息", "https://openapi.qcc.com/dataApi/410"),
                          ("官方 AppCode 指引", "https://support.huaweicloud.com/ug-marketplace/zh-cn_topic_0203254658.html")):
        link = page.get_by_role("link", name=name)
        expect(link).to_have_attribute("href", address)
        expect(link).to_have_attribute("referrerpolicy", "no-referrer")
        expect(link).to_have_attribute("target", "_blank")
    for theme, width in (("light", 390), ("dark", 390), ("dark", 1360), ("light", 1360)):
        page.set_viewport_size({"width": width, "height": 960})
        if page.locator("html").evaluate("el => el.classList.contains('dark')") != (theme == "dark"):
            button(page, "切换深色主题" if theme == "dark" else "切换浅色主题").click()
        page.wait_for_function("dark => document.documentElement.classList.contains('dark') === dark", arg=theme == "dark")
        assert_width(page)
        if pictures:
            page.get_by_role("tabpanel", name="工商 API").screenshot(
                path=pictures / f"registry-{theme}-{width}.png", animations="disabled")
    instructions.click()
    page.set_viewport_size({"width": 390, "height": 844})
    assert not registry_writes and not blocked
    url.fill("https://example.invalid/company?name={company}")
    page.locator("#company-api-key").fill("bound-to-previous-header")
    page.locator("#company-api-header").fill("X-Registry-Key")
    expect(page.locator("#company-api-key")).to_have_value("")
    page.locator("#company-api-key").fill("registry-fixture")
    button(page, "保存工商接口配置").click()
    expect(page.get_by_text("工商配置校验未通过")).to_be_visible()
    expect(page.locator("#company-api-key")).to_have_value("registry-fixture")
    button(page, "保存工商接口配置").click()
    expect(page.locator("#company-api-key")).to_have_value("")
    url.fill("https://changed.invalid/")
    page.once("dialog", lambda dialog: dialog.dismiss())
    button(page, "清除已存密钥").click()
    assert len(registry_writes) == 2
    page.once("dialog", lambda dialog: dialog.accept())
    button(page, "清除已存密钥").click()
    expect(button(page, "清除已存密钥")).to_have_count(0)
    assert registry_writes[-1]["apiUrl"] == registry_writes[1]["apiUrl"] and registry_writes[-1]["apiKey"] == ""
    assert_width(page)
    assert not registry["configured"] and not blocked and not errors
    context.close()
    print("✓ 服务设置：测试草稿、拒绝后保留、验证保存、切换隔离、Jev 启停与工商直达清除", flush=True)


def settings_recovery(browser, origin):
    context = browser.new_context(service_workers="block", viewport={"width": 320, "height": 760})
    calls, blocked, pending = [], [], []
    local_route(context, origin, calls, blocked)
    provider = {"key": "deepseek", "label": "DeepSeek", "apiKeyConfigured": True, "baseUrlConfigured": True,
                "baseUrlUpdatedAt": "saved-address", "configured": False, "defaultModel": "deepseek-flash"}
    service = {"success": True, "activeProvider": "deepseek", "providers": [provider]}
    registry = {"apiUrl": "", "apiHeader": "Authorization", "apiKeyConfigured": False, "configured": False}

    def unavailable(route):
        assert route.request.method == "GET"
        route.fulfill(status=503, json={"success": False})

    context.route(origin + "/api/ai/providers", lambda route: route.fulfill(json=service))
    context.route(origin + "/api/company/registry-config",
                  lambda route: route.fulfill(json={"success": True, "data": registry}))
    context.route(origin + "/api/match/jev/settings", lambda route: route.fulfill(
        json={"credentialConfigured": False, "enabled": False, "available": False}))
    for endpoint in ("ai/providers", "ai/config", "boss/config", "risk/status", "company/registry-config",
                     "match/jev/settings"):
        context.route(origin + "/api/" + endpoint, unavailable, times=1)
    context.route(origin + "/api/ai/providers/test", lambda route: pending.append(route))
    page = context.new_page()
    page.goto(origin + "/ai-config?from=materials&section=unsupported")
    expect(page.get_by_role("tab", name="AI 服务商")).to_have_attribute("aria-selected", "true")
    expect(page.get_by_text("无法读取服务商配置", exact=False)).to_be_visible()
    expect(button(page, "验证并启用")).to_have_count(0)
    expect(button(page, "保存生成策略")).to_be_disabled()
    expect(page.locator("#introduce")).to_be_disabled()
    expect(page.get_by_text("无法读取开关状态")).to_be_visible()
    expect(button(page, "保存风控护号策略")).to_have_count(0)
    expect(button(page, "重试读取策略")).to_be_visible()
    button(page, "重新读取").click()
    key = page.get_by_label("API Key", exact=True)
    expect(key).to_have_value("")
    expect(page.get_by_text("待补全", exact=True)).to_be_visible()
    expect(page.get_by_text("启用中", exact=True)).to_have_count(0)
    expect(page.get_by_label("模型名称")).to_have_value("deepseek-flash")
    key.fill("pending-synthetic")
    with page.expect_request(origin + "/api/ai/providers/test"):
        button(page, "仅测试").click()
    expect(key).to_be_disabled()
    expect(button(page, "验证并启用")).to_be_disabled()
    expect(button(page, "离线保存并启用")).to_be_disabled()
    expect(button(page, "DeepSeek", exact=False).first).to_be_disabled()
    assert len(pending) == 1 and pending[0].request.post_data_json["expectedBaseUrlUpdatedAt"] == "saved-address"
    pending.pop().fulfill(status=401, json={"success": False})
    expect(page.get_by_text("本机授权已失效", exact=False)).to_be_visible()
    expect(key).to_have_value("pending-synthetic")
    expect(key).to_be_editable()
    assert_width(page)
    tab(page, "Jev 复评")
    expect(page.get_by_text("读取 Jev 设置失败", exact=False)).to_be_visible()
    button(page, "重新读取").click()
    expect(page.get_by_text("未检测到凭据")).to_be_visible()
    expect(button(page, "启用 Jev")).to_be_disabled()
    expect(button(page, "验证 Jev")).to_be_disabled()
    expect(page.get_by_role("tabpanel").locator("input")).to_have_count(0)
    tab(page, "工商 API")
    expect(page.get_by_text("无法读取工商接口配置", exact=False)).to_be_visible()
    expect(button(page, "保存工商接口配置")).to_have_count(0)
    button(page, "重新读取").click()
    expect(page.locator("#company-api-url")).to_be_editable()
    expect(page.get_by_role("tabpanel")).to_have_count(1)
    expect(page.get_by_role("link", name="返回简历材料")).to_be_visible()
    assert "section=registry" in page.url and "from=materials" in page.url
    page.reload()
    expect(page.get_by_role("tab", name="工商 API")).to_have_attribute("aria-selected", "true")
    expect(page.locator("#company-api-key")).to_have_value("")
    assert_width(page)
    assert not blocked, blocked
    context.close()
    print("✓ 设置恢复：读取失败禁止覆盖、旧配置缺项、请求中锁定、授权失效、无 Jev 凭据、工商重试与刷新", flush=True)


def settings_shortcuts(browser, origin):
    """Coming back from the settings tab must not reload edits or send a review."""
    context = browser.new_context(service_workers="block")
    blocked, errors, refreshes = [], [], []
    local_route(context, origin, [], blocked)
    job = {"id": 71, "companyName": "合成企业", "jobName": "数据工程师", "platform": "boss",
           "jobUrl": "https://www.zhipin.com/job_detail/fixture.html", "jdSummary": "SQL 报表",
           "jdSource": "DETAIL", "decision": "MATCH", "score": 85, "delivered": 0}
    dossier = {"companyName": job["companyName"], "profile": {}, "registry": {}, "postings": [],
               "behavior": {"platforms": ["boss"], "postingCount": 1, "repostCount": 0, "salaryChangeCount": 0},
               "risk": {"riskScore": 0, "riskLevel": "LOW", "dimensions": [], "interviewChecklist": []},
               "registryApiConfigured": False}
    page = context.new_page()
    page.on("pageerror", lambda e: errors.append(type(e).__name__))

    def read(route):
        assert route.request.method == "GET"
        path = urlsplit(route.request.url).path
        if path == "/api/match/jev/status":
            refreshes.append("jev")
            return route.fulfill(json={"available": True})
        if path == "/api/company/registry-config":
            refreshes.append("registry")
            return route.fulfill(json={"success": True, "data": {"configured": True}})
        if path == "/api/company/dossier":
            refreshes.append("dossier")
            return route.fulfill(json={"success": True, "data": dossier})
        if path == "/api/match/candidates":
            return route.fulfill(json={"success": True, "items": [job], "total": 1, "page": 1, "minScore": 70})
        if path in {"/api/match/profile", "/api/match/schedule", "/api/match/analytics",
                    "/api/risk/status", "/api/boss/status"}:
            return route.fulfill(json={"success": True, "data": None})
        route.fallback()

    def visit(section, link, label):
        expect(link).to_have_attribute("href", "/ai-config?section=" + section)
        with context.expect_page() as popup:
            link.press("Enter")
        settings = popup.value
        expect(settings.get_by_role("tab", name=label)).to_have_attribute("aria-selected", "true")
        settings.close()
        page.bring_to_front()
        # Headless Chromium may not change OS focus. Repeating focus must not duplicate reads.
        page.evaluate("window.dispatchEvent(new Event('focus'))")

    context.route(origin + "/api/company/registry-config", lambda route: route.fulfill(json={
        "success": True, "data": {"apiUrl": "", "apiHeader": "Authorization",
                                 "apiKeyConfigured": False, "configured": False}}))
    context.route(origin + "/api/match/jev/settings", lambda route: route.fulfill(json={
        "credentialConfigured": True, "enabled": True, "available": True}))
    page.route(origin + "/api/**", read)
    page.goto(origin + "/candidates")
    button(page, "企业档案与风险").click()
    drawer = page.get_by_role("dialog", name="企业档案与风险测评", exact=False)
    note = drawer.get_by_placeholder("记录面试体验", exact=False)
    note.fill("尚未保存的企业备注")
    expect(button(drawer, "拉取工商 API")).to_have_count(0)
    button(drawer, "粘贴企查查文本解析").click()
    expect(drawer.get_by_text("粘贴有权使用的企业概况", exact=False)).to_be_visible()
    expect(button(drawer, "解析并归档到本公司")).to_be_disabled()
    button(drawer, "收起粘贴解析").click()
    visit("registry", drawer.get_by_role("link", name="配置工商 API", exact=False), "工商 API")
    expect(button(drawer, "拉取工商 API")).to_be_enabled()
    expect(note).to_have_value("尚未保存的企业备注")
    button(drawer, "关闭企业档案").click()
    page.locator("summary").filter(has_text="展开依据").click()
    button(page, "Jev 独立复评").click()
    criteria = page.get_by_label("目标职责与已有技能")
    criteria.fill("合成技能")
    page.route(origin + "/api/match/jev/preview", lambda route: route.fulfill(json={
        "preview": {"title": job["jobName"], "criteria": "合成技能", "jd": job["jdSummary"]}}))
    button(page, "本机预览外发内容").click()
    page.get_by_role("checkbox", name="已核对以上内容", exact=False).check()
    expect(button(page, "发送并复评一次")).to_be_enabled()
    visit("jev", page.get_by_role("link", name="Jev 设置", exact=False), "Jev 复评")
    expect(button(page, "本机预览外发内容")).to_be_enabled()
    expect(criteria).to_have_value("合成技能")
    expect(button(page, "发送并复评一次")).to_have_count(0)
    assert refreshes == ["dossier", "registry", "jev", "jev"] and not blocked and not errors, (refreshes, blocked, errors)
    context.close()
    print("✓ 候选入口：工商和 Jev 新标签直达，返回只刷新状态，保留备注、条件并撤销旧发送确认", flush=True)


def resume_import(browser, origin, pictures):
    context = browser.new_context(service_workers="block", viewport={"width": 1280, "height": 920}, accept_downloads=True)
    calls, blocked, errors = [], [], []
    local_route(context, origin, calls, blocked)
    session = {"configured": True, "authorized": False}
    source_id = "abcdef01-0000-4000-8000-000000000001"
    version_ids = [f"abcdef01-0000-4000-8000-00000000000{id}" for id in (2, 3)]
    base = origin + "/api/resume-imports"
    original = b"%PDF-1.7\nfictional browser-only payload"
    doc = {
        "source": {"id": source_id, "name": "示例简历.pdf", "mediaType": "application/pdf", "size": len(original), "createdAt": 1},
        "recognition": {
            "pages": [{"number": 1, "method": "pdf-text", "text": "目标方向：合成初始目标"}],
            "suggestions": {"target": {"value": "合成初始目标", "page": 1, "method": "pdf-text"}},
            "warnings": ["CONFLICTING_FIELDS"],
        },
        "draft": {"target": "合成初始目标", "email": "fixture@example.invalid"},
        "versions": [],
    }
    uploaded = False
    upload_error = (503, "尚未配置本地 PDF 解析器。请设置 GETJOBS_RESUME_PYTHON。")
    download_allowed = False
    writes = []

    def mock_session(route):
        if route.request.method == "POST":
            session["authorized"] = route.request.post_data_json == {"code": "fictional-resume-session-" * 2}
        route.fulfill(status=200, json=session)

    def mock_import(route):
        nonlocal uploaded
        method = route.request.method
        path = urlsplit(route.request.url).path
        calls.append((method, path))
        assert session["authorized"], "private resume APIs must wait for local authorization"
        if path == "/api/resume-imports" and method == "GET":
            route.fulfill(status=200, json=[doc["source"]] if uploaded else [])
        elif path == "/api/resume-imports/versions/recent" and method == "GET":
            if calls.count((method, path)) == 1:
                route.fulfill(status=503, json={"message": "本机目录暂时不可用"})
            else:
                route.fulfill(json=[{"sourceId": source_id, "versionId": v["id"], "label": v["label"],
                                     "createdAt": v["createdAt"]} for v in doc["versions"]])
        elif path == "/api/resume-imports" and method == "POST":
            assert original in route.request.post_data_buffer
            if upload_error is not None:
                status, message = upload_error
                route.fulfill(status=status, json={"message": message})
            else:
                uploaded = True
                route.fulfill(status=201, json=doc)
        elif path.endswith("/original"):
            route.fulfill(status=200 if download_allowed else 401, body=original if download_allowed else b"",
                          headers={"Content-Disposition": "attachment; filename=resume.pdf"})
        elif path.endswith("/draft") and method == "PUT":
            doc["draft"] = route.request.post_data_json["fields"]
            route.fulfill(status=200, json=doc["draft"])
        elif path.endswith("/versions") and method == "POST":
            payload = route.request.post_data_json
            assert payload["confirmed"] is True
            entry = {"id": version_ids[len(writes)], "label": payload["label"], "fields": payload["fields"], "createdAt": 1}
            writes.append(entry)
            doc["versions"].insert(0, entry)
            route.fulfill(status=201, json=entry)
        elif method == "GET" and path.endswith(source_id):
            route.fulfill(status=200, json=doc)
        else:
            blocked.append((method, path))
            route.abort()

    context.route(origin + "/api/local-access/session", mock_session)
    context.route(base, mock_import)
    context.route(base + "/**", mock_import)
    page = context.new_page()
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.goto(origin + "/#materials")
    expect(page.get_by_role("heading", level=1)).to_have_text("简历材料")
    assert calls == []
    button(page, "同步本机核对版").click()
    expect(dialog(page).get_by_label("本地访问码")).to_be_visible()
    assert calls == [] and state(page) is None
    close(page)
    page.get_by_role("link", name="导入 PDF／图片简历").click()
    expect(page.get_by_role("heading", level=1)).to_have_text("本地授权")
    expect(page.get_by_role("link", name="返回简历材料")).to_be_visible()
    assert not any("resume-imports" in path for _, path in calls)
    page.get_by_label("本地访问码").fill("fictional-resume-session-" * 2)
    button(page, "解锁此浏览器").click()
    expect(page.get_by_role("heading", level=1)).to_have_text("导入与核对简历")
    files = page.get_by_label("简历文件")
    expect(files).to_be_enabled()
    steps = page.get_by_role("list", name="导入步骤")
    expect(steps.get_by_role("listitem")).to_have_count(3)
    expect(steps.locator('[aria-current="step"]')).to_contain_text("导入原件")
    expect(page.get_by_text("点击或拖入简历", exact=True)).to_be_visible()
    if pictures:
        (pictures / "import.aria.txt").write_text(steps.aria_snapshot(), encoding="utf-8")
    for theme in ("light", "dark"):
        if theme == "dark":
            button(page, "切换深色主题").click()
            expect(page.locator("html")).to_have_class("dark")
        for width, height in ((1440, 900), (390, 844), (320, 760)):
            page.set_viewport_size({"width": width, "height": height})
            assert_width(page)
            if pictures:
                page.screenshot(path=pictures / f"import-{theme}-{width}.png", animations="disabled")
    button(page, "切换浅色主题").click()
    page.set_viewport_size({"width": 1280, "height": 920})
    files.set_input_files({"name": "unsupported.svg", "mimeType": "image/svg+xml", "buffer": b"<svg/>"})
    button(page, "识别并保存原件").click()
    expect(page.locator("#main-content").get_by_role("alert")).to_contain_text("请选择非空")
    assert not any(method == "POST" for method, path in calls if "resume-imports" in path)
    pdf = {"name": "fixture.pdf", "mimeType": "application/pdf", "buffer": original}
    files.set_input_files(pdf)
    button(page, "识别并保存原件").click()
    alert = page.locator("#main-content").get_by_role("alert")
    expect(alert).to_contain_text("本机暂时无法识别 PDF")
    assert files.input_value().endswith("fixture.pdf")
    fallback = page.get_by_role("link", name="去手工录入简历")
    expect(fallback).to_be_visible()
    expect(page.get_by_text("查看本机诊断", exact=True)).to_be_visible()
    page.get_by_text("查看本机诊断", exact=True).click()
    expect(page.get_by_text("GETJOBS_RESUME_PYTHON", exact=False)).to_be_visible()
    assert state(page) is None and not uploaded and writes == []
    for width in (390, 320):
        page.set_viewport_size({"width": width, "height": 840})
        expect(fallback).to_be_visible()
        assert_width(page)
    fallback.click()
    button(page, "新建简历版本").click()
    expect(dialog(page).get_by_role("heading", name="新建简历版本")).to_be_visible()
    close(page)
    assert state(page) is None and not uploaded
    page.get_by_role("link", name="导入 PDF／图片简历").click()
    expect(files).to_be_enabled()
    page.set_viewport_size({"width": 1280, "height": 920})
    upload_error = (422, "不接受受密码保护的 PDF。")
    files.set_input_files(pdf)
    button(page, "识别并保存原件").click()
    expect(alert).to_contain_text("不接受受密码保护的 PDF")
    expect(fallback).to_have_count(0)
    assert state(page) is None and not uploaded and writes == []
    upload_error = None
    button(page, "识别并保存原件").click()
    target = page.get_by_label("目标方向", exact=True)
    expect(target).to_have_value("合成初始目标")
    expect(steps.locator('[aria-current="step"]')).to_contain_text("核对文字")
    expect(target).to_have_accessible_description("识别自第 1 页 · PDF 文字层，请核对")
    expect(page.get_by_text("找到不一致的候选值", exact=False)).to_be_visible()
    page.get_by_text("查看识别原文与页码", exact=True).click()
    expect(page.get_by_text("第 1 页 · PDF 文字层", exact=True)).to_be_visible()
    download_button = button(page, "下载本机原件")
    download_button.click()
    expect(page.locator("#main-content").get_by_role("alert")).to_contain_text("本地授权已失效")
    download_allowed = True
    with page.expect_download() as original_download:
        download_button.click()
    assert original_download.value.path().read_bytes() == original

    target.fill("人工核对目标")
    expect(target).to_have_accessible_description("已偏离识别值，原始建议来自第 1 页 · PDF 文字层")
    button(page, "保存待核稿").click()
    expect(page.get_by_text("已保存待核稿", exact=False)).to_be_visible()
    assert state(page) is None and writes == []
    page.reload()
    summary = page.get_by_text("最近导入的原件（1）", exact=True)
    reopen = button(page, "打开 示例简历.pdf")
    expect(summary).to_be_visible()
    expect(reopen).to_be_visible()
    summary.click()
    expect(reopen).to_be_hidden()
    summary.click()
    reopen.click()
    expect(target).to_have_value("人工核对目标")
    label = page.get_by_label("核对版本名称", exact=True)
    check = page.get_by_role("checkbox", name="我已对照原件核对", exact=False)
    save = button(page, "保存核对版本")
    label.fill("第一版合成简历")
    expect(save).to_be_disabled()
    check.check()
    target.fill("人工已复核目标")
    expect(save).to_be_disabled()
    check.check()
    save.click()
    read_only = page.locator('dl[aria-label="只读核对版本"]')
    expect(read_only).to_contain_text("人工已复核目标")
    expect(steps.locator('[aria-current="step"]')).to_contain_text("保存版本")
    before = list(calls)
    files.set_input_files(dict(pdf, name="改选的另一份.pdf"))
    expect(steps.locator('[aria-current="step"]')).to_contain_text("导入原件")
    expect(read_only).to_have_count(0)
    expect(target).to_have_count(0)
    button(page, "取消选择").click()
    expect(read_only).to_contain_text("人工已复核目标")
    assert calls == before
    button(page, "用此版作修订草稿").click()
    expect(steps.locator('[aria-current="step"]')).to_contain_text("核对文字")
    expect(target).to_have_value("人工已复核目标")
    label.fill("第二版合成简历")
    target.fill("第二版核对目标")
    check.check()
    save.click()
    expect(read_only).to_contain_text("第二版核对目标")
    button(page, "第一版合成简历").click()
    expect(read_only).to_contain_text("人工已复核目标")
    assert state(page) is None
    if pictures:
        page.evaluate("window.scrollTo(0, 0)")
        page.screenshot(path=pictures / "resume-review.png", full_page=True, animations="disabled")
    for width in (390, 320):
        page.set_viewport_size({"width": width, "height": 840})
        assert_width(page)
    button(page, "添加到岗位工作台").click()
    saved = state(page)
    assert len(saved["resumes"]) == 1 and saved["resumes"][0]["target"] == "人工已复核目标"
    assert "fixture@example.invalid" not in json.dumps(saved)
    page.get_by_role("link", name="返回简历材料").click()
    expect(page.get_by_role("heading", name="第一版合成简历")).to_be_visible()
    expect(page.get_by_text("已核对快照", exact=True)).to_be_visible()
    expect(button(page, "编辑版本")).to_have_count(0)
    page.get_by_role("link", name="查看核对来源").click()
    expect(read_only).to_contain_text("人工已复核目标")
    page.get_by_role("link", name="返回简历材料").click()
    expect(page.get_by_role("heading", name="第一版合成简历")).to_be_visible()
    catalog = ("GET", "/api/resume-imports/versions/recent")
    assert catalog not in calls
    start = len(calls)
    button(page, "同步本机核对版").click()
    panel = dialog(page)
    expect(panel.get_by_role("alert")).to_contain_text("本机目录暂时不可用")
    button(panel, "重新读取目录").click()
    sync = button(panel, "同步「第二版合成简历」到工作台")
    expect(sync).to_be_enabled()
    expect(button(panel, "同步「第一版合成简历」到工作台")).to_have_count(0)
    assert calls[start:] == [catalog, catalog] and state(page) == saved
    assert_width(page)
    doc["versions"][0]["label"] = "已变化的版本"
    sync.click()
    expect(panel.get_by_role("alert")).to_contain_text("核对版与目录不一致")
    assert state(page) == saved
    doc["versions"][0]["label"] = "第二版合成简历"
    sync.click()
    expect(panel).to_have_count(0)
    synced = state(page)
    assert calls[start:] == [catalog, catalog] + [("GET", "/api/resume-imports/" + source_id)] * 2
    assert synced["resumes"][1:] == saved["resumes"] and synced["resumes"][0]["target"] == "第二版核对目标"
    assert synced["resumes"][0]["id"] == f"rv_{source_id}_{version_ids[1]}"
    assert "fixture@example.invalid" not in json.dumps(synced)
    button(page, "同步本机核对版").click()
    expect(panel.get_by_text("最近的核对版均已加入工作台。", exact=True)).to_be_visible()
    close(page)
    assert state(page) == synced and calls[start + 4:] == [catalog]
    # A legacy snapshot is exactly 3,600 characters even when the immutable original is longer.
    fields = doc["versions"][0]["fields"]
    fields.update(evidence="项" * 2200, experience="工" * 1800 + "工作结尾", education="教育结尾")
    full = f"项目：{fields['evidence']}\n\n工作：{fields['experience']}\n\n教育：教育结尾"
    legacy = dict(synced["resumes"][0], evidence=full[:3600])
    others = [dict(legacy, id=f"rv_{source_id}_abcdef01-0000-4000-8000-{i:012}", name=f"其他核对版{i}",
                   evidence="合成项目") for i in range(10, 25)]
    capped = dict(synced, resumes=[legacy, *others])
    page.evaluate("([key, data]) => localStorage.setItem(key, JSON.stringify(data))", [KEY, capped])
    page.reload()
    card = page.get_by_role("article").filter(has=page.get_by_role("heading", name="第二版合成简历", exact=True))
    expect(button(card, "移除快照")).to_be_visible()
    button(page, "同步本机核对版").click()
    button(panel, "同步「第一版合成简历」到工作台").click()
    expect(panel.get_by_role("alert")).to_contain_text("已达上限")
    assert state(page) == capped
    button(panel, "核对并补全「第二版合成简历」").click()
    expect(panel).to_have_count(0)
    repaired = state(page)
    assert len(repaired["resumes"]) == 16 and repaired["resumes"][0]["evidence"] == full
    button(card, "预览简历").click()
    expect(panel.locator(".ws-document")).to_contain_text("教育结尾")
    assert full in page.locator("body > .ws-resume-print").text_content()
    with page.expect_download() as download:
        button(panel, "下载文本").click()
    assert full in download.value.path().read_text(encoding="utf-8-sig")
    assert_width(page)
    close(page)
    request_count = len(calls)
    button(card, "移除快照").click()
    expect(panel).to_contain_text("不删除本机原件")
    button(panel, "保留快照").click()
    assert state(page) == repaired
    button(card, "移除快照").click()
    button(panel, "确认移除快照").click()
    expect(card).to_have_count(0)
    assert len(calls) == request_count and state(page)["resumes"] == others
    button(page, "同步本机核对版").click()
    button(panel, "同步「第一版合成简历」到工作台").click()
    expect(panel).to_have_count(0)
    assert state(page)["resumes"] == [saved["resumes"][0], *others]
    assert len(writes) == 2 and "fixture@example.invalid" not in json.dumps(state(page))
    assert_width(page)
    assert not blocked and not errors, (blocked, errors)
    context.close()
    print("✓ 简历导入：授权、坏 PDF 处理、按需同步、目录重试、来源核对、隐私与手机布局", flush=True)


def manual_actions(browser, origin, pictures):
    context = browser.new_context(viewport={"width": 1440, "height": 1000}, timezone_id="Asia/Shanghai",
                                  accept_downloads=True, service_workers="block")
    mocked, unexpected = [], []

    def route_request(route):
        url = route.request.url
        if url == APPLICATION:
            mocked.append(url)
            route.fulfill(status=200, body="Synthetic manual destination")
        elif url.startswith(origin + "/") and not url.startswith(origin + "/api/"):
            route.continue_()
        else:
            unexpected.append(url)
            route.abort()

    try:
        context.route("**/*", route_request)
        context.add_init_script("""
            window.workspaceTestClipboardWrites = []
            window.workspaceTestClipboardDenied = false
            Object.defineProperty(navigator, 'clipboard', {
              value: { writeText: async value => {
                if (window.workspaceTestClipboardDenied) throw new DOMException('Test denied', 'NotAllowedError')
                window.workspaceTestClipboardWrites.push(value)
              } },
              configurable: true,
            })
        """)
        page = context.new_page()
        errors = []
        page.on("pageerror", lambda error: errors.append(str(error)))
        page.goto(origin + "/")
        tab(page, "岗位雷达")
        button(page, "录入岗位").click()
        detail = dialog(page)
        detail.get_by_label("岗位名称").fill("数据实施顾问")
        detail.get_by_label("公司名称").fill("示例物流")
        detail.get_by_label("原渠道链接").fill(APPLICATION)
        button(detail, "保存岗位").click()
        button(detail, "前往原渠道").click()
        with context.expect_page() as opened:
            detail.get_by_role("link", name="确认打开原渠道").click()
        expect(opened.value.locator("body")).to_have_text("Synthetic manual destination")
        opened.value.close()
        assert not state(page).get("manualActions") and state(page)["jobs"][0]["stage"] == "inbox"
        today = page.evaluate("() => new Date().toLocaleDateString('sv-SE')")
        yesterday = (date.fromisoformat(today) - timedelta(days=1)).isoformat()
        pick(detail.get_by_label("求职进度"), "saved")
        detail.get_by_label("下一次跟进").fill(today)
        detail.get_by_label("跟进备注").fill("已有跟进备注")
        button(detail, "保存进度与准备").click()
        old = state(page)
        button(page, "数据实施顾问").click()
        log = detail.get_by_role("region", name="人工操作留痕")

        def record(channel, kind, outcome, day=today, resume=""):
            button(log, "记录实际操作").click()
            log.get_by_label("操作日期").fill(day)
            pick(log.get_by_label("实际操作渠道"), channel)
            pick(log.get_by_label("操作类型"), kind)
            pick(log.get_by_label("操作结果"), outcome)
            log.get_by_label("当时使用的简历版本（可选）").fill(resume)
            button(log, "保存人工操作").click()
            expect(log.get_by_text("已保存人工操作记录。求职进度未改变。")).to_be_visible()

        record("boss", "application", "review", resume="ERP 调整版")
        close(page)
        tab(page, "今天")
        report = page.get_by_role("region", name="人工操作日报")
        totals = report.locator("[aria-label='人工操作合计']")

        def count(label, number):
            expect(totals.get_by_text(label, exact=True).locator("..").locator("dd")).to_have_text(str(number))

        count("本人确认投递", 0)
        count("待核实", 1)
        button(report, "查看岗位").click()
        detail = dialog(page)
        log = detail.get_by_role("region", name="人工操作留痕")
        button(log, f"更正操作：{today} BOSS 直聘 投递").click()
        expect(log.get_by_label("当时使用的简历版本（可选）")).to_have_value("ERP 调整版")
        pick(log.get_by_label("操作结果"), "confirmed")
        button(log, "保存人工操作").click()
        record("boss", "application", "confirmed", resume="ERP 调整版")
        record("boss", "greeting", "confirmed")
        record("official", "application", "review")
        record("email", "application", "failed", day=yesterday)
        close(page)
        assert state(page)["jobs"] == old["jobs"] and len(state(page)["manualActions"]) == 4
        count("本人确认打招呼", 1)
        count("本人确认投递", 1)
        count("待核实", 1)
        count("未成功", 0)
        expect(report.get_by_text("确认投递 1", exact=True)).to_be_visible()
        expect(report.get_by_text("简历：ERP 调整版")).to_be_visible()
        expect(report.get_by_text(f"下一次跟进：{today}").first).to_be_visible()
        if pictures:
            page.screenshot(path=pictures / "manual-daily.png", full_page=True, animations="disabled")

        def summary_line(label, greetings=0, applications=0, failed=0, review=0):
            return (f"{label}：本人确认打招呼 {greetings} · 本人确认投递 {applications}"
                    f" · 未成功 {failed} · 待核实 {review}")

        saved_before_share = state(page)
        preview = report.get_by_label("日报摘要文本")
        expect(preview).to_be_hidden()
        report.get_by_text("预览摘要", exact=True).click()
        expect(preview).to_be_visible()
        expect(preview).not_to_be_editable()
        today_summary = "\n".join([
            f"Get Job 人工操作日报｜{today}", summary_line("合计", 1, 1, review=1),
            summary_line("企业官网", review=1), summary_line("BOSS 直聘", 1, 1),
        ])
        expect(preview).to_have_value(today_summary)
        assert page.evaluate("window.workspaceTestClipboardWrites") == []
        if pictures:
            report.screenshot(path=pictures / "manual-summary.png", animations="disabled")
        copy = button(report, "复制摘要")
        copy.click()
        expect(report.get_by_text("已复制", exact=True)).to_be_visible()
        assert page.evaluate("window.workspaceTestClipboardWrites") == [today_summary]

        report_date = report.get_by_label("人工日报日期")
        report_date.fill(yesterday)
        count("本人确认投递", 0)
        count("未成功", 1)
        expect(report.get_by_text("邮件", exact=True)).to_be_visible()
        past_summary = "\n".join([
            f"Get Job 人工操作日报｜{yesterday}", summary_line("合计", failed=1), summary_line("邮件", failed=1),
        ])
        expect(preview).to_have_value(past_summary)
        expect(report.get_by_text("已复制", exact=True)).to_have_count(0)
        copy.click()
        expect(report.get_by_text("已复制", exact=True)).to_be_visible()
        assert page.evaluate("window.workspaceTestClipboardWrites") == [today_summary, past_summary]

        empty_day = (date.fromisoformat(today) - timedelta(days=2)).isoformat()
        report_date.fill(empty_day)
        empty_summary = "\n".join([
            f"Get Job 人工操作日报｜{empty_day}", summary_line("合计"), "当天没有人工操作记录。",
        ])
        expect(preview).to_have_value(empty_summary)
        page.evaluate("window.workspaceTestClipboardDenied = true")
        copy.click()
        expect(report.get_by_text("复制失败，请手动选择文字。", exact=True)).to_be_visible()
        assert page.evaluate("window.workspaceTestClipboardWrites") == [today_summary, past_summary]
        preview.press("Control+a")
        assert preview.evaluate("(input) => input.value.slice(input.selectionStart, input.selectionEnd)") == empty_summary
        assert state(page) == saved_before_share
        report_date.fill(today)
        for width in (390, 320):
            page.set_viewport_size({"width": width, "height": 900})
            expect(preview).to_be_visible()
            expect(copy).to_be_visible()
            assert_width(page)
        page.reload()
        count("本人确认投递", 1)

        button(page, "本机数据").click()
        with page.expect_download() as export:
            button(dialog(page), "下载工作台备份").click()
        fresh = Path(export.value.path()).read_bytes()
        assert len(json.loads(fresh)["manualActions"]) == 4
        close(page)

        def restore(contents):
            button(page, "本机数据").click()
            panel = dialog(page)
            panel.get_by_label("选择本机备份（JSON）").set_input_files(
                {"name": "synthetic.json", "mimeType": "application/json", "buffer": contents},
            )
            panel.get_by_label("我确认使用这份备份覆盖当前工作台。").check()
            button(panel, "恢复备份").click()

        restore(json.dumps(old, ensure_ascii=False).encode())
        count("本人确认投递", 0)
        assert "manualActions" not in state(page)
        restore(fresh)
        count("本人确认投递", 1)
        assert state(page)["jobs"] == old["jobs"]
        assert mocked == [APPLICATION] and not unexpected and not errors
        print("✓ 人工留痕：原站不记成功，去重、更正、分日渠道汇总、下次跟进和新旧备份；无外部请求", flush=True)
        print("✓ 日报摘要：按选定日期，复制内容无岗位资料，空日报、权限拒绝、手动选中与手机布局；无额外请求", flush=True)

        fixture = json.loads(fresh)
        fixture["jobs"].append(dict(fixture["jobs"][0], id="closed-review-fixture", title="已归档样本岗位", stage="closed"))
        recent = next(row for row in fixture["manualActions"] if row["result"] == "review")
        older = dict(recent, day=yesterday, channel="email", kind="greeting")
        fixture["manualActions"].extend([
            older,
            dict(older, jobId="closed-review-fixture", title="已归档样本岗位"),
            dict(older, jobId="removed-review-fixture", title="已移除样本岗位"),
        ])
        restore(json.dumps(fixture, ensure_ascii=False).encode())
        queue = page.get_by_role("region", name="待核实的人工操作")
        expect(queue).to_be_visible()
        rows = queue.get_by_role("listitem")
        expect(rows).to_have_count(2)
        expect(rows.first).to_contain_text(f"{yesterday} · 邮件 · 打招呼")
        expect(rows.last).to_contain_text(f"{today} · 企业官网 · 投递")
        if pictures:
            page.set_viewport_size({"width": 1440, "height": 1000})
            queue.screenshot(path=pictures / "manual-review-queue.png", animations="disabled")
        for width in (390, 320):
            page.set_viewport_size({"width": width, "height": 900})
            expect(button(rows.first, "去核实", exact=False)).to_be_visible()
            assert_width(page)

        before_review = state(page)
        oldest = button(rows.first, "去核实", exact=False)
        oldest.click()
        correction = page.get_by_role("dialog", name="更正待核实操作")
        expect(correction.get_by_text(f"{yesterday} · 邮件 · 打招呼", exact=True)).to_be_visible()
        outcome = correction.get_by_label("核实结果")
        expect_selected(outcome, "")
        assert_width(page)
        button(correction, "取消核实").click()
        expect(correction).to_have_count(0)
        assert state(page) == before_review
        expect(rows).to_have_count(2)

        oldest.click()
        pick(outcome, "failed")
        button(correction, "保存核实结果").click()
        expect(correction).to_have_count(0)
        expect(rows).to_have_count(1)
        expect(rows.first).to_contain_text(f"{today} · 企业官网 · 投递")
        expected_actions = [dict(row, result="failed") if row == older else row for row in before_review["manualActions"]]
        assert state(page) == dict(before_review, manualActions=expected_actions)
        report_date.fill(yesterday)
        count("未成功", 2)
        count("待核实", 2)
        expect(report.get_by_text("已归档样本岗位", exact=False)).to_be_visible()
        expect(report.get_by_text("已移除样本岗位", exact=False)).to_be_visible()

        button(rows.first, "去核实", exact=False).click()
        expect(correction.get_by_text(f"{today} · 企业官网 · 投递", exact=True)).to_be_visible()
        pick(outcome, "confirmed")
        button(correction, "保存核实结果").click()
        expect(correction).to_have_count(0)
        expect(queue.get_by_text("没有待核实的人工操作。", exact=True)).to_be_visible()
        report_date.fill(today)
        count("本人确认投递", 2)
        count("待核实", 0)
        expected_actions = [dict(row, result="confirmed") if row == recent else row for row in expected_actions]
        assert state(page) == dict(before_review, manualActions=expected_actions)
        assert mocked == [APPLICATION] and not unexpected and not errors
        print("✓ 待核实队列：跨日期顺序、准确定位、取消不写入、保存回到原日、归档与移除历史、手机；无额外请求", flush=True)
        application_worklist(page, restore, fresh, today)
        assert mocked == [APPLICATION] and not unexpected and not errors
        print("✓ 投递待办与今日下一步：同页切组和键盘焦点，跟进/面试优先，准备到本人确认，320/390px；无新增请求", flush=True)
        weekly_review(page, restore, fresh, today, pictures)
        assert mocked == [APPLICATION] and not unexpected and not errors
        print("✓ 近 7 天复盘：日期边界、分渠道计次、到期优先与岗位合并、详情跟进、手机；无额外请求", flush=True)
        unscheduled_follow_ups(page, restore, fresh, today)
        assert mocked == [APPLICATION] and not unexpected and not errors
        print("✓ 未安排跟进：七天以外本人留痕、同岗位合并、键盘聚焦日期、取消与保存、320/390px；无新增请求", flush=True)
        resume_version_outcomes(page, restore, fresh, today, pictures)
        assert mocked == [APPLICATION] and not unexpected and not errors
        print("✓ 核对版投递复盘：已投版本对照、不猜旧记录、回复与面试可回查、备份、320/390px；无额外请求", flush=True)
        review_resume_attribution(page, restore, fresh, today)
        assert mocked == [APPLICATION] and not unexpected and not errors
        print("✓ 复盘补记版本：定位原留痕、不猜旧名称、取消回焦点、跨页拒绝覆盖、保留回复和面试、320/390px；无额外请求", flush=True)
        manual_replies(page, restore, fresh, today, pictures)
        assert mocked == [APPLICATION] and not unexpected and not errors
        print("✓ 投递回复：准确关联、无效日期与取消不写、单独计入收件日、备份还原与撤回、手机；无额外请求", flush=True)
        interview_links(page, restore, fresh, today, pictures)
        assert mocked == [APPLICATION] and not unexpected and not errors
        print("✓ 邀约关联：原投递直连已有轮次，取消不写入，改期、刷新和解除关联保留原记录；无额外请求", flush=True)
        interview_from_reply(page, restore, fresh, today, pictures)
        assert mocked == [APPLICATION] and not unexpected and not errors
        print("✓ 从回复新增面试：一次保存即关联、拒绝重复、保留旧数据、进入提醒/复盘；无额外请求", flush=True)
        radar_application_focus(page, restore, fresh, pictures)
        assert mocked == [APPLICATION] and not unexpected and not errors
        print("✓ 岗位快筛：区分本人确认、待核实与历史导入，保留筛选条件，原站确认前提醒；无额外请求", flush=True)
        cross_source_application_clues(page, restore, fresh, today, pictures)
        assert mocked == [APPLICATION] and not unexpected and not errors
        print("✓ 跨渠道防重：找线索、区分来源与证据、保留筛选与草稿、不自动写入或前往外站；390/320px", flush=True)
        resume_checklist(page, restore, fresh, pictures)
        assert mocked == [APPLICATION] and not unexpected and not errors
        print("✓ 材料核对：换版、更新与删除仅重置受影响的简历核对，另存不变，岗位与投递历史保留；无额外请求", flush=True)
        application_handoff(page, restore, fresh, today, pictures)
        assert mocked == [APPLICATION, APPLICATION] and not unexpected and not errors
        print("✓ 投递动线：所选版本预览与导出、返回保留草稿、原站不写入、显式登记、已确认记录防覆盖；无真实外部请求", flush=True)
    finally:
        context.close()


def application_worklist(page, restore, backup, today):
    fixture = json.loads(backup)
    initial = fixture["jobs"][0]
    version = {"id": "worklist-local-resume", "name": "合成投递材料", "target": "", "summary": "合成项目经历", "skills": "", "evidence": ""}
    checklist = ["confirmed", "tailored", "reviewed"]

    def opportunity(ident, title, **overrides):
        base = dict(initial, id=ident, title=title, stage="saved", appliedOn="", followUp="", resumeId=version["id"],
                    prep=checklist, url=f"https://example.invalid/{ident}")
        return dict(base, **overrides)

    primary = opportunity("worklist-prime", "需要准备的样本岗位", resumeId="", prep=[])
    ready = opportunity("worklist-ready", "已备好材料的样本岗位")
    imported = opportunity("worklist-imported", "同名渠道样本岗位", source="boss", sourceApplied=True)
    similar = opportunity("worklist-similar", imported["title"], source="liepin", sourceApplied=False)
    sent = opportunity("worklist-sent", "已有真实留痕的样本岗位", stage="applied")
    archived = opportunity("worklist-archived", "归档样本岗位", stage="closed")
    action = {"jobId": sent["id"], "title": sent["title"], "company": sent["company"], "day": today,
              "channel": "email", "kind": "application", "result": "confirmed", "resumeLabel": ""}
    fixture.update(jobs=[primary, ready, imported, similar, sent, archived], resumes=[version],
                   manualActions=[action, dict(action, channel="official")])
    tab(page, "今天")
    restore(json.dumps(fixture, ensure_ascii=False).encode())
    panel = page.get_by_role("region", name="投递待办", exact=True)
    expect(panel).to_be_visible()
    expect(page.get_by_role("heading", name="已有岗位待本人投递")).to_be_visible()

    def select(name):
        control = button(panel, name, exact=False)
        control.press("Enter")
        expect(control).to_have_attribute("aria-pressed", "true")
        return panel.get_by_role("list", name=name, exact=True)

    expect(button(panel, "待本人投递", exact=False)).to_have_attribute("aria-pressed", "true")
    expect(panel.get_by_role("list", name="待本人投递").get_by_role("listitem")).to_have_count(1)
    for width in (1440, 390, 320):
        page.set_viewport_size({"width": width, "height": 900})
        select("本人确认已投")
        origin = page.url
        button(page, "查看待本人投递").press("Enter")
        expect(page).to_have_url(origin)
        expect(panel.get_by_role("heading", name="投递待办")).to_be_focused()
        expect(button(panel, "待本人投递", exact=False)).to_have_attribute("aria-pressed", "true")
        assert_width(page)
    assert state(page) == fixture
    verify = select("先核实")
    expect(verify.get_by_role("listitem")).to_have_count(2)
    expect(verify.get_by_text("历史来源标记", exact=False)).to_be_visible()
    expect(verify.get_by_text("并不代表本岗位已投", exact=False)).to_be_visible()
    done = select("本人确认已投")
    expect(done.get_by_role("listitem")).to_have_count(1)
    expect(done.get_by_text(sent["title"], exact=False)).to_be_visible()
    todo = select("待准备")
    expect(todo.get_by_text("先选用一份简历", exact=False)).to_be_visible()
    assert state(page) == fixture
    for width in (1440, 390, 320):
        page.set_viewport_size({"width": width, "height": 900})
        assert_width(page)

    button(todo, "查看岗位", exact=False).click()
    details = dialog(page)
    pick(details.get_by_label("关联简历版本"), version["id"])
    for label in ("核对岗位信息与招聘方", "选好简历，检查真实项目证据", "检查附件和投递文案"):
        details.get_by_label(label).check()
    button(details, "保存进度与准备").click()
    expect(details).to_have_count(0)
    ready_rows = select("待本人投递").get_by_role("listitem")
    expect(ready_rows).to_have_count(2)
    prepared = state(page)
    assert prepared["manualActions"] == fixture["manualActions"]
    button(ready_rows.filter(has_text=primary["title"]), "查看岗位", exact=False).click()
    log = details.get_by_role("region", name="人工操作留痕")
    button(log, "记录实际操作").click()
    pick(log.get_by_label("实际操作渠道"), "email")
    pick(log.get_by_label("操作类型"), "application")
    pick(log.get_by_label("操作结果"), "review")
    button(log, "保存人工操作").click()
    close(page)
    expect(ready_rows).to_have_count(1)
    expect(select("先核实").get_by_role("listitem")).to_have_count(3)
    queue = page.get_by_role("region", name="待核实的人工操作")
    button(queue, "去核实", exact=False).click()
    pick(details.get_by_label("核实结果"), "confirmed")
    button(details, "保存核实结果").click()
    expect(details).to_have_count(0)
    expect(verify.get_by_role("listitem")).to_have_count(2)
    expect(select("本人确认已投").get_by_role("listitem")).to_have_count(2)
    actual = state(page)
    assert actual["jobs"] == prepared["jobs"]
    assert actual["manualActions"][1:] == fixture["manualActions"]
    assert actual["manualActions"][0] == dict(action, jobId=primary["id"], title=primary["title"])
    page.reload()
    expect(select("本人确认已投").get_by_role("listitem")).to_have_count(2)
    assert state(page) == actual

    def use(sample, action_name):
        tab(page, "今天")
        restore(json.dumps(sample, ensure_ascii=False).encode())
        expect(button(page, action_name)).to_be_visible()

    checked_first = dict(fixture, jobs=[primary, imported, similar, sent])
    use(checked_first, "查看待核实岗位")
    expect(button(panel, "先核实", exact=False)).to_have_attribute("aria-pressed", "true")
    select("待准备")
    button(page, "查看待核实岗位").press("Enter")
    expect(panel.get_by_role("heading", name="投递待办")).to_be_focused()
    expect(verify.get_by_role("listitem")).to_have_count(2)
    assert state(page) == checked_first
    use(dict(fixture, jobs=[primary], manualActions=[]), "查看待准备岗位")
    use(dict(fixture, jobs=[primary], resumes=[], manualActions=[]), "准备简历")
    tomorrow = (date.fromisoformat(today) + timedelta(days=1)).isoformat()
    use(dict(fixture, jobs=[dict(sent, followUp=tomorrow)]), "去岗位雷达")

    round_ = {"id": "priority-round", "label": "合成业务一面", "date": tomorrow,
              "time": "14:00", "state": "scheduled", "result": "", "nextStep": "", "followUp": "", "reschedules": []}
    interviewed = dict(primary, stage="interview", interviews=[round_])
    with_interview = dict(fixture, jobs=[interviewed, ready, sent])
    use(with_interview, "查看求职进度")
    expect(button(page, "查看待本人投递")).to_have_count(0)
    today_meeting = dict(interviewed, interviews=[dict(round_, date=today)])
    use(dict(with_interview, jobs=[today_meeting, ready, sent]), "查看首场面试或回访")
    expect(page.get_by_text("合成业务一面 · 今天 14:00", exact=True)).to_have_count(1)
    expect(page.get_by_text("今日必跟进已全部清零")).to_have_count(0)
    button(page, "查看首场面试或回访").press("Enter")
    expect(dialog(page)).to_contain_text("合成业务一面")
    close(page)
    with_due = dict(with_interview, jobs=[interviewed, dict(ready, followUp=today), sent])
    use(with_due, "查看待跟进")
    journey = page.get_by_role("region", name="求职流程")
    expect(journey).to_have_attribute("data-compact", "true")
    for width in (1440, 390, 320):
        page.set_viewport_size({"width": width, "height": 844})
        page.evaluate("window.scrollTo(0, 0)")
        expect(page.get_by_role("region", name="今日必跟进", exact=True)).to_be_in_viewport()
        assert_width(page)
    button(page, "查看待跟进").press("Enter")
    expect(page.get_by_role("tab", name="求职进度", exact=True)).to_have_attribute("aria-selected", "true")
    assert state(page) == with_due
    tab(page, "今天")


def unscheduled_follow_ups(page, restore, backup, today):
    fixture = json.loads(backup)
    base = dict(fixture["jobs"][0], source="manual", sourceApplied=False, stage="inbox",
                url="", resumeId="", prep=[], appliedOn="", followUp="", interviews=[])
    day = date.fromisoformat(today)
    past = (day - timedelta(days=18)).isoformat()
    latest = (day - timedelta(days=11)).isoformat()
    tomorrow = (day + timedelta(days=1)).isoformat()
    primary = dict(base, id="unscheduled-real", title="十一天前投递的样本岗位")
    planned = dict(base, id="unscheduled-future", title="已经安排日期的样本岗位", followUp=tomorrow)
    imported = dict(base, id="unscheduled-imported", title="仅导入的样本岗位", sourceApplied=True, stage="applied")
    pending = dict(base, id="unscheduled-review", title="只有待核实的样本岗位")
    archived = dict(base, id="unscheduled-closed", title="已归档的样本岗位", stage="closed")
    interviewed = dict(base, id="unscheduled-interview", title="已面试的样本岗位", stage="interview")
    offer = dict(base, id="unscheduled-offer", title="已获邀约的样本岗位", stage="offer")
    removed = dict(base, id="unscheduled-removed", title="已移除的样本岗位")

    def application(job, sent_on=latest, channel="email", outcome="confirmed"):
        return {"jobId": job["id"], "title": job["title"], "company": job["company"], "day": sent_on,
                "channel": channel, "kind": "application", "result": outcome, "resumeLabel": ""}

    history = [application(primary, past), application(primary), application(primary, channel="official"),
               application(planned), application(pending, outcome="review"), application(archived), application(interviewed),
               application(offer), application(removed), dict(application(primary, today), kind="greeting")]
    fixture.update(jobs=[primary, planned, imported, pending, archived, interviewed, offer], resumes=[], manualActions=history)
    tab(page, "今天")
    restore(json.dumps(fixture, ensure_ascii=False).encode())
    week = page.get_by_role("region", name="近 7 天求职复盘", exact=True)
    expect(week.get_by_text("近 7 天没有到期或尚未安排跟进的已确认投递。", exact=True)).to_be_visible()
    week.locator("#outcomes summary").click()
    checks = week.get_by_role("list", name="尚未登记反馈的岗位")
    expect(checks.get_by_role("listitem")).to_have_count(1)
    expect(checks).to_contain_text(primary["title"])
    button(checks, "查看投递记录").click()
    expect(dialog(page)).to_contain_text(primary["title"])
    close(page)
    week.locator("#outcomes summary").click()
    expect(button(page, "核实首条结果")).to_be_visible()
    inbox = page.get_by_role("list", name="今日必跟进岗位列表").get_by_role("listitem")
    expect(inbox).to_have_count(2)
    expect(inbox.first).to_contain_text(pending["title"])
    expect(inbox.last).to_contain_text(primary["title"])
    button(page, "查看未安排跟进").press("Enter")
    expect(page.get_by_role("tab", name="求职进度", exact=True)).to_have_attribute("aria-selected", "true")
    panel = page.get_by_role("region", name="已投未安排跟进", exact=True)
    rows = panel.get_by_role("listitem")
    expect(rows).to_have_count(1)
    expect(rows.first).to_contain_text(primary["title"])
    expect(rows.first).to_contain_text(f"{latest} · 邮件、企业官网")
    assert state(page) == fixture
    opener = button(rows.first, "设置跟进日期", exact=False)
    details = dialog(page)
    date_input = details.get_by_label("下一次跟进")
    for width in (1440, 390, 320):
        page.set_viewport_size({"width": width, "height": 900})
        opener.press("Enter")
        expect(date_input).to_be_focused()
        expect(date_input).to_have_value("")
        assert_width(page)
        close(page)
        expect(opener).to_be_focused()
    # Reopen before the browser delivers the old dialog's queued close event.
    opener.press("Enter")
    expect(date_input).to_be_focused()
    date_input.fill(tomorrow)
    button(details, "关闭窗口").evaluate("close => { close.click(); document.activeElement.click() }")
    expect(date_input).to_be_focused()
    expect(date_input).to_have_value("")
    page.keyboard.press("Escape")
    expect(details).to_have_count(0)
    expect(opener).to_be_focused()
    assert state(page) == fixture
    opener.click()
    date_input.fill(today)
    button(details, "保存进度与准备").click()
    expect(panel).to_have_count(0)
    expect(page.get_by_role("heading", name="今天与逾期 1 项", exact=True)).to_be_visible()
    assert state(page) == dict(fixture, jobs=[dict(primary, followUp=today), *fixture["jobs"][1:]])
    page.reload()
    expect(panel).to_have_count(0)
    expect(page.get_by_role("heading", name="今天与逾期 1 项", exact=True)).to_be_visible()
    tab(page, "今天")
    expect(button(page, "查看待跟进")).to_be_visible()
    expect(week.get_by_text("近 7 天没有到期或尚未安排跟进的已确认投递。", exact=True)).to_be_visible()


def weekly_review(page, restore, backup, today, pictures):
    fixture = json.loads(backup)
    original = fixture["jobs"][0]
    current_day = date.fromisoformat(today)
    start = (current_day - timedelta(days=6)).isoformat()
    outside = (current_day - timedelta(days=7)).isoformat()
    tomorrow = (current_day + timedelta(days=1)).isoformat()
    unscheduled = dict(original, id="review-unscheduled", title="未设日期样本岗位", followUp="")
    scheduled = dict(original, id="review-scheduled", title="已排未来样本岗位", followUp=tomorrow)
    interview = dict(original, id="review-interview", title="已在面试样本岗位", stage="interview")
    imported = dict(original, id="review-imported", title="历史导入样本岗位", sourceApplied=True, appliedOn=today)
    fixture["jobs"].extend([unscheduled, scheduled, interview, imported])

    def application(job, day, channel):
        return {"jobId": job["id"], "title": job["title"], "company": job["company"], "day": day,
                "channel": channel, "kind": "application", "result": "confirmed", "resumeLabel": ""}

    fixture["manualActions"].extend([
        application(unscheduled, start, "email"), application(unscheduled, start, "official"),
        application(scheduled, today, "official"), application(interview, today, "boss"),
        application(original, outside, "referral"), application(original, tomorrow, "referral"),
    ])
    restore(json.dumps(fixture, ensure_ascii=False).encode())
    review = page.get_by_role("region", name="近 7 天求职复盘")
    expect(review.get_by_text(f"{start} 至 {today}（含今天）", exact=True)).to_be_visible()
    totals = review.locator("[aria-label='近 7 天人工操作合计']")
    for label, count in [("本人确认打招呼", 1), ("本人确认投递", 5), ("未成功", 1), ("待核实", 1)]:
        expect(totals.get_by_text(label, exact=True).locator("..").locator("dd")).to_have_text(str(count))
    expect(review.get_by_text("不代表招聘方回复", exact=False)).to_be_visible()

    rows = review.get_by_role("list", name="建议跟进的岗位").get_by_role("listitem")
    expect(rows).to_have_count(2)
    expect(rows.first).to_contain_text(original["title"])
    expect(rows.first).to_contain_text("跟进：今天")
    expect(rows.last).to_contain_text(unscheduled["title"])
    expect(rows.last).to_contain_text("未设跟进日期")
    expect(rows.last).to_contain_text(f"最近确认投递：{start} · 邮件、企业官网")
    review.get_by_text("按渠道查看", exact=True).click()
    channel = review.locator("details").get_by_role("listitem").filter(has_text="BOSS 直聘")
    expect(channel).to_contain_text("确认投递 2")
    if pictures:
        page.set_viewport_size({"width": 1440, "height": 1000})
        review.screenshot(path=pictures / "manual-weekly-review.png", animations="disabled")
    for width in (390, 320):
        page.set_viewport_size({"width": width, "height": 900})
        expect(button(rows.first, "查看跟进", exact=False)).to_be_visible()
        assert_width(page)

    before = state(page)
    button(rows.first, "查看跟进", exact=False).click()
    details = dialog(page)
    expect(details.get_by_label("下一次跟进")).to_have_value(today)
    assert state(page) == before
    details.get_by_label("下一次跟进").fill(tomorrow)
    button(details, "保存进度与准备").click()
    expect(rows).to_have_count(1)
    expect(rows.first).to_contain_text(unscheduled["title"])
    assert state(page)["jobs"][0]["followUp"] == tomorrow
    assert state(page)["manualActions"] == before["manualActions"]
    expect(totals.get_by_text("本人确认投递", exact=True).locator("..").locator("dd")).to_have_text("5")


def resume_version_outcomes(page, restore, backup, today, pictures):
    fixture = json.loads(backup)
    source = "abcdef01-0000-4000-8000-000000000001"
    version_a = f"rv_{source}_abcdef01-0000-4000-8000-000000000002"
    version_b = f"rv_{source}_abcdef01-0000-4000-8000-000000000003"
    job = dict(fixture["jobs"][0], resumeId=version_b)
    fixture["jobs"] = [job]
    fixture["resumes"] = [
        {"id": version, "name": label, "target": "", "summary": "仅供合成测试的简历正文", "skills": "", "evidence": ""}
        for version, label in ((version_a, "合成核对 A"), (version_b, "合成核对 B"), ("local-version", "普通简历名称"))
    ]
    old = dict(next(row for row in fixture["manualActions"] if row["kind"] == "application" and row["result"] == "confirmed"),
               day=(date.fromisoformat(today) - timedelta(days=1)).isoformat(), channel="email", resumeLabel="合成核对 A")
    fixture["manualActions"] = [old]
    restore(json.dumps(fixture, ensure_ascii=False).encode())
    tab(page, "岗位雷达")
    button(page, job["title"]).click()
    log = dialog(page).get_by_role("region", name="人工操作留痕")
    before = state(page)
    form = log.get_by_role("form", name="新增人工操作")
    label = "关联实际投递的核对版（可选）"
    select = form.get_by_role("combobox", name=label, exact=True)

    def start():
        button(log, "记录实际操作").click()
        pick(form.get_by_label("实际操作渠道"), "boss")
        pick(form.get_by_label("操作类型"), "application")
        pick(form.get_by_label("操作结果"), "review")
        expect(select).to_have_count(0)
        pick(form.get_by_label("操作结果"), "confirmed")
        expect_selected(select, "")  # Not the version currently selected on the job.
        expect_options(select, ["不关联，可只填写名称", "合成核对 A", "合成核对 B"])
        pick(select, version_a)
        expect(form.get_by_label("当时使用的简历版本（可选）")).to_have_count(0)

    start()
    button(form, "取消记录").click()
    assert state(page) == before
    start()
    button(form, "保存人工操作").click()
    expect(log.get_by_text("已关联实际提交的核对版", exact=True)).to_be_visible()
    result = dict(old, day=today, channel="boss", resumeVersionId=version_a)
    assert state(page) == dict(before, manualActions=[result, old])
    correction_button = button(log, f"更正操作：{today} BOSS 直聘 投递")
    edit = log.get_by_role("form", name="更正人工操作")
    saved_version = edit.get_by_role("combobox", name=label)
    correction_button.click()
    pick(edit.get_by_label("操作结果"), "review")
    expect(saved_version).to_have_count(0)
    pick(edit.get_by_label("操作结果"), "confirmed")
    expect_selected(saved_version, version_a)
    button(edit, "保存人工操作").click()
    assert state(page) == dict(before, manualActions=[result, old])
    button(log, f"登记回复：{today} · BOSS 直聘 · 投递").click()
    log.get_by_label("首次收到回复日期").fill(today)
    button(log, "保存回复记录").click()
    button(log, f"新增并关联面试：{today} · BOSS 直聘 · 投递").click()
    interview = log.get_by_role("form", name="新增并关联面试")
    interview.get_by_label("轮次名称").fill("合成业务面试")
    interview.get_by_label("面试日期").fill((date.fromisoformat(today) + timedelta(days=1)).isoformat())
    interview.get_by_label("面试时间").fill("14:45")
    button(interview, "保存面试记录").click()
    expect(interview).to_have_count(0)
    recorded = state(page)
    assert recorded["manualActions"] == [dict(result, replyOn=today), old]
    close(page)
    tab(page, "今天")
    review = page.get_by_role("region", name="近 7 天求职复盘")
    summary = review.locator("summary").filter(has_text="按核对版回看本期投递")
    groups = review.get_by_role("list", name="本期核对版结果")
    card = groups.locator(":scope > li")
    expect(groups).to_be_hidden()
    summary.press("Enter")
    expect(summary).to_be_focused()
    expect(review.get_by_text("未关联核对版 · 1 条", exact=True)).to_be_visible()
    expect(card).to_have_count(1)
    for value in ("合成核对 A", "本人确认投递 1", "已登记回复 1", "有未取消面试 1"):
        expect(card.get_by_text(value, exact=True)).to_be_visible()
    card.get_by_text("查看投递明细", exact=True).press("Enter")
    rows = card.get_by_role("list", name="这版对应的投递")
    expect(rows.get_by_role("listitem")).to_have_count(1)
    expect(rows.get_by_text(f"投递：{today} · BOSS 直聘", exact=True)).to_be_visible()
    expect(rows.get_by_text(f"首次回复：{today} · 已关联未取消面试", exact=True)).to_be_visible()
    shortcut = rows.get_by_role("link", name="用投递版对照岗位", exact=False)
    expected = "/run-preview#job-advice?" + urlencode({"job": job["id"], "resume": version_a})
    expect(shortcut).to_have_attribute("href", expected)
    expect(shortcut).to_have_attribute("target", "_blank")
    assert recorded["jobs"][0]["resumeId"] == version_b
    for width in (1440, 390, 320):
        page.set_viewport_size({"width": width, "height": 900})
        assert_width(page)
        if pictures:
            review.screenshot(path=pictures / f"resume-outcomes-expanded-{width}.png", animations="disabled")
    button(rows, "查看岗位").click()
    correction_button.click()
    expect_selected(saved_version, version_a)
    if pictures:
        edit.screenshot(path=pictures / "resume-outcomes-edit-320.png", animations="disabled")
    button(edit, "取消记录").click()
    close(page)
    assert state(page) == recorded
    # Restoring without the old version must not change the recorded attribution.
    without_a = dict(recorded, resumes=fixture["resumes"][2:], jobs=[dict(recorded["jobs"][0], resumeId="")])
    restore(json.dumps(without_a, ensure_ascii=False).encode())
    if not groups.is_visible():
        summary.press("Enter")
    expect(card.get_by_text("历史核对版：当前工作台没有这份版本，投递记录仍保留。", exact=True)).to_be_visible()
    if not rows.is_visible():
        card.get_by_text("查看投递明细", exact=True).press("Enter")
    assert state(page) == without_a
    expect(shortcut).to_have_count(0)
    button(rows, "查看岗位").click()
    correction_button.click()
    expect_selected(saved_version, version_a)
    saved_version.focus()
    pick(saved_version, "")
    expect(saved_version).to_be_focused()
    expect_options(saved_version, ["不关联，可只填写名称", "合成核对 A（历史核对版）"])
    pick(saved_version, version_a)
    button(edit, "保存人工操作").click()
    close(page)
    assert state(page) == without_a
    archived = dict(recorded, jobs=[dict(recorded["jobs"][0], stage="closed")])
    restore(json.dumps(archived, ensure_ascii=False).encode())
    if not groups.is_visible():
        summary.press("Enter")
    if not rows.is_visible():
        card.get_by_text("查看投递明细", exact=True).press("Enter")
    expect(button(rows, "查看岗位")).to_be_visible()
    expect(shortcut).to_have_count(0)
    assert state(page) == archived
    restore(json.dumps(recorded, ensure_ascii=False).encode())
    if not groups.is_visible():
        summary.press("Enter")
    if not rows.is_visible():
        card.get_by_text("查看投递明细", exact=True).press("Enter")
    button(rows, "查看岗位").click()
    correction_button.click()
    pick(saved_version, version_b)
    button(edit, "保存人工操作").click()
    close(page)
    expect(card.get_by_text("合成核对 B", exact=True)).to_be_visible()
    expect(card.get_by_text("有未取消面试 1", exact=True)).to_be_visible()
    assert state(page) == dict(recorded, manualActions=[dict(result, resumeLabel="合成核对 B", resumeVersionId=version_b, replyOn=today), old])


def review_resume_attribution(page, restore, backup, today):
    fixture = json.loads(backup)
    source = "abcdef01-0000-4000-8000-000000000001"
    version_a = f"rv_{source}_abcdef01-0000-4000-8000-000000000002"
    version_b = f"rv_{source}_abcdef01-0000-4000-8000-000000000003"
    versions = [{"id": ident, "name": name, "target": "", "summary": "", "skills": "", "evidence": ""}
                for ident, name in ((version_a, "核对 A（此岗位当前选中）"), (version_b, "核对 B"), ("local-version", "普通简历"))]
    sent = next(row for row in fixture["manualActions"] if row["result"] == "confirmed" and row["kind"] == "application")
    yesterday = (date.fromisoformat(today) - timedelta(days=1)).isoformat()
    older = dict(sent, day=yesterday, channel="email", resumeLabel=versions[0]["name"], replyOn=today)
    removed = dict(sent, jobId="removed-retro", title="已移除的历史岗位", channel="official", resumeLabel="只剩手填名称")
    key = json.dumps([older["jobId"], yesterday, "email", "application"], separators=(",", ":"))
    round_ = {"id": "retro-linked-round", "label": "合成业务一面", "date": today, "time": "14:00",
              "state": "completed", "result": "原有合成结果", "nextStep": "", "followUp": "", "reschedules": [], "applicationKey": key}
    job = dict(fixture["jobs"][0], resumeId=version_a, interviews=[round_])
    fixture.update(jobs=[job], resumes=versions, manualActions=[dict(sent, resumeLabel=versions[0]["name"], resumeVersionId=version_a), older, removed])
    review = page.get_by_role("region", name="近 7 天求职复盘")
    summary = review.locator("summary").filter(has_text="按核对版回看本期投递")
    unlinked = review.locator("summary").filter(has_text="未关联核对版")
    missing = review.get_by_role("list", name="本期未关联核对版的投递")

    def open_unlinked():
        if not unlinked.is_visible():
            summary.press("Enter")
        if not missing.is_visible():
            unlinked.press("Enter")

    tab(page, "今天")
    no_versions = dict(fixture, resumes=versions[2:], jobs=[dict(job, resumeId="")])
    restore(json.dumps(no_versions, ensure_ascii=False).encode())
    open_unlinked()
    expect(review.get_by_text("工作台还没有可选的核对版，可在「简历材料」加入。", exact=True)).to_be_visible()
    expect(button(missing, "补记版本", exact=False)).to_have_count(0)
    assert state(page) == no_versions

    backup_bytes = json.dumps(fixture, ensure_ascii=False).encode()
    restore(backup_bytes)
    open_unlinked()
    expect(unlinked).to_have_text("未关联核对版 · 2 条")
    row = missing.get_by_role("listitem").filter(has_text=f"投递：{yesterday} · 邮件")
    expect(row.get_by_text(f"原留痕名称：{versions[0]['name']}", exact=True)).to_be_visible()
    gone = missing.get_by_role("listitem").filter(has_text=removed["title"])
    expect(gone.get_by_text("岗位已移除，保留投递历史。", exact=True)).to_be_visible()
    expect(gone.get_by_role("button")).to_have_count(0)

    trigger = button(row, "补记版本", exact=False)
    modal = page.get_by_role("dialog", name="补记实际投递版本")
    choice = modal.get_by_role("combobox", name="实际提交的核对版")
    save = button(modal, "保存版本关联")
    cancel = button(modal, "取消补记")
    trigger.press("Enter")
    expect(modal.get_by_text(f"投递：{yesterday} · 邮件", exact=True)).to_be_visible()
    expect_selected(choice, "")
    expect_options(choice, ["请选择当时确实提交的版本", versions[0]["name"], versions[1]["name"]])
    expect(save).to_be_disabled()
    for width in (1440, 390, 320):
        page.set_viewport_size({"width": width, "height": 900})
        expect(save).to_be_visible()
        assert_width(page)
    pick(choice, version_b)
    cancel.click()
    expect(trigger).to_be_focused()
    assert state(page) == fixture

    trigger.click()
    pick(choice, version_b)
    writer = page.context.new_page()
    try:
        writer.goto(page.url)
        tab(writer, "岗位雷达")
        button(writer, job["title"]).click()
        log = dialog(writer).get_by_role("region", name="人工操作留痕")
        button(log, f"更正操作：{yesterday} 邮件 投递").click()
        pick(log.get_by_label("关联实际投递的核对版（可选）"), version_a)
        button(log, "保存人工操作").click()
        expect(log.get_by_text("已关联实际提交的核对版", exact=True)).to_have_count(2)
    finally:
        writer.close()
    saved_elsewhere = dict(fixture, manualActions=[fixture["manualActions"][0], dict(older, resumeVersionId=version_a), removed])
    assert state(page) == saved_elsewhere
    save.click()
    expect(modal.get_by_role("alert")).to_contain_text("状态或版本已变更")
    assert state(page) == saved_elsewhere
    cancel.click()
    expect(unlinked).to_be_focused()

    restore(backup_bytes)
    open_unlinked()
    trigger.click()
    expect_selected(choice, "")
    pick(choice, version_b)
    save.click()
    expect(modal).to_have_count(0)
    expect(unlinked).to_be_focused()
    expect(unlinked).to_have_text("未关联核对版 · 1 条")
    expect(row).to_have_count(0)
    expected = dict(fixture, manualActions=[fixture["manualActions"][0], dict(older, resumeLabel=versions[1]["name"], resumeVersionId=version_b), removed])
    assert state(page) == expected
    page.reload()
    open_unlinked()
    cards = review.get_by_role("list", name="本期核对版结果")
    card = cards.locator(":scope > li").filter(has_text=versions[1]["name"])
    expect(card).to_contain_text("已登记回复 1")
    expect(card).to_contain_text("有未取消面试 1")
    card.get_by_text("查看投递明细", exact=True).press("Enter")
    expect(card.get_by_text(f"投递：{yesterday} · 邮件", exact=True)).to_be_visible()
    assert state(page) == expected


def manual_replies(page, restore, backup, today, pictures):
    fixture = json.loads(backup)
    current_day = date.fromisoformat(today)
    sent_on = (current_day - timedelta(days=8)).isoformat()
    too_early = (current_day - timedelta(days=9)).isoformat()
    yesterday = (current_day - timedelta(days=1)).isoformat()
    sent = next(row for row in fixture["manualActions"] if row["result"] == "confirmed" and row["kind"] == "application")
    older = dict(sent, day=sent_on, channel="email")
    fixture["manualActions"].append(older)
    legacy = json.dumps(fixture, ensure_ascii=False).encode()
    restore(legacy)
    review = page.get_by_role("region", name="近 7 天求职复盘")
    expect(review.get_by_text("本期收到的回复 · 0 条", exact=True)).to_be_visible()
    totals = review.locator("[aria-label='近 7 天人工操作合计']")
    sent_count = totals.get_by_text("本人确认投递", exact=True).locator("..").locator("dd")
    expect(sent_count).to_have_text("1")
    button(review, "查看跟进", exact=False).click()
    detail = dialog(page)
    log = detail.get_by_role("region", name="人工操作留痕")
    expect(button(log, f"登记回复：{today} · BOSS 直聘 · 打招呼")).to_have_count(0)
    expect(button(log, f"登记回复：{today} · 企业官网 · 投递")).to_have_count(0)

    before = state(page)
    add = button(log, f"登记回复：{sent_on} · 邮件 · 投递")
    edit = button(log, f"更正回复：{sent_on} · 邮件 · 投递")
    add.click()
    editor = log.get_by_role("form", name="登记投递回复")
    received = editor.get_by_label("首次收到回复日期")
    expect(editor.get_by_text(f"原投递：{sent_on} · 邮件 · 投递", exact=True)).to_be_visible()
    expect(received).to_have_attribute("min", sent_on)
    expect(received).to_have_attribute("max", today)
    received.fill(too_early)
    button(editor, "保存回复记录").click()
    expect(editor).to_be_visible()
    assert received.evaluate("(input) => input.validity.rangeUnderflow") and state(page) == before
    button(editor, "取消登记回复").click()
    expect(editor).to_have_count(0)
    assert state(page) == before

    add.click()
    received.fill(yesterday)
    button(editor, "保存回复记录").click()
    expect(log.get_by_text(f"首次收到回复：{yesterday}", exact=True)).to_be_visible()
    assert state(page) == dict(before, manualActions=[
        dict(row, replyOn=yesterday) if row == older else row for row in before["manualActions"]
    ])
    edit.click()
    expect(received).to_have_value(yesterday)
    received.fill(today)
    button(editor, "保存回复记录").click()
    expect(log.get_by_text(f"首次收到回复：{today}", exact=True)).to_be_visible()
    close(page)

    summary = review.get_by_text("本期收到的回复 · 1 条", exact=True)
    summary.click()
    replies = review.get_by_role("list", name="本期收到的回复")
    expect(replies.get_by_text(f"首次回复：{today} · 邮件 · 原投递：{sent_on}", exact=True)).to_be_visible()
    expect(sent_count).to_have_text("1")
    if pictures:
        page.set_viewport_size({"width": 1440, "height": 1000})
        review.screenshot(path=pictures / "manual-replies-review.png", animations="disabled")
    for width in (390, 320):
        page.set_viewport_size({"width": width, "height": 900})
        expect(button(replies, "查看岗位")).to_be_visible()
        assert_width(page)

    button(page, "本机数据").click()
    with page.expect_download() as exported:
        button(dialog(page), "下载工作台备份").click()
    with_reply = Path(exported.value.path()).read_bytes()
    assert json.loads(with_reply) == state(page)
    close(page)
    restore(legacy)
    expect(review.get_by_text("本期收到的回复 · 0 条", exact=True)).to_be_visible()
    restore(with_reply)
    expect(summary).to_be_visible()
    expect(sent_count).to_have_text("1")
    if not replies.is_visible():
        summary.click()
    button(replies, "查看岗位").click()
    edit.click()
    expect(received).to_have_value(today)
    received.fill("")
    button(editor, "保存回复记录").click()
    expect(log.get_by_text("已清除回复日期，原投递记录保留。", exact=True)).to_be_visible()
    assert state(page) == before
    close(page)
    expect(review.get_by_text("本期收到的回复 · 0 条", exact=True)).to_be_visible()
    expect(sent_count).to_have_text("1")


def interview_links(page, restore, backup, today, pictures):
    fixture = json.loads(backup)
    job = fixture["jobs"][0]
    application = next(row for row in fixture["manualActions"] if row["result"] == "confirmed" and row["kind"] == "application")
    application["replyOn"] = today
    first = {"id": "round-one", "label": "样本技术一面", "date": today, "time": "10:00", "state": "awaiting",
             "result": "已有面试纪要", "nextStep": "", "followUp": "", "reschedules": []}
    second = dict(first, id="round-two", label="样本业务复面", time="15:30", state="scheduled", result="")
    job["interviews"] = [first, second]
    restore(json.dumps(fixture, ensure_ascii=False).encode())
    review = page.get_by_role("region", name="近 7 天求职复盘")
    summary = review.get_by_text("本期收到的回复 · 1 条", exact=True)
    replies = review.get_by_role("list", name="本期收到的回复")
    if not replies.is_visible():
        summary.click()
    button(replies, "查看岗位").click()
    detail = dialog(page)
    log = detail.get_by_role("region", name="人工操作留痕")
    rounds = detail.get_by_role("region", name="面试轮次")
    link = button(log, f"关联面试：{today} · BOSS 直聘 · 投递")
    editor = log.get_by_role("form", name="关联已有面试")
    before = state(page)
    link.click()
    chosen = editor.get_by_label("已有面试轮次")
    expect(chosen).to_be_focused()
    expect_selected(chosen, "")
    pick(chosen, "round-one")
    button(editor, "取消关联").click()
    expect(editor).to_have_count(0)
    assert state(page) == before

    link.click()
    pick(chosen, "round-two")
    button(editor, "保存面试关联").click()
    source_text = f"关联投递：{today} · BOSS 直聘 · 首次回复 {today}"
    second_card = rounds.get_by_role("listitem").filter(has_text=second["label"])
    expect(second_card.get_by_text(source_text, exact=True)).to_be_visible()
    expect(rounds.get_by_role("listitem")).to_have_count(2)
    expect(log.get_by_text(f"已关联面试：{second['label']}", exact=True)).to_be_visible()
    signature = json.dumps([application["jobId"], today, "boss", "application"], separators=(",", ":"))
    assert state(page) == dict(before, jobs=[dict(job, interviews=[first, dict(second, applicationKey=signature)])])
    for width in (390, 320):
        page.set_viewport_size({"width": width, "height": 900})
        assert_width(page)

    button(rounds, f"编辑面试：{second['label']}").click()
    form = rounds.get_by_role("form", name="编辑面试记录")
    form.get_by_label("面试时间").fill("16:00")
    button(form, "保存面试记录").click()
    expect(second_card.get_by_text(source_text, exact=True)).to_be_visible()
    expected_second = dict(second, time="16:00", applicationKey=signature, reschedules=[{"date": today, "time": "15:30"}])
    assert state(page) == dict(before, jobs=[dict(job, interviews=[first, expected_second])])
    close(page)
    page.reload()
    summary.click()
    expect(replies.get_by_text(f"已关联面试：{second['label']}", exact=True)).to_be_visible()
    if pictures:
        page.set_viewport_size({"width": 1440, "height": 1000})
        review.screenshot(path=pictures / "interview-application-link.png", animations="disabled")
    button(replies, "查看岗位").click()
    button(second_card, f"解除投递关联：{second['label']}").click()
    expect(second_card.get_by_text(source_text, exact=True)).to_have_count(0)
    expect(log.get_by_text(f"首次收到回复：{today}", exact=True)).to_be_visible()
    del expected_second["applicationKey"]
    assert state(page) == dict(before, jobs=[dict(job, interviews=[first, expected_second])])
    close(page)
    expect(replies.get_by_text(f"已关联面试：{second['label']}", exact=True)).to_have_count(0)


def interview_from_reply(page, restore, backup, today, pictures):
    fixture = json.loads(backup)
    job = fixture["jobs"][0]
    tomorrow = (date.fromisoformat(today) + timedelta(days=1)).isoformat()
    application = next(row for row in fixture["manualActions"] if row["result"] == "confirmed" and row["kind"] == "application")
    application["replyOn"] = today
    first = {"id": "already-round", "label": "样本业务一面", "date": tomorrow, "time": "09:15", "state": "scheduled",
             "result": "原有安排", "nextStep": "", "followUp": "", "reschedules": []}
    job["interviews"] = [first]
    restore(json.dumps(fixture, ensure_ascii=False).encode())
    tab(page, "岗位雷达")
    button(page, job["title"]).click()
    detail = dialog(page)
    log = detail.get_by_role("region", name="人工操作留痕")
    rounds = detail.get_by_role("region", name="面试轮次")
    start = button(log, f"新增并关联面试：{today} · BOSS 直聘 · 投递")
    expect(button(log, "新增并关联面试：", exact=False)).to_have_count(1)
    before = state(page)
    start.press("Enter")
    form = log.get_by_role("form", name="新增并关联面试")
    name = form.get_by_label("轮次名称")
    appointment = form.get_by_label("面试日期")
    time_field = form.get_by_label("面试时间")
    expect(name).to_be_focused()
    expect(appointment).to_have_value("")
    expect(form.get_by_text(f"原投递：{today} · BOSS 直聘 · 投递 · 首次回复 {today}")).to_be_visible()
    button(form, "取消编辑").click()
    expect(form).to_have_count(0)
    expect(start).to_be_focused()
    assert state(page) == before

    start.click()
    name.fill(first["label"])
    appointment.fill(tomorrow)
    time_field.fill(first["time"])
    save = button(form, "保存面试记录")
    save.click()
    expect(form.get_by_role("alert")).to_contain_text("已有同名同时间的面试")
    assert state(page) == before
    expect(name).to_have_value(first["label"])
    label = "由投递回复新增的面试"
    name.fill(label)
    time_field.fill("14:45")
    for width in (1440, 390, 320):
        page.set_viewport_size({"width": width, "height": 900})
        expect(save).to_be_visible()
        assert_width(page)
        if pictures:
            form.scroll_into_view_if_needed()
            page.screenshot(path=pictures / f"interview-from-reply-{width}.png", animations="disabled")
    save.click()
    expect(form).to_have_count(0)
    expect(log.get_by_text("已新增面试并关联这条投递。求职进度未改变。")).to_be_visible()
    expect(rounds.get_by_role("listitem")).to_have_count(2)
    source_text = f"关联投递：{today} · BOSS 直聘 · 首次回复 {today}"
    expect(rounds.get_by_role("listitem").filter(has_text=label).get_by_text(source_text, exact=True)).to_be_visible()
    written = state(page)
    saved = written["jobs"][0]["interviews"][1]
    signature = json.dumps([job["id"], today, "boss", "application"], separators=(",", ":"))
    assert {key: saved[key] for key in ("label", "date", "time", "applicationKey", "reschedules")} == {
        "label": label, "date": tomorrow, "time": "14:45", "applicationKey": signature, "reschedules": []}
    assert written == dict(before, jobs=[dict(job, interviews=[first, saved])])
    close(page)
    tab(page, "今天")
    page.reload()
    reminders = page.get_by_role("region", name="面试与回复提醒")
    expect(reminders.get_by_text(f"{job['title']} · {label}", exact=True)).to_be_visible()
    review = page.get_by_role("region", name="近 7 天求职复盘")
    review.get_by_text("本期收到的回复 · 1 条", exact=True).click()
    expect(review.get_by_text(f"已关联面试：{label}", exact=True)).to_be_visible()


def radar_application_focus(page, restore, backup, pictures):
    fixture = json.loads(backup)
    original = fixture["jobs"][0]
    new_jobs = [
        dict(original, id="signal-review", title="数据待核实样本", url=""),
        dict(original, id="signal-import", title="数据历史导入样本", sourceApplied=True, url=""),
        dict(original, id="signal-closed", title="数据已归档样本", stage="closed", url=""),
        dict(original, id="signal-interview", title="数据面试中样本", stage="interview", url=""),
        dict(original, id="signal-failed", title="数据可再次评估样本", url=""),
        dict(original, id="signal-other", title="前端其他岗位样本", url=""),
    ]
    fixture["jobs"].extend(new_jobs)
    pending = next(row for row in fixture["manualActions"] if row["result"] == "review")
    fixture["manualActions"].extend([
        dict(pending, jobId="signal-review", title=new_jobs[0]["title"]),
        dict(pending, jobId="signal-failed", title=new_jobs[4]["title"], result="failed"),
    ])
    restore(json.dumps(fixture, ensure_ascii=False).encode())
    tab(page, "岗位雷达")
    radar = page.get_by_role("tabpanel", name="岗位雷达")
    search = radar.get_by_label("搜索岗位、公司或技能")
    search.fill("数据")
    button(radar, "筛选").click()
    expect(radar.get_by_text("6 个结果 · 共收录 7 个岗位", exact=True)).to_be_visible()
    for title, signal in [(original["title"], "本人确认曾投递"), (new_jobs[0]["title"], "投递结果待核实"),
                          (new_jobs[1]["title"], "历史来源标为已投递")]:
        card = radar.get_by_role("article").filter(has=button(page, title))
        expect(card.get_by_text(signal, exact=True)).to_be_visible()
    if pictures:
        page.set_viewport_size({"width": 1440, "height": 1050})
        radar.screenshot(path=pictures / "radar-application-signals.png", animations="disabled")
    for width in (390, 320):
        page.set_viewport_size({"width": width, "height": 900})
        assert_width(page)

    baseline = state(page)
    focus = button(radar, "只看待筛机会")
    focus.click()
    expect(focus).to_have_attribute("aria-pressed", "true")
    expect(radar.get_by_text("1 个结果 · 共收录 7 个岗位", exact=True)).to_be_visible()
    expect(radar.get_by_role("article")).to_have_count(1)
    expect(button(radar, new_jobs[4]["title"])).to_be_visible()
    assert state(page) == baseline

    search.fill(original["title"])
    button(radar, "筛选").click()
    expect(radar.get_by_role("heading", name="当前条件下没有待筛机会")).to_be_visible()
    button(radar, "查看当前筛选的全部结果").click()
    expect(search).to_have_value(original["title"])
    expect(radar.get_by_role("article")).to_have_count(1)
    button(radar, original["title"]).click()
    detail = dialog(page)
    button(detail, "前往原渠道").click()
    expect(detail.get_by_text("本机提示：本人确认曾投递。请先核对原渠道记录，避免重复投递。", exact=True)).to_be_visible()
    button(detail, "返回详情").click()
    close(page)
    assert state(page)["jobs"] == baseline["jobs"]
    assert state(page)["manualActions"] == baseline["manualActions"]


def cross_source_application_clues(page, restore, backup, today, pictures):
    page.set_viewport_size({"width": 1440, "height": 900})
    fixture = json.loads(backup)
    sample = dict(fixture["jobs"][0], title="ERP 实施顾问", company="合成物流", location="深圳", workplace="hybrid",
                  stage="saved", sourceApplied=False, appliedOn="", followUp="", note="", description="",
                  url="", resumeId="", prep=[])
    target = dict(sample, id="cross-target", source="boss", url=APPLICATION, description="只看合成交付组")
    confirmed = dict(sample, id="cross-confirmed", source="liepin", title="ＥＲＰ实施顾问", location="深圳市", stage="closed")
    pending = dict(sample, id="cross-pending", source="zhilian", location="地点待确认")
    imported = dict(sample, id="cross-imported", source="51job", sourceApplied=True, stage="applied")
    same_source = dict(sample, id="cross-same", source="boss", stage="applied")
    other_city = dict(sample, id="cross-other-city", source="manual", location="南京", stage="applied")
    distinct = dict(target, id="cross-distinct", title="数据库运维", stage="inbox", url="")
    fixture["jobs"] = [target, confirmed, pending, imported, same_source, other_city, distinct]
    fixture["manualActions"] = [
        {"jobId": job["id"], "title": job["title"], "company": job["company"], "day": today,
         "channel": job["source"], "kind": "application", "result": result, "resumeLabel": ""}
        for job, result in ((confirmed, "confirmed"), (pending, "review"))
    ]
    restore(json.dumps(fixture, ensure_ascii=False).encode())
    tab(page, "岗位雷达")
    radar = page.get_by_role("tabpanel", name="岗位雷达")
    search = radar.get_by_label("搜索岗位、公司或技能")
    search.fill("只看合成交付组")
    button(radar, "筛选").click()
    expect(radar.get_by_role("article")).to_have_count(2)
    baseline = state(page)
    current = radar.get_by_role("article").filter(has=button(page, target["title"]))
    expect(current.get_by_text("其他来源有 3 条投递线索", exact=True)).to_be_visible()
    for label in ("本人确认曾投递", "投递结果待核实", "历史来源标为已投递"):
        expect(current.get_by_text(label, exact=True)).to_have_count(0)
    expect(radar.get_by_role("article").filter(has=button(page, distinct["title"]))
           .get_by_text("其他来源有", exact=False)).to_have_count(0)

    focus = button(radar, "只看待筛机会")
    cross_filter = button(radar, "只看有跨渠道线索")
    focus.click()
    expect(button(radar, target["title"])).to_be_visible()
    cross_filter.press("Enter")
    expect(focus).to_have_attribute("aria-pressed", "false")
    expect(cross_filter).to_have_attribute("aria-pressed", "true")
    expect(radar.get_by_role("article")).to_have_count(1)
    expect(button(radar, target["title"])).to_be_visible()
    assert state(page) == baseline

    button(radar, target["title"]).click()
    detail = dialog(page)
    note = detail.get_by_label("跟进备注")
    draft = "核对期间草稿不要丢"
    note.fill(draft)
    button(detail, "前往原渠道").click()
    expect(detail.get_by_role("heading", name="核对渠道，然后自行投递")).to_be_focused()
    panel = detail.locator("details:visible").filter(has_text="跨渠道投递线索 · 3 条")
    expect(panel).to_be_visible()
    expect(detail.get_by_text("不能确认是同一岗位", exact=False)).to_be_visible()
    summary = panel.locator("summary")
    if panel.get_attribute("open") is None:
        summary.press("Enter")
    rows = panel.get_by_role("listitem")
    expect(rows).to_have_count(3)
    for row, (source, label) in zip(rows.all(), (("猎聘", "本人确认曾投递"), ("智联招聘", "投递结果待核实"),
                                                ("前程无忧", "历史来源标为已投递")), strict=True):
        expect(row.get_by_text(source, exact=True)).to_be_visible()
        expect(row.get_by_text(label, exact=True)).to_be_visible()
    expect(rows.nth(1).get_by_text("地点需核对", exact=False)).to_be_visible()
    link = rows.first.get_by_role("link", name="核对本机记录")
    expect(link).to_have_attribute("href", "/#radar?job=cross-confirmed")
    expect(link).to_have_attribute("rel", "noopener noreferrer")
    for width in (1440, 390, 320):
        page.set_viewport_size({"width": width, "height": 900})
        assert_width(page)
        assert detail.evaluate("el => el.scrollWidth <= el.clientWidth")
        if pictures:
            page.screenshot(path=pictures / f"cross-source-{width}.png", animations="disabled")
    with page.context.expect_page() as opened:
        link.press("Enter")
    related = opened.value
    try:
        expect(related.get_by_role("dialog", name=confirmed["title"])).to_be_visible()
        expect(related.get_by_role("dialog").get_by_text("本人确认曾投递", exact=True)).to_be_visible()
    finally:
        related.close()
    expect(detail.get_by_role("link", name="确认打开原渠道")).to_have_attribute("href", APPLICATION)
    button(detail, "返回详情").click()
    expect(note).to_have_value(draft)
    expect(detail.locator("details:visible").filter(has_text="跨渠道投递线索 · 3 条")).to_be_visible()
    close(page)
    assert state(page) == baseline

    search.fill(distinct["title"])
    button(radar, "筛选").click()
    expect(radar.get_by_role("heading", name="当前条件下没有跨渠道投递线索")).to_be_visible()
    button(radar, "查看当前筛选的全部结果").click()
    expect(search).to_have_value(distinct["title"])
    expect(button(radar, distinct["title"])).to_be_visible()
    assert state(page)["manualActions"] == baseline["manualActions"]


def resume_checklist(page, restore, backup, pictures):
    fixture = json.loads(backup)
    base = {"id": "checklist-a", "name": "材料样本 A", "summary": "维护数据对账和 SQL 质量检查",
            "target": "实施", "skills": "SQL", "evidence": "验证一套合成数据"}
    alternate = dict(base, id="checklist-b", name="材料样本 B", summary="准备第二份合成材料")
    fixture["resumes"] = [base, alternate]
    first = dict(fixture["jobs"][0], resumeId=base["id"], prep=["confirmed", "tailored", "reviewed"])
    other = dict(first, id="checklist-other", title="未更换材料样本岗位", url="")
    fixture["jobs"] = [first, other]
    restore(json.dumps(fixture, ensure_ascii=False).encode())
    tab(page, "岗位雷达")

    def open_job():
        button(page, first["title"]).click()
        detail = dialog(page)
        return (detail, detail.get_by_role("checkbox", name="核对岗位信息与招聘方"),
                detail.get_by_role("checkbox", name="选好简历，检查真实项目证据"),
                detail.get_by_role("checkbox", name="检查附件和投递文案"))

    detail, confirmed, tailored, reviewed = open_job()
    expect(tailored).to_be_checked()
    expect(reviewed).to_be_checked()
    pick(detail.get_by_label("关联简历版本"), alternate["id"])
    expect(confirmed).to_be_checked()
    expect(tailored).not_to_be_checked()
    expect(reviewed).not_to_be_checked()
    expect(detail.get_by_text("更换简历后，请重新核对材料。", exact=True)).to_be_visible()
    assert state(page) == fixture
    if pictures:
        page.set_viewport_size({"width": 1440, "height": 1000})
        detail.get_by_role("heading", name="投递前准备").locator("..").screenshot(
            path=pictures / "resume-checklist-reset.png", animations="disabled"
        )
    tailored.check()
    reviewed.check()
    button(detail, "保存进度与准备").click()
    expected = dict(first, resumeId=alternate["id"])
    assert state(page)["jobs"] == [expected, other]

    tab(page, "简历材料")
    card = page.get_by_role("article").filter(has=page.get_by_role("heading", name=alternate["name"], exact=True))
    button(card, "编辑版本").click()
    form = dialog(page)
    form.get_by_label("版本名称").fill("另存材料样本")
    button(form, "另存为新版本").click()
    assert state(page)["jobs"] == [expected, other]
    button(card, "编辑版本").click()
    button(form, "保存简历版本").click()
    assert state(page)["jobs"] == [expected, other]
    older_tab = page.context.new_page()
    try:
        older_tab.goto(page.url.split("#")[0] + "#radar")
        button(older_tab, first["title"]).click()
        stale_detail = dialog(older_tab)
        stale_check = stale_detail.get_by_role("checkbox", name="检查附件和投递文案")
        expect(stale_check).to_be_checked()
        button(card, "编辑版本").click()
        form.get_by_label("个人简介").fill("补充了新的、已核实的内容")
        button(form, "保存简历版本").click()
        expect(stale_detail.get_by_text("所选简历已在别处更新或移除，请重新核对。", exact=True)).to_be_visible()
        expect(stale_check).not_to_be_checked()
        expect(stale_check).to_be_disabled()
        button(stale_detail, "保存进度与准备").click()
        expect(stale_detail).to_have_count(0)
    finally:
        older_tab.close()
    assert state(page)["jobs"] == [dict(expected, prep=["confirmed"]), other]
    button(card, "编辑版本").click()
    button(form, "删除版本").click()
    button(form, "确认删除简历").click()
    assert state(page)["jobs"] == [dict(expected, resumeId="", prep=["confirmed"]), other]
    assert state(page)["manualActions"] == fixture["manualActions"]

    tab(page, "岗位雷达")
    detail, confirmed, tailored, reviewed = open_job()
    expect(confirmed).to_be_checked()
    expect(tailored).to_be_disabled()
    expect(reviewed).to_be_disabled()
    for width in (390, 320):
        page.set_viewport_size({"width": width, "height": 900})
        assert_width(page)
    close(page)


def application_handoff(page, restore, backup, today, pictures):
    fixture = json.loads(backup)
    fixture.pop("manualActions")
    original = dict(fixture["jobs"][0], resumeId="handoff-a")
    first = {"id": "handoff-a", "name": "材料样本 A", "target": "数据工程", "summary": "第一份合成项目摘要",
             "skills": "SQL", "evidence": "仅用于 A 的测试证据"}
    second = dict(first, id="handoff-b", name="材料样本 B", summary="第二份合成项目摘要", evidence="核对三份合成报表")
    fixture["jobs"] = [original]
    fixture["resumes"] = [first, second]
    restore(json.dumps(fixture, ensure_ascii=False).encode())
    tab(page, "岗位雷达")
    button(page, original["title"]).click()
    detail = dialog(page)
    selection = detail.get_by_label("关联简历版本")
    pick(selection, second["id"])
    unsaved_note = "只在当前窗口的草稿"
    detail.get_by_label("跟进备注").fill(unsaved_note)
    preview = button(detail, "预览所选简历")
    preview.click()
    expect(detail.get_by_role("heading", name="所选简历预览")).to_be_focused()
    visible_material = detail.locator(".ws-document:visible")
    expect(visible_material).to_have_count(1)
    expect(visible_material).to_contain_text(second["summary"])
    expect(visible_material).not_to_contain_text(first["summary"])
    with page.expect_download() as exported:
        button(detail, "下载文本").click()
    text = Path(exported.value.path()).read_text(encoding="utf-8")
    assert second["evidence"] in text and second["name"] in text and first["summary"] not in text and unsaved_note not in text
    page.emulate_media(media="print")
    try:
        sheet = page.locator(".ws-resume-print")
        expect(sheet).to_have_count(1)
        expect(sheet).to_be_visible()
        expect(sheet).to_contain_text(second["evidence"])
        assert page.pdf(prefer_css_page_size=True).startswith(b"%PDF-")
    finally:
        page.emulate_media(media="screen")
    if pictures:
        page.set_viewport_size({"width": 1280, "height": 900})
        detail.screenshot(path=pictures / "application-resume-preview.png", animations="disabled")
    button(detail, "返回投递准备").click()
    expect(preview).to_be_focused()
    expect_selected(selection, second["id"])
    expect(detail.get_by_label("跟进备注")).to_have_value(unsaved_note)
    expect(page.locator(".ws-resume-print")).to_have_count(0)
    assert state(page) == fixture
    advice = detail.get_by_role("link", name="按这个岗位调整简历")
    expect(advice).to_have_attribute("href", f"/run-preview#job-advice?job={original['id']}")
    expect(advice).to_have_attribute("target", "_blank")
    expect(advice).to_have_attribute("rel", "noopener noreferrer")
    expect(detail.get_by_role("link", name="准备投递附件")).to_have_count(0)

    handoff = detail.get_by_role("region", name="回到工作台：登记原渠道结果")
    launch = button(detail, "前往原渠道")
    launch.click()
    expect(detail.get_by_text(f"本次在工作台选择「{second['name']}」", exact=False)).to_be_visible()
    button(detail, "返回详情").click()
    expect(launch).to_be_focused()
    expect(handoff).to_have_count(0)
    assert state(page) == fixture
    launch.click()
    link = detail.get_by_role("link", name="确认打开原渠道")
    expect(link).to_have_attribute("rel", "noopener noreferrer")
    with page.context.expect_page() as opened:
        link.click()
    expect(opened.value.locator("body")).to_have_text("Synthetic manual destination")
    opened.value.close()
    expect(handoff.get_by_role("heading")).to_be_focused()
    expect(handoff.get_by_text("没有自动记录结果", exact=False)).to_be_visible()
    assert state(page) == fixture
    for width in (390, 320):
        page.set_viewport_size({"width": width, "height": 900})
        expect(button(handoff, "登记投递")).to_be_visible()
        assert_width(page)
    if pictures:
        handoff.screenshot(path=pictures / "application-return.png", animations="disabled")

    draft = detail.get_by_role("form", name="新增人工操作")
    kind = draft.get_by_label("操作类型")
    result = draft.get_by_label("操作结果")
    channel = draft.get_by_label("实际操作渠道")
    label = draft.get_by_label("当时使用的简历版本（可选）")
    button(handoff, "登记打招呼").click()
    expect_selected(kind, "greeting")
    expect_selected(result, "")
    expect(channel).to_be_focused()
    button(draft, "取消记录").click()
    assert state(page) == fixture

    def record_application(outcome):
        button(handoff, "登记投递").click()
        expect_selected(kind, "application")
        expect_selected(result, "")
        expect(label).to_have_value("")
        expect_selected(channel, "")
        pick(channel, "official")
        button(draft, "保存人工操作").click()
        expect(draft).to_be_visible()
        pick(result, outcome)
        button(draft, "填入本次所选版本").click()
        expect(label).to_have_value(second["name"])
        button(draft, "保存人工操作").click()

    record_application("review")
    expect(draft).to_have_count(0)
    pending = {"jobId": original["id"], "title": original["title"], "company": original["company"], "day": today,
               "channel": "official", "kind": "application", "result": "review", "resumeLabel": second["name"]}
    assert state(page) == dict(fixture, manualActions=[pending])
    record_application("confirmed")
    expect(draft).to_have_count(0)
    logged = dict(fixture, manualActions=[dict(pending, result="confirmed")])
    assert state(page) == logged
    record_application("failed")
    expect(detail.get_by_role("alert").get_by_text("这条操作已经确认发出", exact=False)).to_be_visible()
    assert state(page) == logged
    button(draft, "取消记录").click()
    button(handoff, "收起回站提示").click()
    expect(handoff).to_have_count(0)
    close(page)
    tab(page, "今天")
    totals = page.get_by_role("region", name="人工操作日报").locator("[aria-label='人工操作合计']")
    for label_text, count in [("本人确认打招呼", "0"), ("本人确认投递", "1"), ("未成功", "0"), ("待核实", "0")]:
        expect(totals.get_by_text(label_text, exact=True).locator("..").locator("dd")).to_have_text(count)


def packaged_navigation(browser, origin):
    page = browser.new_page()
    try:
        errors = []
        page.on("pageerror", lambda error: errors.append(str(error)))
        page.route(origin + "/api/local-access/session", lambda route: route.fulfill(json={"configured": True, "authorized": True}))
        page.route(origin + "/api/desktop/settings", lambda route: route.fulfill(json={
            "version": "2.6.0", "channel": "trial", "autoCheck": False, "updateStatus": "IDLE",
            "closeAction": "ASK", "trayAvailable": True, "releasesPage": "https://example.invalid/releases",
        }))
        page.goto(origin)
        expect(page.get_by_role("tab")).to_have_text(PORTABLE_TABS)
        modes = page.get_by_role("region", name="求职操作模式")
        expect(modes).to_contain_text("整理与跟进（手动）")
        expect(modes).not_to_contain_text("平台任务（自动化）")
        expect_navigation(page.get_by_role("navigation", name="应用导航", exact=True), PORTABLE_TABS, {})
        unsupported = page.locator(",".join(f'a[href^="{path}"]' for path in (
            "/boss", "/liepin", "/51job", "/zhilian", "/candidates", "/assistant", "/env-config"
        )))
        tab(page, "渠道与通知")
        expect(page.get_by_role("heading", name="渠道与通知", level=1, exact=True)).to_be_visible()
        expect(page.get_by_role("link", name="AI 与通知", exact=True)).to_have_attribute("href", "/ai-config?from=channels")
        expect(unsupported).to_have_count(0, timeout=3000)
        expect(page.get_by_text("抓岗和申请需另用全功能安装版", exact=False)).to_be_visible()
        button(page, "去岗位雷达").click()
        expect(button(page, "导入本机记录")).to_be_enabled()
        tab(page, "简历材料")
        expect(page.get_by_role("heading", name="简历材料", level=1, exact=True)).to_be_visible()
        expect(page.get_by_role("link", name="AI 与通知", exact=True)).to_have_attribute("href", "/ai-config?from=materials")
        expect(unsupported).to_have_count(0)
        button(page, "应用设置").click()
        tab(page, "关于")
        about = page.get_by_role("tabpanel", name="关于")
        for text in ("便携版", "v2.6.0", "%LOCALAPPDATA%\\GetJob", "手动安装", "当前浏览器"):
            expect(about).to_contain_text(text)
        page.set_viewport_size({"width": 320, "height": 844})
        assert_width(page)
        tab(page, "更新")
        expect(page.get_by_role("checkbox", name="自动检查并提醒")).not_to_be_checked()
        expect(page.get_by_role("button", name="检查更新")).to_be_enabled()
        assert not errors, errors
        assert state(page) is None
        print("✓ 便携版：五个工作台页签，保留 AI 与通知及历史导入，隐藏七个全功能版入口，零浏览器异常", flush=True)
    finally:
        page.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--chrome", help="Use an existing Chrome/Chromium executable (no install).")
    parser.add_argument("--screenshots", type=Path, help="Save only screenshots of fictional records.")
    parser.add_argument("--desktop-export", type=Path, help="Check the desktop-only export instead of the ordinary workspace suite.")
    args = parser.parse_args()
    directory = args.desktop_export if args.desktop_export is not None else EXPORT
    if not (directory / "index.html").is_file():
        parser.error(f"Build the frontend export first: {directory}")
    if args.screenshots:
        args.screenshots.mkdir(parents=True, exist_ok=True)
    server = ThreadingHTTPServer(("127.0.0.1", 0), partial(StaticExport, directory=directory))
    worker = Thread(target=server.serve_forever, daemon=True)
    worker.start()
    try:
        with sync_playwright() as p:
            launch = {"executable_path": args.chrome} if args.chrome else {"channel": "chrome"}
            browser = p.chromium.launch(**launch, args=["--disable-background-networking"])
            origin = "http://127.0.0.1:" + str(server.server_port)
            if args.desktop_export is not None:
                packaged_navigation(browser, origin)
                service_settings(browser, origin, portable=True)
                notify_save(browser, origin, portable=True)
                browser.close()
                return
            workspace_journey(browser, origin, args.screenshots)
            desktop(browser, origin, args.screenshots)
            mobile(browser, origin, args.screenshots)
            legacy_routes(browser, origin)
            delivery_analysis(browser, origin, args.screenshots)
            environment_save(browser, origin)
            authorization(browser, origin, args.screenshots)
            service_settings(browser, origin, pictures=args.screenshots)
            settings_recovery(browser, origin)
            settings_shortcuts(browser, origin)
            notify_save(browser, origin)
            resume_import(browser, origin, args.screenshots)
            manual_actions(browser, origin, args.screenshots)
            browser.close()
    finally:
        server.shutdown()
        server.server_close()
        worker.join()


if __name__ == "__main__":
    main()
