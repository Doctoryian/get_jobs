"""Exercise the exported candidate pool against local, fictional records only."""

import csv
import runpy
from functools import partial
from http.server import ThreadingHTTPServer
from io import StringIO
from pathlib import Path
from threading import Thread
from urllib.parse import parse_qs, urlsplit

from playwright.sync_api import expect, sync_playwright


def download(page, label):
    with page.expect_download() as pending:
        page.get_by_role("button", name=f"导出本页 {label}", exact=True).click()
    return pending.value.path().read_text(encoding="utf-8-sig")


def exported_row(page):
    headers, row = csv.reader(StringIO(download(page, "CSV")))
    assert len(headers) == len(row) == 13
    return dict(zip(headers, row, strict=True))


def check_draft(page, helpers, writes):
    button = helpers["button"]
    page.set_viewport_size({"width": 390, "height": 844})
    button(page, "AI 诊断与话术").press("Enter")
    editor = page.get_by_label("编辑开场白")
    save = button(page, "保存话术")
    expect(editor).to_have_value("已保存原稿")
    too_long = "字" * 599 + "🌱"
    editor.fill(too_long)
    expect(editor).to_have_value(too_long)
    expect(editor).to_have_attribute("aria-invalid", "true")
    expect(save).to_be_disabled()
    expect(page.get_by_text("已超出 1 个字符", exact=False)).to_be_visible()
    helpers["assert_width"](page)
    assert not writes, "展开或输入超长内容不触发付费诊断或保存"
    exact = "字" * 598 + "🌱"
    editor.fill(exact)
    save.click()
    expect(page.get_by_text("保存失败，保留编辑", exact=True)).to_be_visible()
    expect(editor).to_have_value(exact)
    generate = button(page, "生成 AI 诊断")
    page.once("dialog", lambda prompt: prompt.dismiss())
    generate.click()
    assert writes == [("PUT", exact)]
    page.once("dialog", lambda prompt: prompt.accept())
    generate.click()
    expect(page.get_by_text("诊断失败，保留编辑", exact=True)).to_be_visible()
    expect(editor).to_have_value(exact)
    # Hold the refresh until after the write, when its candidate list is stale.
    page.evaluate("""() => {
        const read = window.fetch
        window.fetch = (...args) => {
            const response = read(...args)
            if (!String(args[0]).includes('/api/match/analytics?')) return response
            window.fetch = read
            return new Promise(resolve => { window.releaseStats = () => resolve(response) })
        }
    }""")
    with page.expect_response("**/api/match/candidates?*"):
        page.get_by_title("刷新", exact=True).click()
    save.click()
    expect(page.get_by_text("开场白已保存。已有操作记录中的草稿不会被改写。", exact=True)).to_be_visible()
    assert writes == [("PUT", exact), ("POST", None), ("PUT", exact)]
    with page.expect_response("**/api/match/candidates?*"):
        page.evaluate("() => window.releaseStats()")
    button(page, "收起诊断").click()
    button(page, "AI 诊断与话术").click()
    expect(editor).to_have_value(exact)
    page.once("dialog", lambda prompt: prompt.dismiss())
    generate.click()
    assert len(writes) == 3, "已有原稿时也必须确认替换"
    editor.fill("新编辑")
    page.route("**/api/match/candidates/401/greeting", lambda route: route.fulfill(
        json={"success": True, "data": {"id": 402, "greetingDraft": "别的岗位"}}), times=1)
    save.click()
    expect(page.get_by_role("alert").filter(has_text="未能确认保存结果")).to_be_visible()
    expect(editor).to_have_value("新编辑")
    page.route("**/api/match/candidates/401/greeting", lambda route: route.fulfill(
        status=400, json={"success": False, "message": {"reason": "格式不符"}}), times=1)
    with page.expect_response("**/api/match/candidates/401/greeting"):
        save.click()
    expect(page.get_by_role("alert").filter(has_text="未能确认保存结果")).to_be_visible()
    expect(editor).to_have_value("新编辑")
    for data in ({"id": 401, "greetingDraft": "仅返回开场白"},
                 {"id": 401, "greetingDraft": "新稿", "missingSkills": "\u200b", "interviewTips": "追问"},
                 {"id": 401, "greetingDraft": "新稿", "missingSkills": "差距", "interviewTips": "长" * 801}):
        page.route("**/api/match/candidates/401/insights", lambda route, _request, data=data: route.fulfill(
            json={"success": True, "data": data}), times=1)
        page.once("dialog", lambda prompt: prompt.accept())
        with page.expect_response("**/api/match/candidates/401/insights"):
            generate.click()
        expect(page.get_by_role("alert").filter(has_text="未收到完整诊断")).to_be_visible()
        expect(editor).to_have_value("新编辑")
    page.once("dialog", lambda prompt: prompt.accept())
    generate.click()
    expect(editor).to_have_value("新生成的开场白")
    expect(page.get_by_text("合成面试建议", exact=True)).to_be_visible()
    assert writes[-1] == ("POST", None)
    button(page, "收起诊断").click()
    page.set_viewport_size({"width": 1280, "height": 920})


def check_selected_drafts(page, helpers, origin):
    """Only synthetic requests reach these page-scoped handlers, never a platform worker."""
    rows = [{"id": i, "companyName": "合成企业", "jobName": name, "platform": "boss", "decision": "MATCH",
             "score": 90, "delivered": 0, "jobUrl": f"https://www.zhipin.com/job_detail/{i}.html",
             "greetingDraft": "数据库原稿"} for i, name in [(403, "产品运营"), (404, "软件测试")]]
    submissions, edits = [], []
    page.route("**/api/match/candidates?*", lambda route: route.fulfill(
        json={"success": True, "items": rows, "total": 2, "count": 2, "page": 1, "size": 25}))

    def save_draft(route):
        data = route.request.post_data_json
        edits.append(data)
        if len(edits) == 1:
            route.fulfill(status=400, json={"success": False, "message": "模拟保存失败"})
        elif data["expectedGreetingDraft"] != rows[0]["greetingDraft"]:
            route.fulfill(status=409, json={"success": False, "message": "开场白已在别处更新"})
        else:
            rows[0]["greetingDraft"] = data["greetingDraft"]
            route.fulfill(json={"success": True, "data": rows[0]})

    def submit(route):
        submissions.append(route.request.post_data_json)
        route.fulfill(status=409, json={"success": False, "message": "开场白已变化，请重新核对"})

    page.route("**/api/match/candidates/403/greeting", save_draft)
    page.route("**/api/match/deliver-selected", submit)
    page.goto(origin + "/candidates")
    button = helpers["button"]
    button(page, "AI 诊断与话术").first.click()
    editor = page.get_by_label("编辑开场白")
    save = button(page, "保存话术")
    deliver = button(page, "跨平台批量定向投递", False)
    select = page.locator('input[type="checkbox"].cursor-pointer')
    select.first.check()
    expect(deliver).to_be_enabled()
    rows[0]["greetingDraft"] = "勾选后在别处更新"
    with page.expect_response("**/api/match/candidates?*"):
        page.get_by_title("刷新", exact=True).click()
    expect(editor).to_have_value("勾选后在别处更新")
    expect(deliver).to_be_disabled()
    expect(page.get_by_role("status").filter(has_text="产品运营")).to_contain_text("重新勾选")
    button(page, "全选本页达标待投", False).click()
    expect(deliver).to_be_disabled()
    assert not submissions
    button(page, "取消勾选").click()
    select.first.check()
    expect(deliver).to_be_enabled()
    editor.fill("未保存内容")
    expect(deliver).to_be_disabled()
    expect(page.get_by_role("status").filter(has_text="产品运营")).to_contain_text("未保存")
    select.first.uncheck()
    select.last.check()
    expect(deliver).to_be_enabled()
    select.first.check()
    editor.fill("长" * 601)
    expect(save).to_be_disabled()
    expect(deliver).to_be_disabled()
    editor.fill("我的修订")
    save.click()
    expect(page.get_by_text("模拟保存失败")).to_be_visible()
    expect(deliver).to_be_disabled()
    rows[0]["greetingDraft"] = "另一窗口的新稿"
    save.click()
    expect(page.get_by_text("开场白已在别处更新", exact=True)).to_be_visible()
    expect(editor).to_have_value("我的修订")
    expect(deliver).to_be_disabled()
    expect(page.get_by_text("另一窗口的新稿", exact=True)).to_be_visible()
    assert all(data["expectedGreetingDraft"] == "勾选后在别处更新" for data in edits)
    page.once("dialog", lambda prompt: prompt.dismiss())
    button(page, "改用已保存稿").click()
    expect(editor).to_have_value("我的修订")
    page.once("dialog", lambda prompt: prompt.accept())
    button(page, "改用已保存稿").click()
    expect(editor).to_have_value("另一窗口的新稿")
    expect(deliver).to_be_enabled()
    editor.fill("最终确认稿")
    page.evaluate("""() => {
        const read = window.fetch
        window.fetch = (...args) => {
            const response = read(...args)
            if (!String(args[0]).endsWith('/403/greeting')) return response
            window.fetch = read
            return new Promise(resolve => { window.finishSave = () => resolve(response) })
        }
    }""")
    with page.expect_response("**/403/greeting"):
        save.click()
    expect(deliver).to_be_disabled()
    assert not submissions
    page.evaluate("() => window.finishSave()")
    expect(deliver).to_be_enabled()
    assert edits[-1]["expectedGreetingDraft"] == "另一窗口的新稿"
    with page.expect_response("**/api/match/deliver-selected"):
        deliver.click()
    assert len(submissions) == 1 and sorted(submissions[0]["candidateIds"]) == [403, 404]
    assert submissions[0]["expectedGreetings"] == {"403": "最终确认稿", "404": "数据库原稿"}
    expect(page.get_by_text("开场白已变化，请重新核对", exact=True)).to_be_visible()
    expect(deliver).to_be_disabled()
    page.set_viewport_size({"width": 390, "height": 844})
    helpers["assert_width"](page)


def check_rejected_siblings(page, helpers, recorded):
    button, tab, dialog = helpers["button"], helpers["tab"], helpers["dialog"]
    base = dict(recorded["jobs"][0], url="")
    del base["deliveryTrace"]
    rejected = dict(base, id="declined", stage="rejected", title="高级数据分析师")
    pending = dict(base, id="pending", title="数据分析工程师")
    untouched = dict(base, id="untouched", title="数据分析专员")
    action = dict(recorded["manualActions"][0], jobId=pending["id"], title=pending["title"], result="review")
    fixture = dict(recorded, jobs=[rejected, pending, untouched, *recorded["jobs"]],
                   manualActions=[*recorded["manualActions"], action])
    page.evaluate("([key, data]) => localStorage.setItem(key, JSON.stringify(data))", [helpers["KEY"], fixture])
    page.reload()
    tab(page, "今天")
    rows = page.get_by_role("list", name="今日必跟进岗位列表").get_by_role("listitem")
    expect(rows).to_have_count(1)
    expect(rows).to_contain_text("数据分析师")
    expect(page.get_by_text("今日必跟进已全部清零")).to_have_count(0)
    button(page, "使用说明").click()
    tab(dialog(page), "3. 去投递")
    expect(dialog(page).get_by_text("保存候选总池的开场白", exact=True)).to_be_visible()
    tab(dialog(page), "4. 做跟进")
    expect(dialog(page).get_by_text("只归档没有有效操作", exact=False)).to_be_visible()
    helpers["close"](page)
    tab(page, "岗位雷达")
    page.get_by_role("searchbox", name="搜索岗位、公司或技能").fill("数据分析")
    button(page, "筛选").click()
    filters = page.get_by_role("group", name="当前生效筛选")
    button(filters, "清除筛选：关键词").press("Enter")
    expect(filters).to_have_count(0)
    expect(page.get_by_text("同司同类已被拒 · 建议跳过", exact=True)).to_have_count(1)
    expect(page.get_by_text("同司其他岗位已被拒 · 保留跟进", exact=True)).to_have_count(2)
    button(page, pending["title"]).click()
    expect(button(dialog(page), "归档并跳过")).to_have_count(0)
    helpers["close"](page)
    button(page, untouched["title"]).click()
    follow_up = dialog(page).get_by_label("下一次跟进")
    follow_up.fill("2030-01-02")
    button(dialog(page), "归档并跳过").click()
    expect(dialog(page).get_by_text("请先保存进度与准备", exact=False)).to_be_visible()
    expect(follow_up).to_have_value("2030-01-02")
    assert helpers["state"](page)["jobs"] == fixture["jobs"]
    helpers["close"](page)
    button(page, rejected["title"]).click()
    button(dialog(page), "一键跳过同司同类 (1)").press("Enter")
    expect(button(dialog(page), "一键跳过同司同类", exact=False)).to_have_count(0)
    helpers["close"](page)
    after = helpers["state"](page)
    assert [row["id"] for row in after["jobs"] if row["stage"] == "closed"] == ["untouched"]
    assert after["manualActions"] == fixture["manualActions"] and after["jobs"][-1] == recorded["jobs"][0]
    tab(page, "今天")
    expect(rows).to_have_count(1)
    expect(button(page, "去核实：数据分析工程师", exact=False)).to_be_visible()
    tab(page, "求职进度")
    expect(page.get_by_role("region", name="已投未安排跟进").get_by_role("listitem")).to_have_count(1)
    helpers["assert_width"](page)


def check_platform_status(page, helpers, origin):
    """Focus and polling update delivery state without reloading unsaved settings."""
    button = helpers["button"]
    options = {key: [] for key in ("city", "experience", "degree", "salary", "jobType", "scale", "stage")}
    options["industry"] = [{"id": 1, "code": "1", "name": "合成行业"}]
    page.clock.install()
    page.add_init_script("""window.EventSource = class extends EventTarget {
        constructor() {
            super()
            const data = JSON.stringify({bossLoggedIn:true, liepinLoggedIn:true, zhilianLoggedIn:true})
            queueMicrotask(() => this.dispatchEvent(new MessageEvent('connected', {data})))
        }
        close() {}
    }""")

    def reply(route):
        if route.request.method != "GET":
            return route.fallback()
        path = urlsplit(route.request.url).path
        if path == f"/api/{platform}/config":
            reads.append("config")
            route.fulfill(json={"config": {"keywords": '["数据","报表"]'}, "options": options})
        elif path == f"/api/{platform}/status":
            reads.append("status")
            if reads.count("status") == 3:
                route.fulfill(status=503, json={"success": False})
            else:
                route.fulfill(json={"isRunning": reads.count("status") == 2})
        else:
            route.fallback()

    page.route(origin + "/api/**", reply)
    for platform in ("boss", "liepin", "zhilian"):
        reads = []
        page.goto(f"{origin}/{platform}")
        keywords = page.get_by_placeholder("如：Java, 后端, Spring") if platform == "zhilian" else page.locator("#keywords")
        expect(keywords).to_have_value("数据, 报表")
        expect(button(page, "开始投递")).to_be_visible()
        keywords.fill("未保存的筛选")
        page.evaluate("window.dispatchEvent(new Event('focus'))")
        expect(button(page, "停止投递")).to_be_visible()
        with page.expect_response(f"{origin}/api/{platform}/status") as failed:
            page.clock.fast_forward(4100)
        assert failed.value.status == 503
        expect(button(page, "停止投递")).to_be_visible()
        page.clock.fast_forward(4100)
        expect(button(page, "开始投递")).to_be_visible()
        page.clock.fast_forward(8100)
        expect(keywords).to_have_value("未保存的筛选")
        assert reads.count("config") == 1 and reads.count("status") == 4, (platform, reads)
        if platform == "boss":
            button(page, "选择公司行业").press("Enter")
            option = page.get_by_role("button", name="合成行业", pressed=False)
            expect(option).to_be_focused()
            page.keyboard.press("Space")
            expect(page.get_by_role("button", name="合成行业", pressed=True)).to_be_visible()
            page.keyboard.press("Escape")
            expect(page.get_by_role("button", name="合成行业", pressed=True)).to_have_count(0)
            trigger = button(page, "合成行业")
            expect(trigger).to_be_focused()
            expect(trigger).to_have_attribute("aria-expanded", "false")


def main():
    helpers = runpy.run_path(str(Path(__file__).with_name("workspace-browser.py")))
    handler = partial(helpers["StaticExport"], directory=helpers["EXPORT"])
    server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
    thread = Thread(target=server.serve_forever, daemon=True)
    thread.start()
    origin = f"http://127.0.0.1:{server.server_port}"
    blocked = []
    searches = []
    writes = []
    trace = {
        "day": "2026-12-01", "kind": "APPLICATION_CLICK", "resumeLabel": "数据版",
        "resumeVersionId": "v1", "greetingDraft": "当时的草稿", "jdSummary": "当时的招聘要求",
        "jdSource": "CARD",
    }
    job = {
        "id": 401, "companyName": "示例公司", "jobName": "数据分析师", "platform": "51job",
        "benefitTags": "双休,五险一金", "decision": "MATCH", "score": 86, "delivered": 1,
        "jdSource": "CARD", "jdSummary": "最新要求", "deliveryTrace": trace, "resumeLabel": "后改版",
        "jobUrl": "https://jobs.51job.com/shanghai/401.html", "greetingDraft": "已保存原稿",
    }

    def route_request(route):
        url = route.request.url
        parts = urlsplit(url)
        if url == origin + "/api/match/candidates/401/greeting" and route.request.method == "PUT":
            draft = route.request.post_data_json["greetingDraft"]
            writes.append(("PUT", draft))
            if len(writes) == 1:
                route.fulfill(status=400, json={"success": False, "message": "保存失败，保留编辑"})
            else:
                job["greetingDraft"] = draft
                route.fulfill(json={"success": True, "data": job})
        elif url == origin + "/api/match/candidates/401/insights" and route.request.method == "POST":
            writes.append(("POST", None))
            if writes.count(("POST", None)) == 1:
                route.fulfill(status=400, json={"success": False, "message": "诊断失败，保留编辑"})
            else:
                job.update(greetingDraft="新生成的开场白", missingSkills="合成差距", interviewTips="合成面试建议")
                route.fulfill(json={"success": True, "data": job})
        elif not url.startswith(origin + "/") or route.request.method != "GET":
            blocked.append((route.request.method, parts.path))
            route.abort()
        elif parts.path == "/api/local-access/session":
            route.fulfill(json={"configured": True, "authorized": True})
        elif parts.path == "/api/match/candidates":
            query = parse_qs(parts.query)
            searches.append(query)
            filtered = "onlyDoubleRest" in query
            page_num = int(query.get("page", ["1"])[0])
            row = job
            if page_num > 1 or query.get("candidateId") == ["402"]:
                row = dict(job, id=402, jobName="产品分析师", score=0, decision="SCORE_FAILED",
                           delivered=0, deliveryTrace=None, companyName='  =示例,"公司"',
                           matchedEvidence="示例\r新一行 | ![图片](https://example.invalid/a) <b>文字</b>",
                           jobUrl="https://jobs.51job.com/shanghai/402.html?from=a|b(c)")
            route.fulfill(json={"success": True, "items": [row], "count": 1, "page": page_num,
                                "size": 25, "total": 1 if filtered else 26})
        elif parts.path.startswith("/api/"):
            route.fulfill(json={"success": True})
        else:
            route.continue_()

    try:
        with sync_playwright() as pw:
            browser = pw.chromium.launch(channel="chrome", args=["--disable-background-networking"])
            context = browser.new_context(service_workers="block")
            context.route("**/*", route_request)
            page = context.new_page()
            errors = []
            page.on("pageerror", lambda error: errors.append(str(error)))
            page.goto(origin + "/assistant?candidateId=402")
            expect(page.get_by_placeholder("如：后端 / AI 应用开发工程师")).to_have_value("产品分析师")
            expect(page.get_by_label("快速带入候选总池岗位")).to_have_value("402")
            searches.clear()
            page.goto(origin + "/candidates")
            page.locator("summary").filter(has_text="建议核实原文").click()
            details = page.locator("details").filter(has_text="匹配简历：数据版")
            assert details.inner_text().count(trace["day"]) == 1, "同一条操作只显示一次日期"
            row = exported_row(page)
            assert row["命中简历"] == "数据版" and "待核实" in row["状态"]
            assert "已点击申请 · 待核实" in download(page, "MD")
            check_draft(page, helpers, writes)
            page.get_by_role("button", name="转入进度", exact=True).click()
            state = helpers["state"](page)
            saved = state["jobs"][0]
            assert not saved["skills"], "福利不能写入技能"
            assert saved["deliveryTrace"] == trace
            assert not saved["appliedOn"] and saved["stage"] != "applied"
            assert not state.get("manualActions"), "点击申请不是本人确认"
            page.get_by_role("button", name="下一页", exact=True).click()
            expect(page.get_by_text("评分失败", exact=True).first).to_be_visible()
            expect(page.get_by_text("0 分", exact=True)).to_have_count(0)
            row = exported_row(page)
            assert row["状态"] == "评分失败" and row["分数"] == "未评分" and row["命中简历"] == "后改版"
            assert row["公司"] == "'  =示例,\"公司\"" and "\n" not in row["匹配亮点"]
            markdown = download(page, "MD")
            assert "第 2 页" in markdown and "高分" not in markdown and "数据分析师" not in markdown
            assert "未评分" in markdown and "评分失败" in markdown and "产品分析师" in markdown
            assert "![图片]" not in markdown and "<b>" not in markdown and "a%7Cb" in markdown
            table = [line for line in markdown.splitlines() if line.startswith("|")]
            assert len(table) == 3 and all(line.count("|") == 10 for line in table)
            page.get_by_label("仅看双休").check()
            expect(page.get_by_role("button", name="转入进度", exact=True)).to_be_visible()
            expect(page.get_by_role("button", name="下一页", exact=True)).to_be_disabled()
            assert searches[-1]["onlyDoubleRest"] == ["true"] and searches[-1]["page"] == ["1"]
            page.get_by_role("button", name="转入进度", exact=True).click()
            assert len(helpers["state"](page)["jobs"]) == 1
            helpers["assert_width"](page)
            page.set_viewport_size({"width": 390, "height": 844})
            helpers["assert_width"](page)
            link = page.get_by_role("link", name="查看进度", exact=True)
            expect(link).to_have_attribute("href", "/#radar?job=candidate-51job-401")
            link.click()
            page.locator("summary").filter(has_text="查看当时的材料").click()
            expect(page.get_by_text("当时匹配的简历：数据版", exact=True)).to_be_visible()
            expect(page.get_by_text("沟通草稿：当时的草稿", exact=True)).to_be_visible()
            expect(page.get_by_text("当时的招聘要求", exact=True)).to_be_visible()
            helpers["assert_width"](page)
            page.set_viewport_size({"width": 1280, "height": 920})
            log = helpers["dialog"](page).get_by_role("region", name="人工操作留痕")
            helpers["button"](log, "记录实际操作").click()
            helpers["pick"](log.get_by_label("操作类型"), "application")
            helpers["pick"](log.get_by_label("操作结果"), "confirmed")
            log.get_by_label("当时使用的简历版本（可选）").fill("用户核实的材料")
            helpers["button"](log, "保存人工操作").click()
            expect(log.get_by_text("已保存人工操作记录。求职进度未改变。")).to_be_visible()
            recorded = helpers["state"](page)
            assert recorded["jobs"] == state["jobs"]
            assert len(recorded["manualActions"]) == 1
            assert recorded["manualActions"][0]["channel"] == "51job"
            helpers["close"](page)
            helpers["tab"](page, "今天")
            totals = page.locator("[aria-label='人工操作合计']")
            confirmed = totals.get_by_text("本人确认投递", exact=True).locator("..").locator("dd")
            expect(confirmed).to_have_text("1")
            check_rejected_siblings(page, helpers, recorded)
            checks = context.new_page()
            checks.on("pageerror", lambda error: errors.append(str(error)))
            check_selected_drafts(checks, helpers, origin)
            checks.close()
            check_platform_status(page, helpers, origin)
            assert not blocked and not errors, (blocked, errors)
            browser.close()
    finally:
        server.shutdown()
        server.server_close()
        thread.join()
    print("Candidate pool: drafts, traces, skills, pagination, exports, filters, widths, daily total and sibling follow-up passed")
    print("Platform settings: focus, retry, poll cleanup, unsaved filters and BOSS keyboard selection passed")


if __name__ == "__main__":
    main()
