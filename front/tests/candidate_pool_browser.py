"""Exercise the exported candidate pool against local, fictional records only."""

import argparse
import csv
import runpy
from functools import partial
from http.server import ThreadingHTTPServer
from io import StringIO
from pathlib import Path
from threading import Thread
from urllib.parse import parse_qs, quote, urlsplit

from playwright.sync_api import expect, sync_playwright


def rule_action(platform):
    return "按规则重新找岗并" + ("发起沟通" if platform in ("boss", "liepin") else "申请职位")


def confirm_account(dialog, button):
    start = button(dialog, "确认启动", False)
    expect(start).to_be_disabled()
    account = dialog.get_by_role("checkbox", name="我已核对所选平台", exact=False)
    expect(account).not_to_be_checked()
    account.check()
    expect(start).to_be_enabled()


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


def check_copilot(page, helpers, origin):
    """Synthetic partial answers, late responses and a failed score never leak into another question."""
    button = helpers["button"]
    questions = [{"id": i, "category": "演练", "question": q, "intent": "", "keyPoints": []}
                 for i, q in enumerate(["如何验证结果？", "如何定义任务？"], 1)]
    replies = [{"style": s, "tag": "", "tip": "", "content": s + "的合成回复"} for s in ["简洁", "详细"]]
    evaluations = []

    def copilot(route):
        assert route.request.method == "POST"
        path = urlsplit(route.request.url).path
        if path.endswith("/hr-reply"):
            data = {"replies": replies}
        elif path.endswith("/questions"):
            data = {"questions": questions}
        else:
            assert path.endswith("/evaluate")
            evaluations.append(route.request.post_data_json)
            data = {"score": 83, "level": "本题点评", "strengths": [], "weaknesses": [],
                    "starCheck": {"task": True}, "improvedAnswer": "只属于第一题"}
            if len(evaluations) == 3:
                data.pop("score")
        route.fulfill(json={"success": True, "data": data})

    page.route(origin + "/api/copilot/**", copilot)
    button(page, "HR 高情商回复器", False).click()
    hr = page.get_by_label("HR / 面试官发来的原话")
    hr.fill("哪天能面试？")
    button(page, "一键起草", False).click()
    expect(button(page, "复制该版本")).to_have_count(2)
    expect(page.get_by_text("已起草 2 条回复", exact=False)).to_be_visible()
    hr.fill("这是一条新消息")
    expect(button(page, "复制该版本")).to_have_count(0)
    button(page, "AI 模拟面试官", False).click()
    button(page, "针对性面试题", False).click()
    answer = page.get_by_placeholder("按 STAR 结构", exact=False)
    score = button(page, "提交回答并 STAR 评分")
    answer.fill("第一题的回答")
    page.evaluate("""() => {
        const read = window.fetch
        window.fetch = (...args) => {
            const response = read(...args)
            if (!String(args[0]).endsWith('/evaluate')) return response
            window.fetch = read
            return new Promise(resolve => { window.finishScore = () => resolve(response) })
        }
    }""")
    with page.expect_response("**/mock-interview/evaluate"):
        score.click()
    button(page, "如何定义任务？", False).click()
    expect(answer).to_have_value("")
    answer.fill("第二题的回答")
    page.evaluate("() => window.finishScore()")
    expect(score).to_be_enabled()
    expect(page.get_by_text("只属于第一题")).to_have_count(0)
    button(page, "如何验证结果？", False).click()
    expect(answer).to_have_value("第一题的回答")
    score.click()
    expect(page.get_by_text("83 分 · 本题点评")).to_be_visible()
    expect(page.get_by_text("未评价", exact=False)).to_have_count(3)
    answer.fill("这次已修改回答")
    expect(page.get_by_text("只属于第一题")).to_have_count(0)
    score.click()
    expect(page.get_by_text("点评回答失败", exact=False)).to_be_visible()
    expect(page.get_by_text("只属于第一题")).to_have_count(0)
    expect(answer).to_have_value("这次已修改回答")
    assert all(ev["question"] == questions[0]["question"] for ev in evaluations)
    button(page, "如何定义任务？", False).click()
    expect(answer).to_have_value("第二题的回答")
    page.get_by_label("目标公司", exact=True).fill("另一家合成公司")
    expect(answer).to_have_count(0)
    page.unroute(origin + "/api/copilot/**", copilot)


def check_selected_drafts(page, helpers, origin):
    """Only synthetic requests reach these page-scoped handlers, never a platform worker."""
    rows = [{"id": i, "companyName": "合成企业", "jobName": name, "platform": "boss", "decision": "MATCH",
             "score": 90, "delivered": 0, "jobUrl": f"https://www.zhipin.com/job_detail/{i}.html",
             "greetingDraft": "数据库原稿", "deliveryReview": {"revision": "a" * 64, "message": "数据库原稿"}}
            for i, name in [(403, "产品运营"), (404, "软件测试")]]
    submissions, edits = [], []
    page.route("**/api/match/candidates?*", lambda route: route.fulfill(
        json={"success": True, "items": rows, "total": 2, "count": 2, "page": 1, "size": 25, "minScore": 80}))

    def save_draft(route):
        data = route.request.post_data_json
        edits.append(data)
        if len(edits) == 1:
            route.fulfill(status=400, json={"success": False, "message": "模拟保存失败"})
        elif data["expectedGreetingDraft"] != rows[0]["greetingDraft"]:
            route.fulfill(status=409, json={"success": False, "message": "开场白已在别处更新"})
        else:
            rows[0]["greetingDraft"] = data["greetingDraft"]
            rows[0]["deliveryReview"].update(message=data["greetingDraft"], revision="c" * 64)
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
    deliver = button(page, "核对已选岗位", False)
    select = page.locator('input[type="checkbox"].cursor-pointer')
    select.first.check()
    expect(deliver).to_be_enabled()
    rows[0]["greetingDraft"] = "勾选后在别处更新"
    rows[0]["deliveryReview"].update(message=rows[0]["greetingDraft"], revision="b" * 64)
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
    rows[0]["deliveryReview"].update(message=rows[0]["greetingDraft"], revision="d" * 64)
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
    deliver.click()
    review = page.get_by_role("dialog", name="核对定向操作")
    expect(review).to_contain_text("最终确认稿")
    expect(review).to_contain_text("数据库原稿")
    expect(review).to_contain_text("不发送图片")
    page.keyboard.press("Escape")
    expect(review).to_have_count(0)
    assert not submissions
    page.set_viewport_size({"width": 390, "height": 844})
    deliver.press("Enter")
    expect(review).to_be_visible()
    helpers["assert_width"](page)
    confirm_account(review, button)
    with page.expect_response("**/api/match/deliver-selected"):
        button(review, "确认启动", False).click()
    assert submissions[0]["sameAccount"] is True
    assert submissions[0]["expectedReviews"] == {"403": "c" * 64, "404": "a" * 64}
    assert len(submissions) == 1 and sorted(submissions[0]["candidateIds"]) == [403, 404]
    assert submissions[0]["expectedGreetings"] == {"403": "最终确认稿", "404": "数据库原稿"}
    expect(page.get_by_text("开场白已变化，请重新核对", exact=True)).to_be_visible()
    expect(deliver).to_be_disabled()
    page.set_viewport_size({"width": 390, "height": 844})
    helpers["assert_width"](page)


def check_late_pool_refresh(page, helpers, origin):
    """An old form may complete after the user has already changed platform."""
    button = helpers["button"]
    boss = {"id": 481, "companyName": "旧筛选", "jobName": "原平台岗位", "platform": "boss", "greetingDraft": "",
            "deliveryReview": {"revision": "a" * 64, "message": "合成开场白"}, "score": 91, "delivered": 0,
            "jobUrl": "https://www.zhipin.com/job_detail/481.html", "decision": "MATCH"}
    current = dict(boss, id=482, companyName="新筛选", jobName="当前平台岗位", platform="liepin",
                   jobUrl="https://www.liepin.com/job/482.shtml")
    care = {"revision": 1, "conditions": {}, "answers": {}, "stale": False, "archived": False,
            "matched": 0, "requested": 0, "commuteMinutes": None}

    def candidates(route):
        scope = parse_qs(urlsplit(route.request.url).query)["platform"][0]
        assert route.request.method == "GET" and scope in ("boss", "liepin")
        item = boss if scope == "boss" else current
        route.fulfill(json={"success": True, "items": [dict(item, care=care)], "total": 1, "minScore": 70, "page": 1})

    def save(route):
        assert route.request.method in ("PUT", "POST")
        if scenario == "conflict":
            return route.fulfill(status=409, json={"success": False, "message": "原稿已更新"})
        updated = dict(boss, care=care, greetingDraft="修改后", missingSkills="合成建议", interviewTips="合成追问")
        return route.fulfill(json={"success": True, "data": updated})

    page.route(origin + "/api/match/candidates?*", candidates)
    page.route(origin + "/api/match/candidates/481/*", save)
    for scenario in ("save", "conflict", "insights"):
        page.goto(origin + "/candidates?platform=boss")
        button(page, "AI 诊断与话术").click()
        path = "/481/insights" if scenario == "insights" else "/481/greeting"
        page.evaluate("""path => {
            const read = window.fetch
            window.fetch = (...args) => {
                const response = read(...args)
                if (!String(args[0]).endsWith(path)) return response
                window.fetch = read
                return new Promise(resolve => { window.releaseSave = () => resolve(response) })
            }
        }""", path)
        with page.expect_response("**" + path):
            if scenario == "insights":
                button(page, "生成 AI 诊断").click()
            else:
                page.get_by_label("编辑开场白").fill("修改后")
                button(page, "保存话术").click()
        button(page, "猎聘").click()
        expect(page.get_by_label("选择 新筛选 · 当前平台岗位")).to_be_visible()
        with page.expect_response("**/api/match/candidates?*") as refreshed:
            page.evaluate("() => window.releaseSave()")
        query = parse_qs(urlsplit(refreshed.value.url).query)
        assert query["platform"] == ["liepin"], (scenario, query)
        expect(button(page, "猎聘")).to_have_attribute("aria-pressed", "true")
        expect(page.get_by_label("选择 旧筛选 · 原平台岗位")).to_have_count(0)
        assert exported_row(page)["岗位"] == "当前平台岗位"
    print("Late replies: success, conflict and diagnosis reread and export only the current filter")


def check_current_policy(page, helpers, origin, pictures):
    """A crossed-out row cannot re-enter via all rows, select-all, or a dialog left open."""
    button = helpers["button"]
    policy = {"minScore": 80}
    submissions = []
    rows = [{"id": i, "platform": "liepin", "companyName": "本地样本", "jobName": f"岗位 {i}",
             "score": score, "decision": "MATCH", "delivered": 0, "resumeLabel": "分析版",
             "jobUrl": f"https://www.liepin.com/job/{i}.shtml", "greetingDraft": "不应在原站自动发送",
             "deliveryReview": {"revision": rev * 64}} for i, score, rev in [(411, 82, "a"), (412, 75, "b"), (413, 90, "c")]]

    def candidates(route):
        query = parse_qs(urlsplit(route.request.url).query)
        assert query.get("review") == ["true"] and "minScore" not in query
        items = [r for r in rows if r["score"] >= policy["minScore"]] if query.get("decision") == ["PENDING"] else rows
        route.fulfill(json={"success": True, "items": items, "total": len(items), "count": len(items),
                            "page": 1, "size": 25, **policy})

    def prefs(route):
        if route.request.method == "PUT":
            assert route.request.post_data_json == {"minScore": 85}
            policy.update(route.request.post_data_json)
        route.fulfill(json={"success": True, "data": {"versions": [], **policy}})

    def record(route):
        submissions.append(route.request.post_data_json)
        route.fulfill(status=409, json={"success": False, "message": "材料已变化，本批未启动"})

    page.route(origin + "/api/match/candidates?*", candidates)
    page.route(origin + "/api/match/profile", prefs)
    page.route(origin + "/api/liepin/deliver-selected", record)
    page.goto(origin + "/candidates")
    choose = page.get_by_role("checkbox", name="选择 本地样本", exact=False)
    expect(choose).to_have_count(2)
    expect(page.get_by_text("低于当前门槛", exact=True)).to_have_count(1)
    assert "低于当前门槛" in download(page, "MD")
    csv_rows = list(csv.DictReader(StringIO(download(page, "CSV"))))
    assert [row["状态"] for row in csv_rows] == ["AI达标", "低于当前门槛", "AI达标"]
    expect(page.locator(".app-page-header h1")).to_have_text("候选岗位")
    expect(button(page, "按规则重新找岗并沟通或申请")).to_have_accessible_description(
        "全平台按已保存条件重新找岗，不按列表筛选执行。只投指定岗位，请先勾选。")
    for theme in ("dark", "light"):
        button(page, "切换深色主题" if theme == "dark" else "切换浅色主题").click()
        expect(page.locator("html")).to_have_class(theme)
        for width, height in ((1440, 900), (390, 844), (320, 760)):
            page.set_viewport_size({"width": width, "height": height})
            helpers["assert_width"](page)
            expect(choose).to_have_count(2)
            if pictures:
                page.screenshot(path=pictures / f"candidates-{theme}-{width}.png", animations="disabled")
        page.set_viewport_size({"width": 1280, "height": 920})
    assert not submissions
    select_all = button(page, "全选本页达标待投", False)
    select_all.click()
    deliver = button(page, "核对已选岗位", False)
    expect(deliver).to_contain_text("(2)")
    page.locator("summary").filter(has_text="筛选策略与漏斗分析").click()
    # A focus refresh must not read the old policy while its replacement is pending.
    page.evaluate("""() => {
        const read = window.fetch
        window.policyReads = 0
        window.fetch = (url, options) => {
            if (String(url).includes('/match/candidates?')) window.policyReads++
            const result = read(url, options)
            if (!String(url).endsWith('/match/profile') || options?.method !== 'PUT') return result
            return new Promise(resolve => {
                window.finishPolicySave = () => { window.fetch = read; resolve(result) }
            })
        }
    }""")
    with page.expect_response(lambda r: r.url.endswith("/match/profile") and r.request.method == "PUT"):
        button(page, "+5").click()
    expect(deliver).to_be_disabled()
    page.evaluate("window.dispatchEvent(new Event('focus'))")
    assert page.evaluate("window.policyReads") == 0
    page.evaluate("window.finishPolicySave()")
    expect(select_all).to_contain_text("85分")
    expect(choose).to_have_count(1)
    expect(deliver).to_be_disabled()
    expect(select_all).to_be_disabled()
    expect(page.get_by_text("本批未启动，请取消勾选后重新核对", exact=False)).to_be_visible()
    button(page, "取消勾选").click()
    policy["minScore"] = None
    button(page, "刷新岗位和额度").click()
    expect(page.get_by_text("未能核实当前门槛", exact=False)).to_be_visible()
    expect(choose).to_have_count(0)
    expect(page.get_by_text("AI达标", exact=True)).to_have_count(0)
    assert "门槛待核实" in download(page, "MD")
    policy["minScore"] = 80
    page.add_init_script("""window.EventSource = class extends EventTarget {
        constructor() {
            super()
            const data = JSON.stringify({liepinLoggedIn:true})
            queueMicrotask(() => this.dispatchEvent(new MessageEvent('connected', {data})))
        }
        close() {}
    }""")
    page.route(origin + "/api/liepin/config", lambda route: route.fulfill(json={"config": {}, "options": {"city": []}}))
    page.route(origin + "/api/liepin/status", lambda route: route.fulfill(json={"isRunning": False}))
    page.goto(origin + "/liepin")
    button(page, "快速预览本平台候选", False).click()
    button(page, "全部记录").click()
    expect(page.get_by_text("低于当前门槛", exact=True)).to_have_count(1)
    expect(choose).to_have_count(2)
    button(page, "全选达标未投").click()
    start = button(page, "核对已选岗位", False)
    start.click()
    dialog = page.get_by_role("dialog", name="核对定向操作")
    expect(dialog).to_contain_text("评分参考：分析版")
    expect(dialog).to_contain_text("发起沟通")
    expect(dialog).to_contain_text("不发送本机简历或开场白")
    expect(dialog).not_to_contain_text("不应在原站自动发送")
    confirm_account(dialog, button)
    rows[0]["deliveryReview"]["revision"] = "d" * 64
    with page.expect_response("**/api/match/candidates?*"):
        page.evaluate("window.dispatchEvent(new Event('focus'))")
    expect(button(dialog, "确认启动", False)).to_be_disabled()
    button(dialog, "返回列表").click()
    expect(start).to_be_disabled()
    assert not submissions
    button(page, "取消勾选").click()
    choose.first.check()
    start.click()
    confirm_account(dialog, button)
    button(dialog, "确认启动", False).click()
    expect(page.get_by_text("材料已变化，本批未启动", exact=True)).to_be_visible()
    assert submissions == [{"candidateIds": [411], "sameAccount": True, "expectedGreetings": {"411": "不应在原站自动发送"},
                            "expectedReviews": {"411": "d" * 64}}]
    expect(start).to_be_disabled()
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
    expect(rows).to_have_count(2)
    expect(rows.filter(has_text="数据分析师")).to_contain_text("已投未设跟进")
    expect(rows.filter(has_text=pending["title"])).to_contain_text("结果待核实 · 1 项")
    expect(rows.filter(has_text=untouched["title"])).to_have_count(0)
    expect(rows.filter(has_text=rejected["title"])).to_have_count(0)
    expect(page.get_by_text("今日必跟进已全部清零")).to_have_count(0)
    button(page, "使用说明").click()
    tab(dialog(page), "3. 沟通与申请")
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
    expect(rows).to_have_count(2)
    expect(rows.filter(has_text=pending["title"])).to_contain_text("结果待核实 · 1 项")
    expect(rows.filter(has_text="数据分析师")).to_contain_text("已投未设跟进")
    expect(button(page, "去核实：数据分析工程师", exact=False)).to_be_visible()
    tab(page, "求职进度")
    expect(page.get_by_role("region", name="已投未安排跟进").get_by_role("listitem")).to_have_count(1)
    helpers["assert_width"](page)


def check_boss_review(page, helpers, origin):
    """The only network boundary here is a fake local API; never follow the company link."""
    button = helpers["button"]
    job = {"id": 405, "companyName": "合成 & 数据", "jobName": "数据工程师", "platform": "boss",
           "jobUrl": "https://www.zhipin.com/job_detail/open.html", "jdSummary": "开发 SQL 报表，要求相关经验",
           "jdSource": "DETAIL", "decision": "MATCH", "score": 95, "delivered": 0,
           "deliveryReview": {"revision": "b" * 64, "message": "合成问候"},
           "bossFacts": {"activity": "刚刚活跃", "observedAt": "2025-02-03T10:00:00", "closed": False}}
    closed = dict(job, id=406, decision="SKIP_CLOSED", jobName="已撤销的职位",
                  jobUrl="https://www.zhipin.com/job_detail/closed.html",
                  bossFacts={"closed": True, "blacklistReason": "本机公司名命中", "outsourcingReason": "岗位提到驻场"})
    quota = {"healthLevel": "caution", "healthLabel": "详情已满", "withinActiveHours": True,
             "todayDelivered": 2, "dailyLimit": 20, "remainingDeliveries": 8, "remainingCardClicks": 0,
             "cardRetryAt": page.evaluate("Date.now() + 120000")}
    calls = []
    page.route(origin + "/api/risk/status", lambda route: route.fulfill(json={"data": quota}))
    page.route(origin + "/api/match/profile", lambda route: route.fulfill(json={"data": {"minScore": 80}}))
    last = {"mode": "scan", "finishedAt": 1766894400000, "inspected": 8, "details": 4, "filtered": 7,
            "eligible": 1, "initiated": 0, "imageConfirmed": 0, "reasons": {"列表预过滤": 4}}
    page.route(origin + "/api/boss/status", lambda route: route.fulfill(json={"isRunning": False, "lastRun": last}))
    page.route(origin + "/api/match/candidates?*", lambda route: route.fulfill(
        json={"success": True, "items": [job, closed], "total": 2, "count": 2, "page": 1, "size": 25, "minScore": 80}))

    def jev(route):
        req = route.request
        step = req.url.rsplit("/", 1)[1]
        calls.append(step)
        if step == "status":
            assert req.method == "GET"
            return route.fulfill(json={"available": True})
        data = req.post_data_json
        state = {"title": job["jobName"], "jd": job["jdSummary"], "criteria": data["criteria"]}
        assert data["candidateId"] == job["id"]
        if step == "preview":
            assert set(data) == {"candidateId", "criteria"}
            return route.fulfill(json={"preview": state})
        assert step == "review" and data == {"candidateId": 405, "criteria": "希望做报表，熟悉 SQL",
                                             "preview": state, "confirmed": True}
        answers = {key: {"choice": choice, "confidence": 0.85} for key, choice in
                   {"duties": "strong", "skills": "partial", "employment": "risk", "clarity": "clear"}.items()}
        if job["score"] == 79:
            answers["employment"]["choice"] = "direct"
        route.fulfill(json={"answers": answers, "score": 80, "difference": 80 - job["score"], "verify": job["score"] != 79})

    page.route(origin + "/api/match/jev/*", jev)
    page.set_viewport_size({"width": 1440, "height": 920})
    page.goto(origin + "/candidates?platform=boss")
    for card_id in (405, 406):
        page.locator(f"#candidate-card-{card_id} summary").filter(has_text="展开依据").click()
    expect(page.get_by_text("HR 采集时：刚刚活跃")).to_be_visible()
    nav = page.get_by_role("navigation", name="应用导航", exact=True)
    expect(nav.locator("a[aria-current]")).to_have_count(1)
    expect(nav.locator("a[aria-current]")).to_have_attribute("href", "/candidates")
    expect(page.get_by_text("记录于 2025", exact=False)).to_be_visible()
    expect(page.get_by_text("本机规则：本机公司名命中 · 公司、岗位或 JD 线索：岗位提到驻场")).to_be_visible()
    expect(page.get_by_text("历史 95 分", exact=True)).to_be_visible()
    link = page.get_by_role("link", name="去企查查核实").first
    expect(link).to_have_attribute("href", "https://www.qcc.com/web/search?key=" + quote(job["companyName"]))
    expect(link).to_have_attribute("referrerpolicy", "no-referrer")
    expect(button(page, "转入进度").last).to_be_disabled()
    expect(page.get_by_role("checkbox", name="选择 合成", exact=False)).to_have_count(1)
    page.get_by_role("checkbox", name="选择 合成", exact=False).check()
    submit = button(page, "核对已选岗位", False)
    expect(submit).to_be_disabled()
    expect(button(page, "按规则重新找岗并发起沟通")).to_have_count(0)
    expect(page.get_by_text("本批未启动：详情额度已用完，预计", exact=False)).to_be_visible()
    helpers["assert_width"](page)
    quota.update(cardQuotaError="BOSS 详情额度记录异常，请先核实本机记录", cardRetryAt=0)
    button(page, "刷新岗位和额度").click()
    expect(page.get_by_text("本批未启动：BOSS 详情额度记录异常", exact=False)).to_be_visible()
    expect(submit).to_be_disabled()
    expect(button(page, "按规则重新找岗并发起沟通")).to_have_count(0)
    del quota["cardQuotaError"]
    quota.update(remainingCardClicks=3, cardRetryAt=None, remainingDeliveries=0, deliveryRetryAt=0,
                 healthLabel="操作待核实", healthSummary="上次操作结果待核实，请核实后解除暂停")
    button(page, "刷新岗位和额度").click()
    capacity = page.get_by_role("region", name="BOSS 可用额度")
    expect(capacity).to_contain_text("剩余 3 次")
    expect(capacity).not_to_contain_text("额度已用完")
    expect(capacity).to_contain_text("上次操作结果待核实")
    expect(submit).to_be_disabled()
    quota.update(activeAlert=True, healthLabel="需人工接管", healthSummary="BOSS直聘：平台提示次数限制")
    button(page, "刷新岗位和额度").click()
    expect(page.get_by_text("BOSS直聘：平台提示次数限制", exact=True)).to_be_visible()
    acknowledge_alert = button(page, "已处理平台提示，解除接管提醒")
    expect(acknowledge_alert).to_be_visible()
    expect(page.get_by_text("解除提醒不会自动续投", exact=False)).to_be_visible()
    expect(submit).to_be_disabled()
    page.route(origin + "/api/risk/ack-alert", lambda route: route.fulfill(json={
        "success": True, "cleared": True, "data": quota}), times=1)
    acknowledge_alert.click()
    expect(page.get_by_role("alert").filter(has_text="仍有接管提醒")).to_be_visible()
    expect(submit).to_be_disabled()
    quota.update(remainingDeliveries=8, activeAlert=False, healthLabel="可用", healthSummary="额度充足")
    button(page, "刷新岗位和额度").click()
    expect(submit).to_be_enabled()
    expect(button(page, "按规则重新找岗并发起沟通")).to_have_count(0)
    button(page, "查看已选与核对条件", False).click()
    expect(page.locator("#selection-actions")).to_be_focused()
    submit.click()
    review_dialog = page.get_by_role("dialog", name="核对定向操作")
    expect(review_dialog).to_contain_text("BOSS 沟通 1 · 最多占用 1 次共享额度")
    button(review_dialog, "返回列表").click()
    button(page, "取消勾选").click()
    prompts = []
    page.once("dialog", lambda dialog: (prompts.append(dialog.message), dialog.dismiss()))
    button(page, "按规则重新找岗并发起沟通").click()
    assert len(prompts) == 1 and "BOSS直聘" in prompts[0] and "不按下方筛选或勾选" in prompts[0]
    assert "重新找岗并发起沟通？" in prompts[0]
    page.get_by_role("checkbox", name="选择 合成", exact=False).check()
    expect(submit).to_be_enabled()
    page.route(origin + "/api/risk/status", lambda route: route.fulfill(status=503, json={}), times=1)
    button(page, "刷新岗位和额度").click()
    expect(page.get_by_text("暂时无法显示 BOSS 余量", exact=False)).to_be_visible()
    expect(page.get_by_text("上次 BOSS 任务 · 仅预览 · 未发送")).to_be_visible()
    expect(submit).to_be_enabled()
    button(page, "刷新岗位和额度").click()
    expect(page.get_by_role("region", name="BOSS 可用额度")).to_contain_text("剩余 3 次")
    assert not calls
    page.set_viewport_size({"width": 390, "height": 844})
    button(page, "Jev 独立复评").press("Enter")
    criteria = page.get_by_label("目标职责与已有技能")
    criteria.fill("希望做报表")
    button(page, "本机预览外发内容").click()
    review = button(page, "发送并复评一次")
    expect(review).to_be_disabled()
    jd = page.get_by_role("textbox", name="待发送的岗位描述")
    expect(jd).to_have_value(job["jdSummary"])
    expect(jd).not_to_be_editable()
    jd.focus()
    jd.press("Tab")
    consent = page.get_by_role("checkbox", name="已核对以上内容", exact=False)
    expect(consent).to_be_focused()
    consent.check()
    criteria.fill("希望做报表，熟悉 SQL")
    expect(review).to_have_count(0)
    button(page, "本机预览外发内容").click()
    expect(review).to_be_disabled()
    assert calls == ["status", "preview", "preview"]
    consent.check()
    review.press("Enter")
    expect(page.get_by_text("独立复评 80 分")).to_be_visible()
    expect(page.get_by_text("比原分低 15 分")).to_be_visible()
    expect(page.get_by_text("先核实劳动合同签约方", exact=False)).to_be_visible()
    page.get_by_text("查看这次判断的依据").click()
    expect(page.get_by_text("目标与技能：希望做报表，熟悉 SQL")).to_be_visible()
    expect(page.get_by_text("95 分", exact=True)).to_be_visible()
    expect(submit).to_be_enabled()
    helpers["assert_width"](page)
    assert calls == ["status", "preview", "preview", "review"]
    job.update(score=79, decision="SKIP_AI")
    page.goto(origin + "/candidates")
    page.locator("#candidate-card-405 summary").filter(has_text="展开依据").click()
    button(page, "Jev 独立复评").click()
    criteria.fill("希望做报表，熟悉 SQL")
    button(page, "本机预览外发内容").click()
    consent.check()
    review.click()
    expect(page.get_by_text("比原分高 1 分")).to_be_visible()
    expect(page.get_by_text("两次判断分处当前 80 分门槛两侧", exact=False)).to_be_visible()
    expect(page.get_by_text("建议人工核实", exact=True)).to_be_visible()
    expect(page.get_by_role("checkbox", name="选择 合成", exact=False)).to_have_count(0)
    assert calls == ["status", "preview", "preview", "review", "status", "preview", "review"]
    page.once("dialog", lambda dialog: (prompts.append(dialog.message), dialog.dismiss()))
    button(page, "按规则重新找岗并沟通或申请").click()
    assert len(prompts) == 2 and all(label in prompts[-1] for label in ("BOSS直聘", "猎聘", "前程无忧", "智联招聘"))
    assert "重新找岗并沟通或申请？" in prompts[-1]


def check_closure(page, helpers, recorded, origin):
    job = dict(recorded["jobs"][0], source="boss", url="https://www.zhipin.com/job_detail/fixture.html",
               stage="applied", followUp="2025-01-02", prep=["confirmed", "tailored"])
    action = dict(recorded["manualActions"][0], channel="boss")
    fixture = dict(recorded, jobs=[job], manualActions=[action])
    page.evaluate("([key, data]) => localStorage.setItem(key, JSON.stringify(data))", [helpers["KEY"], fixture])
    path = origin + "/api/match/boss-closed"
    response = {"success": True, "ids": ["fixture"]}
    page.route(path, lambda route: route.fulfill(json=response))
    with page.expect_response(path):
        page.goto(origin + "/")
    tab = helpers["tab"]
    page.set_viewport_size({"width": 1280, "height": 920})
    tab(page, "求职进度")
    closed = page.get_by_text("平台已关闭 · 暂停跟进", exact=True)
    expect(closed).to_be_visible()
    badge = page.get_by_role("navigation", name="应用导航", exact=True).locator("a[href='#today'] .app-nav-badge")
    expect(badge).to_have_count(0)
    assert helpers["state"](page) == fixture
    helpers["button"](page, "更新进度").click()
    info = helpers["dialog"](page)
    expect(info.get_by_label("原跟进日期（已暂停）")).to_have_value(job["followUp"])
    expect(info.locator("#jd-sec-prep")).to_have_count(0)
    helpers["button"](info, "核实原渠道状态").click()
    expect(info.get_by_text("仅核实岗位状态，不建议投递", exact=True)).to_be_visible()
    expect(info.get_by_text("核对渠道，然后自行投递", exact=True)).to_have_count(0)
    helpers["button"](info, "返回详情").click()
    info.get_by_label("跟进备注").fill("等待原面试反馈")
    helpers["button"](info, "保存进度与准备").click()
    expect(info).to_have_count(0)
    fixture["jobs"][0]["note"] = "等待原面试反馈"
    assert helpers["state"](page) == fixture, "只改闭岗备注不能改动准备清单和历史"
    tab(page, "今天")
    rows = page.get_by_role("list", name="今日必跟进岗位列表").get_by_role("listitem")
    expect(rows).to_have_count(0)
    page.route(path, lambda route: route.fulfill(status=503, json={}), times=1)
    page.evaluate("window.dispatchEvent(new Event('focus'))")
    expect(page.get_by_text("岗位状态未能刷新", exact=False)).to_be_visible()
    expect(rows).to_have_count(0)
    response["ids"] = []
    page.evaluate("window.dispatchEvent(new Event('focus'))")
    expect(rows).to_have_count(1)
    expect(badge).to_have_text("1")
    assert helpers["state"](page) == fixture, "平台状态是只读投影，不能改写求职记录"
    response["ids"] = ["fixture"]
    resume = "rv_00000000-0000-0000-0000-000000000001_00000000-0000-0000-0000-000000000002"
    with page.expect_response(path):
        page.goto(f"{origin}/resume-import#resume-attachment?job={job['id']}&resume={resume}")
    expect(page.get_by_text("该岗位已关闭，已暂停准备投递附件。")).to_be_visible()
    expect(page.get_by_role("region", name="当前投递材料")).to_have_count(0)
    assert helpers["state"](page) == fixture


def check_bulk_review(page, helpers, origin, pictures):
    """One opt-in fill, one batch confirmation, one separate review; never contact a live endpoint."""
    button = helpers["button"]
    jobs = [{
        "id": i, "platform": "boss", "companyName": f"示例团队 {i}", "jobName": f"数据工程师 {i}",
        "jdSummary": f"合成岗位 {i}，数据建模及交付", "score": [88, 100, 96][i - 1], "decision": "MATCH", "delivered": 0,
        "jobUrl": f"https://www.zhipin.com/job_detail/{i}.html", "greetingDraft": "保留的个人开场白" if i == 1 else "",
        "deliveryReview": {"message": "保留的个人开场白" if i == 1 else "默认问候", "revision": str(i) * 64,
                           "imageName": "resume.png", "imageSize": 1234},
    } for i in range(1, 4)]
    calls, deliveries, reviews = [], [], []
    interrupted = False
    started = "2026-12-24T10:01:02"
    batch = {"id": "ca5ee071-6195-4e3a-83e4-aba38349ed1b", "version": 14, "startedAt": started, "items": [
        {"candidateId": item["id"], "platform": "boss", "jobName": item["jobName"], "companyName": item["companyName"],
         "state": "DEFERRED" if item["id"] < 3 else "CONFIRMED",
         "reason": ["ENTRY_UNVERIFIED", "PLATFORM_NO_IMAGE", "PLATFORM_IMAGE"][item["id"] - 1],
         "attemptedAt": "2026-12-24T10:02:03" if item["id"] == 2 else None,
         "beforeAttempt": item["id"] == 1} for item in jobs]}
    status = {"busy": False, "running": False, "dailyLimit": 10, "todayDeliveredCount": 0,
              "deliverySlots": 10, "deliveryBlockedReason": None, "previewBlockedReason": None}

    def reply(route):
        nonlocal interrupted
        path = urlsplit(route.request.url).path
        if path == "/api/match/schedule":
            if deliveries and not interrupted:
                interrupted = True
                return route.fulfill(status=503, json={"success": False})
            return route.fulfill(json={"success": True, "data": status})
        if path == "/api/match/candidates":
            return route.fulfill(json={"success": True, "items": jobs, "minScore": 80, "page": 1, "total": 3, "size": 25})
        if path.endswith("/greeting/fill"):
            key = int(path.split("/")[-3])
            assert key in (2, 3) and route.request.post_data_json == {"confirmed": True, "revision": str(key) * 64}
            calls.append(key)
            if calls == [2, 3]:
                return route.fulfill(status=400, json={"success": False, "message": "模拟生成失败"})
            item = jobs[key - 1]
            item["greetingDraft"] = f"根据岗位 {key} 定制的项目经验"
            item["deliveryReview"].update(message=item["greetingDraft"], revision=str(key + 3) * 64)
            return route.fulfill(json={"success": True, "data": item})
        if path == "/api/match/deliver-selected":
            deliveries.append(route.request.post_data_json)
            status.update(todayDeliveredCount=2, deliverySlots=8, selectedBatch=batch)
            return route.fulfill(json={"success": True, "status": "accepted", "message": "模拟任务已受理"})
        if path == "/api/match/selected-batch/acknowledge":
            reviews.append(route.request.post_data_json)
            assert reviews == [{"batchId": batch["id"], "version": 14, "reviewed": True}]
            for row in batch["items"][:2]:
                row["state"] = "REVIEWED"
            batch["version"] += 1
            return route.fulfill(json={"success": True, "reviewed": 2, "message": "已核实 2 岗"})
        return route.fallback()

    page.route(origin + "/api/**", reply)
    page.set_viewport_size({"width": 1440, "height": 940})
    page.goto(origin + "/candidates")
    button(page, "全选本页达标待投", False).click()
    deliver = button(page, "核对已选岗位", False)
    deliver.click()
    review = page.get_by_role("dialog", name="核对定向操作")
    expect(review).to_contain_text("保留的个人开场白")
    expect(review).to_contain_text("可能计费")
    expect(review.get_by_role("checkbox", name="加入 AI 补稿", exact=False)).to_have_count(2)
    if pictures:
        page.screenshot(path=pictures / "bulk-before-fill.png")
    review.get_by_role("checkbox", name="加入 AI 补稿 · 示例团队 2").uncheck()
    expect(button(review, "按 JD 补齐并保存 1 条")).to_be_enabled()
    review.get_by_role("checkbox", name="加入 AI 补稿 · 示例团队 3").uncheck()
    expect(button(review, "按 JD 补齐并保存 0 条")).to_be_disabled()
    confirm_account(review, button)
    button(review, "返回列表").click()
    if not page.locator("html").evaluate("el => el.classList.contains('dark')"):
        button(page, "切换深色主题").click()
    expect(page.locator("html")).to_have_class("dark")
    deliver.click()
    page.set_viewport_size({"width": 320, "height": 760})
    helpers["assert_width"](page)
    expect(button(review, "按 JD 补齐并保存 2 条")).to_be_visible()
    expect(button(review, "确认启动", False)).to_be_in_viewport(ratio=1)
    expect(button(review, "返回列表")).to_be_in_viewport(ratio=1)
    if pictures:
        page.screenshot(path=pictures / "bulk-before-fill-dark-mobile.png")
    button(review, "返回列表").click()
    page.set_viewport_size({"width": 1440, "height": 940})
    button(page, "切换浅色主题").click()
    expect(page.locator("html")).to_have_class("light")
    deliver.click()
    assert not calls and not deliveries
    button(review, "按 JD 补齐并保存 2 条").click()
    expect(review).to_contain_text("已保存 1 条")
    expect(review).to_contain_text("根据岗位 2 定制的项目经验")
    expect(button(review, "确认启动", False)).to_be_disabled()
    assert calls == [2, 3] and not deliveries
    button(review, "返回列表").click()
    deliver.click()
    confirm_account(review, button)
    button(review, "按 JD 补齐并保存 1 条").click()
    expect(review).to_contain_text("根据岗位 3 定制的项目经验")
    confirm_account(review, button)
    assert calls == [2, 3, 3] and not deliveries
    if pictures:
        page.screenshot(path=pictures / "bulk-review.png")
    page.set_viewport_size({"width": 390, "height": 844})
    helpers["assert_width"](page)
    button(review, "确认启动", False).click()
    panel = page.get_by_role("region", name="最近定向任务")
    expect(page.get_by_text("暂时无法读取任务进度", exact=False)).to_be_visible()
    expect(button(page, "按规则重新找岗并沟通或申请")).to_be_disabled()
    expect(page.get_by_text("模拟任务已受理", exact=True)).to_have_count(0)
    expect(panel).to_contain_text("集中核实 2 岗", timeout=12000)
    assert interrupted
    expect(panel).to_contain_text("1 岗未进入发送步骤")
    expect(panel).to_contain_text("1 岗已开始操作")
    expect(page.get_by_text("模拟任务已受理", exact=True)).to_have_count(0)
    expect(panel).to_contain_text("平台已代发")
    expect(panel).to_contain_text("同会话已见图片 1")
    expect(panel).to_contain_text("已跳过 0")
    expect(panel).to_contain_text("10:01:02")
    assert deliveries == [{"candidateIds": [1, 2, 3], "sameAccount": True, "expectedGreetings": {
        str(j["id"]): j["greetingDraft"] for j in jobs}, "expectedReviews": {"1": "1" * 64, "2": "5" * 64, "3": "6" * 64}}]
    helpers["assert_width"](page)
    if pictures:
        panel.screenshot(path=pictures / "bulk-result-mobile.png")
    ack = button(panel, "我已核实这 2 岗")
    page.once("dialog", lambda dialog: dialog.dismiss())
    ack.click()
    assert not reviews
    page.once("dialog", lambda dialog: dialog.accept())
    ack.click()
    expect(panel).to_contain_text("已核实 2")
    panel.locator("summary").click()
    results = panel.locator("details li")
    expect(results.nth(0)).to_contain_text("未发送、不占投递额度")
    expect(results.nth(1)).to_contain_text("平台已代发")
    expect(results.nth(1)).to_contain_text("10:02:03")
    helpers["assert_width"](page)
    assert len(deliveries) == len(reviews) == 1


def check_no_ai(page, helpers, origin, pictures):
    """A keyless scan stays local until the user reviews one explicit batch. All endpoints are stubs."""
    button = helpers["button"]
    boss_scoring = 0
    config_error = ""
    urls = {
        "boss": "https://www.zhipin.com/job_detail/noai01.html",
        "liepin": "https://www.liepin.com/job/9202.shtml",
        "51job": "https://we.51job.com/pc/jobdetail?jobId=9203",
        "zhilian": "https://www.zhaopin.com/jobdetail/9204.htm",
    }
    rows = [{"id": i, "platform": platform, "companyName": f"示例团队 {i}", "jobName": "数据工程师",
             "jobUrl": url, "decision": "NO_AI", "score": 0, "delivered": 0, "jdSummary": "核对业务报表",
             "deliveryReview": {"revision": str(i) * 64, "message": "人工配置的问候" if platform == "boss" else None}}
            for i, (platform, url) in enumerate(urls.items(), 1)]
    # Simulate a mixed/stale page as well as the correctly filtered production response.
    guarded = [{**row, "id": row["id"] + 10, "companyName": f"回执待查 {row['id']}",
                "retryReview": "c" * 64} for row in rows]
    commands = []
    unexpected = []
    page.add_init_script("""window.EventSource = class extends EventTarget {
        constructor() { super(); queueMicrotask(() => this.dispatchEvent(new MessageEvent('connected',
          {data:JSON.stringify({bossLoggedIn:true,liepinLoggedIn:true,job51LoggedIn:true,zhilianLoggedIn:true})}))) }
        close() {}
    }""")

    def reply(route):
        req = route.request
        path = urlsplit(req.url).path
        if req.method == "GET":
            if path == "/api/match/profile":
                return route.fulfill(json={"success": True, "data": {"noAiKey": not config_error, "minScore": 95, "versions": []}})
            if path == "/api/match/schedule" and config_error:
                return route.fulfill(json={"success": True, "data": {
                    "enabled": False, "timesText": "",
                    "noAiKey": False, "aiConfigError": config_error, "busy": False, "running": False,
                    "todayDeliveredCount": 0, "dailyLimit": 12, "deliverySlots": 12,
                    "deliveryBlockedReason": None, "previewBlockedReason": None}})
            if path == "/api/risk/status":
                return route.fulfill(json={"success": True, "data": {"remainingCardClicks": 9, "remainingDeliveries": 12,
                                                                    "withinActiveHours": True, "healthLabel": "正常"}})
            if path == "/api/match/candidates":
                query = parse_qs(urlsplit(req.url).query)
                platform = query["platform"][0]
                items = []
                if query.get("manual") == ["true"]:
                    assert "minScore" not in query and query.get("review") == ["true"]
                    assert query.get("lane", ["ALL"]) == ["ALL"]
                    if commands:
                        items = [r for r in guarded + rows if platform in ("all", r["platform"])]
                return route.fulfill(json={"success": True, "total": len(items), "page": 1, "minScore": 95, "items": items})
            if path in {f"/api/{name}/config" for name in urls}:
                options = {key: [] for key in ("city", "jobArea", "industry", "experience", "degree", "salary",
                                               "jobType", "scale", "stage")}
                return route.fulfill(json={"config": {"enableAi": boss_scoring}, "options": options})
            if path in {f"/api/{name}/status" for name in urls}:
                return route.fulfill(json={"isRunning": False})
            return route.fallback()
        if path == "/api/cookie/save" and req.url.endswith("?platform=51job"):
            return route.fulfill(json={"success": True})
        if path == "/api/match/run-all" or path in {f"/api/{name}/deliver-selected" for name in (*urls, "match")}:
            commands.append((path, req.post_data_json))
            return route.fulfill(json={"success": True, "status": "accepted", "message": "已受理合成任务"})
        unexpected.append(path)
        return route.abort()

    page.route(origin + "/api/**", reply)
    page.set_viewport_size({"width": 1366, "height": 900})
    page.goto(origin + "/candidates")
    lane = button(page, "无 AI · 本人核对")
    expect(lane).to_have_attribute("aria-pressed", "true")
    expect(page.get_by_label("最低匹配分")).to_have_count(0)
    with page.expect_response("**/api/match/run-all"):
        button(page, "全平台抓岗预览").click()
    assert len(commands) == 1 and commands[0][1]["mode"] == "scan" and not commands[0][1]["confirmed"]
    choices = page.get_by_role("checkbox", name="选择 示例团队", exact=False)
    expect(choices).to_have_count(4)
    expect(page.get_by_text("待本人核对", exact=True)).to_have_count(4)
    expect(page.get_by_text("0 分", exact=True)).to_have_count(0)
    expect(page.get_by_role("checkbox", name="选择 回执待查", exact=False)).to_have_count(0)
    protected = page.locator("#candidate-card-11")
    expect(protected).to_contain_text("上次回执不明")
    page.keyboard.press("y")
    expect(button(page, "取消勾选")).to_have_count(0)
    button(protected, "单独核对").press("Enter")
    retry = page.get_by_role("dialog", name="单独核对这一岗")
    expect(retry).to_contain_text("回执待查 1")
    expect(retry).not_to_contain_text("补稿")
    confirm = button(retry, "确认再次尝试（1）")
    account = retry.get_by_role("checkbox", name="我已核对所选平台", exact=False)
    risk = retry.get_by_role("checkbox", name="我已在原平台核对", exact=False)
    account.check()
    expect(confirm).to_be_disabled()
    risk.check()
    expect(confirm).to_be_enabled()
    if pictures:
        retry.screenshot(path=pictures / "retry-boss-review.png", animations="disabled")
    button(retry, "返回列表").click()
    button(protected, "单独核对").click()
    expect(risk).not_to_be_checked()
    expect(account).not_to_be_checked()
    page.keyboard.press("Escape")
    expect(retry).to_have_count(0)
    assert len(commands) == 1
    button(page, "BOSS直聘").click()
    expect(choices).to_have_count(1)
    expect(lane).to_have_attribute("aria-pressed", "true")
    button(page, "全部平台").click()
    expect(choices).to_have_count(4)
    button(page, "全选本页可核对岗位").click()
    expect(button(protected, "单独核对")).to_be_disabled()
    button(page, "核对已选岗位 · 沟通或申请 (4)").click()
    dialog = page.get_by_role("dialog", name="核对定向操作")
    expect(dialog).to_contain_text("未使用 AI 评分")
    expect(dialog).to_contain_text("BOSS 沟通 1 · 猎聘沟通 1 · 申请职位 2")
    expect(dialog).to_contain_text("人工配置的问候")
    expect(dialog).not_to_contain_text("回执待查")
    expect(dialog).not_to_contain_text("评分参考")
    expect(dialog).not_to_contain_text("补稿")
    assert len(commands) == 1
    confirm_account(dialog, button)
    if pictures:
        dialog.screenshot(path=pictures / "manual-review.png", animations="disabled")
    with page.expect_response("**/api/match/deliver-selected"):
        button(dialog, "确认启动（4）").click()
    assert commands[-1] == ("/api/match/deliver-selected", {
        "candidateIds": [1, 2, 3, 4], "sameAccount": True, "manual": True,
        "expectedGreetings": {str(i): "" for i in range(1, 5)},
        "expectedReviews": {str(i): str(i) * 64 for i in range(1, 5)}})
    for index, platform in enumerate(urls, 1):
        page.set_viewport_size({"width": 390 if index % 2 else 1366, "height": 850})
        page.goto(f"{origin}/{platform}")
        if platform == "boss":
            expect(button(page, "核对无 AI 岗位")).to_be_visible()
            expect(button(page, rule_action(platform))).to_have_count(0)
            boss_scoring = 1
            page.reload()
        button(page, "核对无 AI 岗位").click()
        expect(button(page, rule_action(platform))).to_have_count(0)
        if platform != "boss":
            help_text = "在核对后发起沟通" if platform == "liepin" else "在核对后申请职位"
            expect(page.get_by_text(help_text, exact=False)).to_be_visible()
        pane = page.locator("#platform-selected")
        expect(pane).to_contain_text("未评分")
        expect(choices).to_have_count(1)
        expect(pane.get_by_role("link", name="单独核对这一岗")).to_have_attribute("href", f"/candidates?candidateId={index+10}")
        expect(pane.get_by_role("checkbox", name="选择 回执待查", exact=False)).to_have_count(0)
        choices.check()
        choices.uncheck()
        button(pane, "全选待人工核对").click()
        expect(choices).to_be_checked()
        verb = "发起沟通" if platform in ("boss", "liepin") else "申请职位"
        button(pane, f"核对已选岗位 · {verb} (1)").click()
        expect(dialog).not_to_contain_text("回执待查")
        expect(dialog).not_to_contain_text("补稿")
        confirm_account(dialog, button)
        helpers["assert_width"](page)
        if pictures:
            page.screenshot(path=pictures / f"manual-{platform}.png", animations="disabled")
        # Wait for the post-submit status read before switching pages or closing the fixture.
        with (page.expect_response(f"**/api/{platform}/deliver-selected"),
              page.expect_response(f"{origin}/api/{platform}/status") as refreshed):
            button(dialog, "确认启动（1）").click()
        assert refreshed.value.ok and refreshed.value.json() == {"isRunning": False}
        path, body = commands[-1]
        assert path == f"/api/{platform}/deliver-selected" and body["manual"] and body["sameAccount"]
        assert body["candidateIds"] == [index] and body["expectedReviews"] == {str(index): str(index) * 64}
    config_error = "AI 服务商或密钥配置异常，仍可预览"
    boss_scoring = 0
    page.goto(origin + "/candidates")
    expect(page.locator("#queue-scope")).to_have_text(config_error)
    expect(lane).to_have_attribute("aria-pressed", "false")
    expect(button(page, "按规则重新找岗并沟通或申请")).to_be_disabled()
    expect(button(page, "全平台抓岗预览")).to_be_enabled()
    page.goto(origin + "/boss")
    expect(page.get_by_text(config_error, exact=True)).to_be_visible()
    expect(button(page, rule_action("boss"))).to_be_disabled()
    expect(button(page, "抓岗预览（AI 可选，不投递）")).to_be_enabled()
    assert len(commands) == 6 and not unexpected, (commands, unexpected)
    print("No AI: preview, unscored items, one account confirmation, five submission paths, four platforms and mobile passed")


def check_selected_queue(page, helpers, origin, pictures):
    """Recover only explicitly reviewed, never-started rows. Every external operation is a stub."""
    button = helpers["button"]
    batch_id = "ca5ee071-6195-4e3a-83e4-aba38349ed1b"
    started = "2026-12-22T11:30:01"
    rows = [{"candidateId": i, "platform": "boss" if i <= 2 else "liepin", "state": "WAITING",
             "reason": "NONE", "jobName": f"分析工程师 {i}", "companyName": f"合成伙伴 {i}"} for i in range(1, 6)]
    rows[0].update(state="REJECTED", reason="EXPERIENCE")
    rows[1].update(state="TEXT_UNCERTAIN", reason="TEXT")
    batch = {"id": batch_id, "version": 6, "startedAt": started, "items": rows}
    pending = {"id": "text-hold", "batchId": batch_id, "startedAt": "2026-12-23T09:15:42",
               "platform": "boss", "candidateIds": [2]}
    state = {"enabled": False, "timesText": "09:30", "dailyLimit": 8, "todayDeliveredCount": 1,
             "deliverySlots": 0, "deliveryBlockedReason": "结果待核实", "previewBlockedReason": None,
             "busy": False, "running": False, "pendingDelivery": pending, "selectedBatch": batch}
    candidates = [{"id": i, "platform": "liepin", "companyName": f"合成伙伴 {i}", "jobName": f"分析工程师 {i}",
                   "delivered": 0, "decision": "MATCH", "score": 88, "jdSummary": "数据建模与 SQL 分析",
                   "jobUrl": f"https://www.liepin.com/job/10{i}.shtml", "deliveryReview": {"revision": str(i) * 64}}
                  for i in (3, 5)]
    writes = []
    previews = []
    page.add_init_script("""window.EventSource = class extends EventTarget {
      constructor() { super(); queueMicrotask(() => this.dispatchEvent(new MessageEvent('connected',
        {data:JSON.stringify({bossLoggedIn:true,liepinLoggedIn:true,job51LoggedIn:true,zhilianLoggedIn:true})}))) }
      close() {}
    }""")

    def reply(route):
        req = route.request
        path = urlsplit(req.url).path
        if req.method == "GET":
            if path == "/api/match/schedule":
                return route.fulfill(json={"success": True, "data": state})
            if path == "/api/match/profile":
                return route.fulfill(json={"success": True, "data": {"minScore": 70, "versions": []}})
            if path == "/api/match/candidates":
                return route.fulfill(json={"success": True, "items": candidates, "total": len(candidates),
                                           "page": 1, "minScore": 70})
            if path == "/api/liepin/config":
                return route.fulfill(json={"config": {}, "options": {"city": []}})
            if path in ("/api/boss/status", "/api/liepin/status"):
                return route.fulfill(json={"isRunning": False})
            if path == "/api/risk/status":
                return route.fulfill(json={"success": True, "data": {
                    "healthLevel": "caution", "healthLabel": "本轮状态", "withinActiveHours": True,
                    "healthSummary": state["deliveryBlockedReason"], "remainingCardClicks": 8,
                    "remainingDeliveries": state["deliverySlots"], "deliveryRetryAt": 0}})
            return route.fallback()
        data = req.post_data_json
        if path == "/api/match/selected-batch/review":
            assert data == {"batchId": batch_id, "version": batch["version"]} and not state["pendingDelivery"]
            previews.append(data)
            return route.fulfill(json={"success": True, "data": {**data, "items": candidates, "blockedIds": [4]}})
        writes.append((path, data))
        if path == "/api/match/ack-delivery":
            assert data == {"id": "text-hold", "reviewed": True}
            state.update(pendingDelivery=None, deliverySlots=1, deliveryBlockedReason=None)
            rows[1]["state"] = "REVIEWED"
            batch["version"] += 1
            return route.fulfill(json={"success": True, "message": "已核实，未重新发送"})
        if path == "/api/match/selected-batch/resume":
            assert data == {"batchId": batch_id, "version": 7, "confirmed": True, "sameAccount": True,
                            "candidateIds": [5], "expectedGreetings": {"5": ""}, "expectedReviews": {"5": "5" * 64}}
            rows[4].update(state="INITIATED")
            batch["version"] += 1
            # 已受理但丢失响应，不能由页面自动重放。
            return route.abort("connectionreset")
        if path == "/api/match/selected-batch/end":
            assert batch["version"] == (8 if len(writes) == 3 else 13)
            assert data == {"batchId": batch_id, "version": batch["version"], "confirmed": True}
            for item in rows:
                if item["state"] in ("WAITING", "CHECKING"):
                    item["state"] = "ENDED"
            batch["version"] += 1
            return route.fulfill(json={"success": True, "message": "本批已结束"})
        return route.fallback()

    page.route(origin + "/api/**", reply)
    page.goto(origin + "/candidates#selected-delivery")
    panel = page.get_by_role("region", name="最近定向任务")
    start = button(panel, "3 · 已核对，继续未开始的 3 岗")
    expect(start).to_be_disabled()
    expect(button(panel, "只解除暂停，暂不继续")).to_have_count(0)
    panel.get_by_role("radio", name="已看到本次操作").check()
    expect(start).to_be_enabled()
    resume = button(page, "继续最近定向任务")
    expect(button(page, "按规则重新找岗并沟通或申请")).to_have_count(0)
    expect(resume).to_have_accessible_description("最近定向任务还未结束。只续投原清单中未开始的岗位，新勾选不会并入本批。")
    resume.click()
    expect(panel).to_be_focused()
    assert not writes and not previews
    expect(panel.get_by_text("待核实 1", exact=True)).to_be_visible()
    expect(panel).to_contain_text("本批开始 2026-12-22 11:30:01")
    expect(panel.get_by_role("alert")).to_contain_text("本次操作 2026-12-23 09:15:42")
    expect(panel.get_by_role("alert").locator("time")).to_have_attribute("datetime", pending["startedAt"])
    expect(panel.get_by_text("文字已点击，后续结果不明", exact=False)).to_be_visible()
    expect(page.get_by_role("region", name="BOSS 可用额度")).not_to_contain_text("额度已用完")
    panel.get_by_text("查看逐岗结果与原因").press("Enter")
    expect(panel.get_by_text("工作经历不符", exact=False)).to_be_visible()
    for theme, width, height in (("light", 1366, 900), ("dark", 1366, 900), ("dark", 390, 844), ("light", 390, 844)):
        page.set_viewport_size({"width": width, "height": height})
        if page.locator("html").evaluate("el => el.classList.contains('dark')") != (theme == "dark"):
            button(page, "切换深色主题" if theme == "dark" else "切换浅色主题").click()
        page.wait_for_function("dark => document.documentElement.classList.contains('dark') === dark", arg=theme == "dark")
        helpers["assert_width"](page)
        assert panel.evaluate("el => el.scrollWidth <= el.clientWidth")
        if pictures:
            panel.screenshot(path=pictures / f"queue-{theme}-{width}.png", animations="disabled")
    page.once("dialog", lambda d: d.dismiss())
    start.click()
    assert not writes and not previews
    page.once("dialog", lambda d: d.accept())
    start.press("Enter")
    dialog = page.get_by_role("dialog", name="核对剩余岗位")
    expect(dialog).to_be_visible()
    expect(dialog).to_contain_text("本次已排除 1 岗")
    expect(dialog).to_contain_text("合成伙伴 4")
    expect(dialog).not_to_contain_text("合成伙伴 2")
    expect(button(dialog, "确认继续（2）")).to_be_disabled()
    expect(dialog.get_by_role("alert")).to_contain_text("最多可操作 1 个岗位")
    background = page.locator("#candidate-card-3 input[type=checkbox]")
    expect(background).not_to_be_checked()
    for key in ("j", "y", "b", "e"):
        page.keyboard.press(key)
    expect(page.locator("dialog[open]")).to_have_count(1)
    expect(dialog).to_be_visible()
    expect(background).not_to_be_checked()
    assert len(writes) == 1 and len(previews) == 1
    page.keyboard.press("Escape")
    expect(dialog).to_have_count(0)
    page.reload()
    button(panel, "核对剩余 3 岗").click()
    expect(dialog).to_be_visible()
    assert len(writes) == 1 and len(previews) == 2
    pick = dialog.get_by_role("checkbox", name="合成伙伴 3", exact=False)
    pick.press("Space")
    account = dialog.get_by_role("checkbox", name="我已核对所选平台", exact=False)
    submit = button(dialog, "确认继续（1）")
    expect(submit).to_be_disabled()
    account.check()
    expect(submit).to_be_enabled()
    pick.check()
    pick.uncheck()
    expect(account).not_to_be_checked()
    account.press("Space")
    expect(submit).to_be_enabled()
    assert dialog.evaluate("el => el.scrollWidth <= el.clientWidth")
    if pictures:
        dialog.screenshot(path=pictures / "queue-review-mobile.png", animations="disabled")
    submit.press("Enter")
    expect(page.get_by_text("上次请求结果不明。", exact=False)).to_be_visible()
    expect(button(panel, "核对剩余 2 岗")).to_be_disabled()
    button(page, "刷新岗位和额度").click()
    expect(button(panel, "核对剩余 2 岗")).to_be_enabled()
    assert len(writes) == 2
    page.set_viewport_size({"width": 1366, "height": 900})
    for path in ("/liepin", "/liepin/analysis"):
        page.goto(origin + path)
        link = page.get_by_role("link", name="查看本批", exact=False)
        expect(link).to_have_attribute("href", "/candidates#selected-delivery")
        expect(link).to_contain_text("未开始 2")
        expect(link).to_contain_text("已发起 1")
        if path == "/liepin":
            expect(button(page, "按规则重新找岗并发起沟通")).to_be_disabled()
    link.click()
    expect(panel).to_be_visible()
    page.once("dialog", lambda d: d.dismiss())
    button(panel, "结束本批").click()
    assert len(writes) == 2
    page.once("dialog", lambda d: d.accept())
    button(panel, "结束本批").click()
    expect(panel).to_contain_text("没有未开始的岗位")
    expect(panel).to_contain_text("已结束 2")
    expect(button(panel, "结束本批")).to_have_count(0)
    expect(resume).to_have_count(0)
    expect(button(page, "按规则重新找岗并沟通或申请")).to_be_visible()
    rows.extend([
        {"candidateId": 6, "platform": "boss", "state": "CONFIRMED", "reason": "IMAGE"},
        {"candidateId": 7, "platform": "zhilian", "state": "CONFIRMED", "reason": "APPLICATION"},
        {"candidateId": 8, "platform": "boss", "state": "REVIEWED", "reason": "PLATFORM_IMAGE"},
        {"candidateId": 9, "platform": "51job", "state": "REVIEWED", "reason": "APPLICATION"},
    ])
    batch["version"] += 1
    state["todayDeliveredCount"] = 5
    page.reload()
    expect(panel.get_by_text("已发起 3", exact=True)).to_be_visible()
    expect(panel.get_by_text("同会话已见图片 1", exact=True)).to_be_visible()
    expect(panel.get_by_text("平台提示申请成功 1", exact=True)).to_be_visible()
    expect(panel).not_to_contain_text("其中有回执")
    panel.locator("summary").click()
    expect(panel.locator("details li").nth(7)).to_contain_text("已人工核实 · 平台已代发 · 已在本次会话确认图片 · 不自动重试")
    expect(panel.locator("details li").nth(8)).to_contain_text("已人工核实 · 平台提示申请成功 · 不自动重试")
    expect(panel).to_contain_text("回执不明的岗位不会再被全选")
    assert len(writes) == 3 and len(previews) == 2
    interrupted = {**rows[2], "state": "CHECKING", "reason": "NONE"}
    rows[:] = [{"candidateId": 8, "platform": "boss", "state": "REVIEWED",
                "reason": "ENTRY_UNVERIFIED", "attemptedAt": None, "beforeAttempt": False}]
    batch["version"] += 1
    page.reload()
    expect(panel).to_contain_text("已核实 1")
    expect(panel).to_contain_text("回执不明的岗位不会再被全选")
    expect(panel.locator("details li")).to_contain_text("历史记录不足，无法确认是否已发送")
    expect(panel).not_to_contain_text("未发送、不占投递额度")
    rows[0]["beforeAttempt"] = True
    batch["version"] += 1
    page.reload()
    expect(panel).to_contain_text("已核实 1")
    expect(panel).not_to_contain_text("回执不明的岗位不会再被全选")
    expect(panel.locator("details li")).to_contain_text("发送前未满足条件 · 未发送、不占投递额度")
    rows[:] = [interrupted]
    batch["version"] += 1
    page.reload()
    expect(panel).to_contain_text("核对中断 1")
    expect(panel).to_contain_text("不随本批续投")
    expect(button(panel, "核对剩余 1 岗")).to_have_count(0)
    expect(button(page, "清空当前池")).to_be_disabled()
    page.once("dialog", lambda d: d.accept())
    button(panel, "结束本批").click()
    expect(panel).to_contain_text("已结束 1")
    expect(button(panel, "结束本批")).to_have_count(0)
    assert len(writes) == 4 and len(previews) == 2
    print("Selected queue: reviewed hold, subset, account, lost reply, reload, end, platform links, themes and keyboard passed")


def check_delivery_recovery(page, helpers, origin):
    """Only local receipts: quota, unknown results, stop and schedule confirmation."""
    button = helpers["button"]
    last_safe_id = 9_007_199_254_740_991
    pending = {"id": "pending-fixture", "candidateIds": [401, last_safe_id], "platform": "51job",
               "startedAt": "2026-12-20T13:05:00"}
    state = {"enabled": False, "platforms": ["liepin"], "timesText": "09:30", "dailyLimit": 5,
             "mode": "deliver", "weekdaysOnly": True, "todayDeliveredCount": 2, "deliverySlots": 0,
             "actionUsage": {"bossFirst": 0, "bossRepeat": 0, "liepinChat": 0, "application": 2, "unclassified": 0},
             "hourlyRemaining": 12, "perRunLimit": 15,
             "deliveryBlockedReason": "上次操作待核实", "previewBlockedReason": None,
             "busy": False, "running": False, "scheduleRevision": "saved-a", "pendingDelivery": pending}
    writes = []
    prompts = []
    cleared = set()
    running = False
    page.add_init_script("""window.EventSource = class extends EventTarget {
        constructor() {
            super()
            const data = JSON.stringify({bossLoggedIn:true, liepinLoggedIn:true, job51LoggedIn:true, zhilianLoggedIn:true})
            queueMicrotask(() => this.dispatchEvent(new MessageEvent('connected', {data})))
        }
        close() {}
    }""")

    def reply(route):
        req = route.request
        path = urlsplit(req.url).path
        if path == "/api/match/candidates":
            query = parse_qs(urlsplit(req.url).query)
            scope = query.get("platform", ["all"])[0]
            if scope in {"boss", "liepin", "51job", "zhilian"}:
                if req.method == "DELETE":
                    assert scope not in cleared
                    cleared.add(scope)
                    return route.fulfill(json={"success": True, "removed": 1})
                assert req.method == "GET"
                items = [{"id": 611, "platform": scope, "companyName": "合成已操作公司", "jobName": "保留的历史岗位",
                          "delivered": 1, "decision": "MATCH", "score": 82}]
                if scope not in cleared:
                    items.append({"id": 612, "platform": scope, "companyName": "合成未操作公司", "jobName": "待清空岗位",
                                  "delivered": 0, "decision": "SKIP_AI", "score": 30})
                if "decision" in query:
                    items = []
                return route.fulfill(json={"success": True, "minScore": 70, "items": items, "total": len(items)})
        if req.method == "GET":
            if path == "/api/match/schedule":
                return route.fulfill(json={"success": True, "data": state})
            if path in ("/api/boss/config", "/api/liepin/config", "/api/51job/config", "/api/zhilian/config"):
                options = {k: [] for k in ("jobArea", "city", "industry", "experience", "degree", "salary",
                                            "jobType", "scale", "stage")}
                return route.fulfill(json={"config": {}, "options": options})
            if path in ("/api/boss/status", "/api/liepin/status", "/api/51job/status", "/api/zhilian/status"):
                return route.fulfill(json={"isRunning": running})
            if path == "/api/match/profile":
                return route.fulfill(json={"success": True, "data": {"minScore": 70, "versions": []}})
            return route.fallback()
        if path == "/api/cookie/save" and req.url.endswith("?platform=51job"):
            return route.fulfill(json={"success": True})
        if path == "/api/match/ack-delivery":
            writes.append((path, req.post_data_json))
            state.update(pendingDelivery=None, deliverySlots=3, deliveryBlockedReason=None)
            return route.fulfill(json={"success": True, "message": "已解除暂停，未重试"})
        if path == "/api/match/run-all" or path in [f"/api/{p}/start" for p in ("boss", "liepin", "51job", "zhilian")]:
            writes.append((path, req.post_data_json))
            return route.abort("connectionreset")
        if path == "/api/liepin/stop":
            writes.append((path, None))
            return route.fulfill(json={"success": True})
        if path == "/api/match/schedule" and req.method == "PUT":
            writes.append((path, req.post_data_json))
            return route.abort("connectionreset")
        if path in ("/api/match/schedule/run-now", "/api/match/schedule/deliver-now"):
            writes.append((path, req.post_data_json))
            return route.fulfill(json={"success": True, "message": "合成任务已受理"})
        return route.fallback()

    def consent(allow):
        page.once("dialog", lambda d: (prompts.append(d.message), d.accept() if allow else d.dismiss()))

    page.route(origin + "/api/**", reply)
    page.goto(origin + "/candidates")
    release = button(page, "我已逐项核实，解除暂停")
    auto = button(page, "按规则重新找岗并沟通或申请")
    expect(release).to_be_visible()
    expect(auto).to_be_disabled()
    expect(page.get_by_text("重新找岗时会跳过已核实的岗位编号", exact=False)).to_be_visible()
    expect(button(page, "清空当前池")).to_be_disabled()
    expect(button(page, "全平台抓岗预览")).to_be_enabled()
    page.get_by_text("今日对外操作已用 2/5", exact=False).click()
    expect(page.get_by_text("待核实保留 2 次", exact=False)).to_be_visible()
    expect(page.get_by_text("申请职位 2", exact=False)).to_be_visible()
    expect(page.get_by_text("近一小时剩余 12 次", exact=False)).to_be_visible()
    assert not writes
    for job_id in pending["candidateIds"]:
        expect(page.get_by_role("link", name=f"核对岗位 #{job_id}")).to_have_attribute(
            "href", f"/candidates?candidateId={job_id}")
    # 从提醒打开最大安全整数编号，列表请求和页面标题都必须定位原岗，不能变成全表或舍入相邻编号。
    target = page.get_by_role("link", name=f"核对岗位 #{last_safe_id}").get_attribute("href")
    with page.expect_request(lambda r: urlsplit(r.url).path == "/api/match/candidates") as search:
        page.goto(origin + target)
    assert parse_qs(urlsplit(search.value.url).query).get("candidateId") == [str(last_safe_id)]
    expect(page.get_by_text(f"正在核对候选 #{last_safe_id}", exact=False)).to_be_visible()
    with page.expect_request(lambda r: urlsplit(r.url).path == "/api/match/candidates") as search:
        page.goto(f"{origin}/candidates?candidateId={last_safe_id + 2}")
    assert "candidateId" not in parse_qs(urlsplit(search.value.url).query)
    expect(release).to_be_visible()
    consent(False)
    release.click()
    assert not writes
    consent(True)
    release.click()
    expect(release).to_have_count(0)
    expect(auto).to_be_enabled()
    assert writes == [("/api/match/ack-delivery", {"id": pending["id"], "reviewed": True})]
    consent(True)
    auto.click()
    expect(page.get_by_text("上次请求结果不明", exact=False)).to_be_visible()
    expect(auto).to_be_disabled()
    assert len(writes) == 2 and writes[-1][1]["confirmed"] is True
    button(page, "刷新岗位和额度").click()
    expect(auto).to_be_enabled()
    assert len(writes) == 2

    for platform in ("boss", "liepin", "51job", "zhilian"):
        state.update(deliverySlots=0, pendingDelivery=pending)
        page.goto(f"{origin}/{platform}")
        start = button(page, rule_action(platform))
        expect(page.get_by_role("link", name="到候选岗位核实")).to_be_visible()
        expect(start).to_be_disabled()
        state.update(deliverySlots=3, pendingDelivery=None)
        button(page, "刷新任务状态").click()
        expect(start).to_be_enabled()
        count = len(writes)
        consent(False)
        start.click()
        assert len(writes) == count and "已保存" in prompts[-1]
        consent(True)
        start.click()
        expect(page.get_by_role("alert").filter(has_text="勿重复提交")).to_be_visible()
        expect(start).to_be_disabled()
        with page.expect_response(origin + "/api/match/schedule"):
            page.evaluate("window.dispatchEvent(new Event('focus'))")
        expect(start).to_be_disabled()
        button(page, "刷新任务状态").click()
        expect(start).to_be_enabled()
        assert writes[count:] == [(f"/api/{platform}/start", {"confirmed": True})]
        button(page, "快速预览本平台候选", False).click()
        pane = page.locator("#platform-selected")
        button(pane, "全部记录").click()
        expect(pane.get_by_text("待清空岗位", exact=True)).to_be_visible()
        consent(False)
        button(pane, "清空").click()
        assert all(word in prompts[-1] for word in ("未操作", "归档", "核实", "已有操作", "保留"))
        assert platform not in cleared
        consent(True)
        with page.expect_response(lambda r: r.request.method == "GET" and "/api/match/candidates?" in r.url):
            button(pane, "清空").click()
        assert platform in cleared
        expect(page.get_by_text("1 条未操作", exact=False)).to_be_visible()
        expect(pane.get_by_text("待清空岗位", exact=True)).to_have_count(0)
        expect(pane.get_by_text("保留的历史岗位", exact=True)).to_be_visible()
    running = True
    state.update(busy=True)
    page.goto(origin + "/liepin")
    stop = button(page, "停止投递")
    stop.click()
    expect(page.get_by_text("已请求停止", exact=False)).to_be_visible()
    expect(button(page, "按规则重新找岗并发起沟通")).to_have_count(0)
    running = False
    state.update(busy=False)
    button(page, "刷新任务状态").click()
    expect(button(page, "按规则重新找岗并发起沟通")).to_be_enabled()

    state.update(noAiKey=True)
    page.goto(origin + "/#channels")
    panel = page.get_by_role("region", name="定时任务", exact=True)
    preview = button(panel, "立即试跑（只预览）")
    deliver = button(panel, "立即自动投递一次")
    save = button(panel, "保存定时定量配置")
    expect(panel.get_by_role("link", name="无 AI · 本人核对")).to_have_attribute("href", "/candidates?manual=true")
    expect(deliver).to_be_disabled()
    panel.get_by_label("启用每日定时定量自动任务").check()
    expect(save).to_be_disabled()
    panel.get_by_label("执行模式").select_option("scan")
    expect(save).to_be_enabled()
    button(panel, "放弃草稿").click()
    preview.click()
    expect(panel.get_by_text("合成任务已受理")).to_be_visible()
    assert writes[-1] == ("/api/match/schedule/run-now", {"scheduleRevision": "saved-a", "confirmed": False})
    count = len(writes)
    state.update(noAiKey=False, aiConfigError="服务商配置异常，请先核对配置")
    button(panel, "刷新规则").click()
    expect(panel.get_by_text(state["aiConfigError"])).to_be_visible()
    expect(deliver).to_be_disabled()
    expect(preview).to_be_enabled()
    assert len(writes) == count
    del state["aiConfigError"]
    button(panel, "刷新规则").click()
    expect(deliver).to_be_enabled()
    consent(False)
    deliver.click()
    assert len(writes) == count
    consent(True)
    with page.expect_response(origin + "/api/match/schedule/deliver-now"):
        deliver.click()
    assert writes[-1] == ("/api/match/schedule/deliver-now", {"scheduleRevision": "saved-a", "confirmed": True})
    times = panel.get_by_label("每天执行时间点", exact=False)
    times.fill("09:30, 24:00")
    expect(save).to_be_disabled()
    expect(preview).to_be_disabled()
    expect(deliver).to_be_disabled()
    times.fill("10:30")
    state.update(scheduleRevision="saved-b", timesText="08:15")
    button(panel, "刷新规则").click()
    expect(panel.get_by_text("已保存的规则已变化", exact=False)).to_be_visible()
    expect(times).to_have_value("10:30")
    expect(save).to_be_disabled()
    button(panel, "放弃草稿").click()
    expect(times).to_have_value("08:15")
    panel.get_by_label("启用每日定时定量自动任务").check()
    consent(True)
    save.click()
    expect(panel.get_by_text("未能确认保存结果", exact=False)).to_be_visible()
    expect(save).to_be_disabled()
    expect(preview).to_be_disabled()
    expect(deliver).to_be_disabled()
    assert len(writes) == count + 2 and writes[-1][1]["confirmed"] is True
    assert writes[-1][1]["scheduleRevision"] == "saved-b" and writes[-1][1]["enabled"] is True
    page.set_viewport_size({"width": 390, "height": 844})
    helpers["assert_width"](page)


def check_platform_status(page, helpers, origin):
    """Focus and polling update delivery state without reloading unsaved settings."""
    button = helpers["button"]
    options = {key: [] for key in ("city", "jobArea", "experience", "degree", "salary", "jobType", "scale", "stage")}
    options["industry"] = [{"id": 1, "code": "1", "name": "合成行业"}]
    page.clock.install()
    page.add_init_script("""window.EventSource = class extends EventTarget {
        constructor() {
            super()
            const data = JSON.stringify({bossLoggedIn:true, liepinLoggedIn:true, job51LoggedIn:true, zhilianLoggedIn:true})
            queueMicrotask(() => this.dispatchEvent(new MessageEvent('connected', {data})))
        }
        close() {}
    }""")

    def reply(route):
        if route.request.method == "POST" and route.request.url == origin + "/api/cookie/save?platform=51job":
            return route.fulfill(json={"success": True})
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
            elif reads.count("status") == 4:
                slow_status.append(route)
            elif reads.count("status") == 5:
                route.fulfill(json={"running": False})  # 错字段不能冒充已空闲。
            else:
                route.fulfill(json={"isRunning": reads.count("status") == 2})
        else:
            route.fallback()

    page.route(origin + "/api/**", reply)
    for platform in ("boss", "liepin", "51job", "zhilian"):
        reads = []
        slow_status = []
        page.goto(f"{origin}/{platform}")
        keywords = (page.get_by_placeholder("如：Java, 后端, Spring")
                    if platform in ("51job", "zhilian") else page.locator("#keywords"))
        expect(keywords).to_have_value("数据, 报表")
        start = button(page, rule_action(platform))
        expect(start).to_be_visible()
        keywords.fill("未保存的筛选")
        if platform == "boss":
            expect(start).to_be_disabled()
            expect(button(page, "抓岗预览（AI 可选，不投递）")).to_be_disabled()
            expect(page.get_by_text("配置尚未保存", exact=False)).to_be_visible()
        page.evaluate("window.dispatchEvent(new Event('focus'))")
        expect(button(page, "停止投递")).to_be_visible()
        with page.expect_response(f"{origin}/api/{platform}/status") as failed:
            page.clock.fast_forward(4100)
        assert failed.value.status == 503
        expect(button(page, "停止投递")).to_be_visible()
        with page.expect_request(f"{origin}/api/{platform}/status"):
            page.clock.fast_forward(4100)
        page.evaluate("window.dispatchEvent(new Event('focus'))")
        page.clock.fast_forward(4100)
        assert len(slow_status) == 1 and reads.count("status") == 4, (platform, reads)
        expect(button(page, "停止投递")).to_be_visible()
        slow_status.pop().fulfill(json={"isRunning": False, "lastSummary": "合成任务已结束"})
        expect(start).to_be_visible()
        page.clock.fast_forward(8100)
        expect(keywords).to_have_value("未保存的筛选")
        assert reads.count("config") == 1 and reads.count("status") == 4, (platform, reads)
        page.evaluate("window.dispatchEvent(new Event('focus'))")
        failed_read = page.get_by_text("暂时无法读取任务进度", exact=False)
        expect(failed_read).to_be_visible()
        expect(start).to_be_disabled()
        page.clock.fast_forward(4100)
        expect(failed_read).to_have_count(0)
        if platform != "boss":
            expect(start).to_be_enabled()
        expect(keywords).to_have_value("未保存的筛选")
        assert reads.count("config") == 1 and reads.count("status") == 6, (platform, reads)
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

    # A background tick cannot abort an in-flight read. The next state is
    # authoritative even if the prior read needed more than one interval.
    pending = []
    status = {"busy": True, "running": False, "dailyLimit": 10, "todayDeliveredCount": 0,
              "deliverySlots": 10, "deliveryBlockedReason": None, "previewBlockedReason": None,
              "enabled": False, "timesText": "", "activeQueueLabel": "模拟慢任务"}

    def schedule(route):
        assert route.request.method == "GET"
        if delayed:
            pending.append(route)
        else:
            route.fulfill(json={"success": True, "data": status})

    page.route(origin + "/api/match/schedule", schedule)
    # The earlier numbered responses model a focus sequence only, not the global queue.
    page.route(origin + "/api/liepin/status", lambda route: route.fulfill(json={"isRunning": False}))
    for platform in ("liepin", "candidates"):
        status.update(busy=platform == "liepin", running=platform == "candidates")
        reads = []
        delayed = False
        page.goto(f"{origin}/{platform}")
        running = page.get_by_text("模拟慢任务", exact=False)
        expect(running).to_be_visible()
        expect(page.get_by_text("投递暂停：已有任务", exact=False)).to_have_count(0)
        delayed = True
        with page.expect_request(origin + "/api/match/schedule"):
            page.clock.fast_forward(5100)
        page.clock.fast_forward(5100)
        assert len(pending) == 1, (platform, len(pending))
        delayed = False
        finished = dict(status, busy=False, running=False, activeQueueLabel="")
        if platform == "candidates":
            finished["selectedBatch"] = {
                "id": "ca5ee071-6195-4e3a-83e4-aba38349ed1b", "version": 2, "startedAt": "2026-12-24T10:01:02",
                "items": [{"candidateId": 1, "platform": "boss", "state": "DEFERRED",
                           "reason": "ENTRY_UNVERIFIED", "attemptedAt": None, "beforeAttempt": True}]}
        pending.pop().fulfill(json={"success": True, "data": finished})
        expect(running).to_have_count(0)
        if platform == "candidates":
            expect(page.locator("#queue-scope")).to_contain_text("未进入发送步骤")
            expect(page.locator("#queue-scope")).not_to_contain_text("对照聊天")
        else:
            expect(button(page, "按规则重新找岗并发起沟通")).to_be_enabled()

    # A failed read is not evidence that a running non-BOSS queue has stopped.
    stops = []

    def stop_queue(route):
        assert route.request.method == "POST"
        stops.append(route.request.url)
        status.update(busy=False, running=False, activeQueueLabel="")
        route.fulfill(json={"success": True, "message": "已请求停止"})

    page.route(origin + "/api/match/run-all/stop", stop_queue)
    page.goto(origin + "/candidates?platform=liepin")
    stop = button(page, "全部停止")
    expect(stop).to_be_visible()
    page.route(origin + "/api/match/schedule", lambda route: route.fulfill(status=503, json={}), times=1)
    page.clock.fast_forward(5100)
    expect(page.get_by_text("暂时无法读取任务进度", exact=False)).to_be_visible()
    expect(page.get_by_text("模拟慢任务", exact=False)).to_have_count(0)
    expect(button(page, "按规则重新找岗并发起沟通")).to_be_disabled()
    expect(stop).to_be_enabled()
    stop.click()
    expect(stop).to_have_count(0)
    assert stops == [origin + "/api/match/run-all/stop"]

    # The global queue reaches BOSS after this tab opens. A slow in-flight risk
    # read may return its old zero after the run; the terminal capacity must win.
    platform = "boss"
    start = button(page, rule_action(platform))
    phase = "queued"
    late_quota = []
    status.update(busy=True, running=False, activeQueueLabel="其他平台正在处理")

    def boss_status(route):
        assert route.request.method == "GET"
        last_run = {"mode": "selected", "finishedAt": 1766894400000, "inspected": 5, "details": 5, "filtered": 2,
                    "eligible": 3, "initiated": 3, "imageConfirmed": 1, "reasons": {"已关闭": 2}}
        route.fulfill(json={"isRunning": phase == "active", "lastRun": last_run if phase == "done" else None})

    def quota(route):
        assert route.request.method == "GET"
        if phase == "active":
            late_quota.append(route)
        elif phase == "finishing" and status["busy"]:
            route.fulfill(json={"data": {"remainingCardClicks": 8, "remainingDeliveries": 0,
                                         "healthLevel": "caution", "healthSummary": "末岗临时占位", "deliveryRetryAt": 0}})
        else:
            route.fulfill(json={"data": {"remainingCardClicks": 7 if phase == "done" else 12,
                                         "remainingDeliveries": 8, "activeAlert": False}})

    page.route(origin + "/api/boss/status", boss_status)
    page.route(origin + "/api/risk/status", quota)
    page.goto(origin + "/boss")
    capacity = page.get_by_label("BOSS 可用额度")
    expect(capacity).to_contain_text("剩余 12 次")
    expect(page.get_by_text("其他平台正在处理", exact=False)).to_be_visible()
    expect(button(page, "停止投递")).to_have_count(0)
    page.locator("#keywords").fill("只保留在表单的关键词")
    phase = "active"
    status.update(activeQueueLabel="进入 BOSS")
    page.clock.fast_forward(5100)
    expect(button(page, "停止投递")).to_be_visible()
    assert len(late_quota) == 1
    phase = "done"
    status.update(busy=False, activeQueueLabel="")
    page.clock.fast_forward(5100)
    expect(button(page, "停止投递")).to_have_count(0)
    expect(page.get_by_text("上次 BOSS 任务 · 勾选沟通", exact=True)).to_be_visible()
    expect(page.get_by_text("发起沟通 3 · 图片确认 1", exact=True)).to_be_visible()
    late_quota.pop().fulfill(json={"data": {"remainingCardClicks": 0, "remainingDeliveries": 0}})
    expect(capacity).to_contain_text("剩余 7 次")
    page.clock.fast_forward(8100)
    expect(capacity).to_contain_text("剩余 7 次")
    expect(page.locator("#keywords")).to_have_value("只保留在表单的关键词")
    assert len(stops) == 1

    # If the last hold is cleared while the schedule GET is in flight, the
    # candidate page must not retain a stale zero without a retry timestamp.
    phase = "finishing"
    status.update(busy=True, activeQueueLabel="最后一岗处理中")
    page.goto(origin + "/candidates?platform=boss")
    expect(stop).to_be_visible()
    expect(capacity).to_contain_text("末岗临时占位")
    delayed = True
    with page.expect_request(origin + "/api/match/schedule"):
        page.clock.fast_forward(5100)
    page.clock.fast_forward(5100)
    assert len(pending) == 1
    delayed = False
    phase = "done"
    status.update(busy=False, activeQueueLabel="")
    pending.pop().fulfill(json={"success": True, "data": status})
    expect(stop).to_have_count(0)
    expect(capacity).to_contain_text("剩余 7 次")
    expect(capacity).not_to_contain_text("末岗临时占位")
    expect(button(page, "按规则重新找岗并发起沟通")).to_be_enabled()

    # On a fresh tab neither status endpoint need ever see the active task.
    # An older zero without a retry time must be reconciled, not guessed away.
    idle_reads = []
    held_quota = []
    zero = {"remainingCardClicks": 8, "remainingDeliveries": 0, "deliveryRetryAt": 0,
            "healthLevel": "caution", "healthSummary": "末岗临时占位"}

    def idle_quota(route):
        assert route.request.method == "GET"
        idle_reads.append(route.request.url)
        if len(idle_reads) == 2:
            held_quota.append(route)
        else:
            route.fulfill(json={"data": zero})

    page.route(origin + "/api/risk/status", idle_quota)
    for refresh, recovered in (("open", True), ("focus", False), ("focus", True), ("open", False)):
        idle_reads.clear()
        delayed = True
        if refresh == "open":
            page.goto(origin + "/boss")
        else:
            # The previous idle schedule remains on screen until this focus GET finishes.
            with page.expect_request(origin + "/api/match/schedule"):
                page.evaluate("window.dispatchEvent(new Event('focus'))")
        expect(capacity).to_contain_text("末岗临时占位")
        page.clock.fast_forward(1000)
        assert len(pending) == 1 and len(idle_reads) == 1
        delayed = False
        with page.expect_request(origin + "/api/risk/status", timeout=3000):
            pending.pop().fulfill(json={"success": True, "data": status})
        expect(start).to_be_disabled()
        assert len(held_quota) == 1
        held_quota.pop().fulfill(json={"data": {"remainingCardClicks": 7, "remainingDeliveries": 7}
                                     if recovered else dict(zero, healthSummary="仍需核实额度")})
        expect(capacity).to_contain_text("剩余 7 次" if recovered else "仍需核实额度")
        page.clock.fast_forward(21000)
        if recovered:
            expect(start).to_be_enabled()
            expect(capacity).not_to_contain_text("末岗临时占位")
        else:
            expect(start).to_be_disabled()
        assert len(idle_reads) == 2
    page.unroute(origin + "/api/risk/status", idle_quota)

    # A partial delivery limit cannot clear an existing card limit or takeover.
    preview = button(page, "抓岗预览（AI 可选，不投递）")
    refresh_status = button(page, "刷新任务状态")
    for alert in (False, True):
        restricted = {"remainingCardClicks": 8 if alert else 0, "remainingDeliveries": 5, "activeAlert": alert}
        page.route(origin + "/api/risk/status",
                   lambda route, _request, data=restricted: route.fulfill(json={"data": data}), times=1)
        page.goto(origin + "/boss")
        expect(capacity).to_contain_text("接管" if alert else "详情额度已用完")
        expect(preview).to_be_disabled()
        page.route(origin + "/api/risk/status",
                   lambda route: route.fulfill(json={"data": {"remainingDeliveries": 0}}), times=1)
        with page.expect_response(origin + "/api/risk/status"):
            refresh_status.click()
        page.clock.fast_forward(1000)
        expect(capacity).to_contain_text("接管" if alert else "剩余 0 次")
        expect(start).to_be_disabled()
        expect(preview).to_be_disabled()
        if alert:
            # Counts alone do not acknowledge the previously reported takeover.
            page.route(origin + "/api/risk/status", lambda route: route.fulfill(json={"data": {
                "remainingCardClicks": 7, "remainingDeliveries": 8}}), times=1)
            with page.expect_response(origin + "/api/risk/status"):
                refresh_status.click()
            page.clock.fast_forward(1000)
            expect(capacity).to_contain_text("接管")
            expect(start).to_be_disabled()
            expect(preview).to_be_disabled()
        refresh_status.click()
        expect(capacity).to_contain_text("剩余 7 次")
        expect(preview).to_be_enabled()
        expect(start).to_be_enabled()

    # Both authoritative reads have confirmed the operation. A slow optional
    # profile must not disable the stop control while the user needs it.
    platform = "liepin"
    held_profiles = []
    commands = []
    wait_for_exit = False

    def command(route):
        assert route.request.method == "POST"
        action = urlsplit(route.request.url).path.rsplit("/", 1)[1]
        commands.append(action)
        status.update(busy=action == "start" or wait_for_exit, activeQueueLabel="仅模拟平台任务" if action == "start" else "")
        route.fulfill(json={"success": True, "message": "已受理"})

    page.route(origin + "/api/liepin/status", lambda route: route.fulfill(json={
        "isRunning": status["busy"], "isStopping": wait_for_exit and status["busy"]}))
    page.route(origin + "/api/liepin/start", command)
    page.route(origin + "/api/liepin/stop", command)
    page.goto(origin + "/liepin")
    start = button(page, "按规则重新找岗并发起沟通")
    expect(start).to_be_enabled()
    page.route(origin + "/api/match/profile", lambda route: held_profiles.append(route), times=1)
    page.once("dialog", lambda dialog: dialog.accept())
    with page.expect_request(origin + "/api/match/profile"):
        start.click()
    expect(page.get_by_text("仅模拟平台任务", exact=False)).to_be_visible()
    stop_platform = button(page, "停止投递")
    expect(stop_platform).to_be_enabled(timeout=3000)
    stop_platform.click()
    expect(start).to_be_enabled()
    assert commands == ["start", "stop"] and len(held_profiles) == 1
    held_profiles.pop().fulfill(json={"success": True, "data": {"minScore": 70, "versions": []}})
    expect(stop_platform).to_have_count(0)

    # The platform confirms running before the global schedule responds.
    # Stop must work now, exactly once; neither an old GET nor a late receipt
    # can enable a second start while the new schedule is still unconfirmed.
    delayed = True
    page.once("dialog", lambda dialog: dialog.accept())
    with page.expect_request(origin + "/api/match/schedule"):
        start.click()
    expect(stop_platform).to_be_enabled(timeout=3000)
    assert len(pending) == 1
    old_progress = pending.pop()
    held_stop = []

    def switch_tabs_while_stopping():
        def analysis_progress(route):
            assert route.request.method == "GET"
            route.fulfill(json={"success": True, "data": status})

        page.route(origin + "/api/match/schedule", analysis_progress)
        with page.expect_response(origin + "/api/match/schedule"):
            page.get_by_role("tab", name="投递分析").click()
        expect(stop_platform).to_have_count(0)
        page.get_by_role("tab", name="平台配置").click()
        expect(stop_platform).to_be_disabled()
        page.unroute(origin + "/api/match/schedule", analysis_progress)

    page.route(origin + "/api/liepin/stop", lambda route: held_stop.append(route), times=1)
    with page.expect_request(origin + "/api/liepin/stop"):
        stop_platform.click()
    expect(stop_platform).to_be_disabled()
    assert len(held_stop) == 1
    switch_tabs_while_stopping()
    wait_for_exit = True
    with page.expect_request(origin + "/api/match/schedule"), page.expect_response(origin + "/api/liepin/status"):
        command(held_stop.pop())
    expect(button(page, "刷新任务状态")).to_be_enabled()
    expect(stop_platform).to_be_disabled()
    switch_tabs_while_stopping()
    stop_platform.evaluate("button => button.click()")
    with page.expect_response(origin + "/api/liepin/status"):
        page.clock.fast_forward(4100)
    expect(stop_platform).to_be_disabled()
    status.update(busy=False)
    page.clock.fast_forward(4100)
    expect(start).to_be_visible()
    expect(start).to_be_disabled()
    old_progress.fulfill(json={"success": True, "data": dict(status, busy=True, activeQueueLabel="过期运行进度")})
    assert len(pending) == 1
    delayed = False
    pending.pop().fulfill(json={"success": True, "data": status})
    expect(start).to_be_enabled()
    expect(page.get_by_text("过期运行进度", exact=False)).to_have_count(0)
    status.update(busy=True)
    wait_for_exit = False
    page.evaluate("window.dispatchEvent(new Event('focus'))")
    expect(stop_platform).to_be_enabled()
    # A reload loses all local state. The worker's stop signal must still win,
    # and a new run can be stopped even if polling missed the intervening idle.
    wait_for_exit = True
    page.reload()
    expect(stop_platform).to_be_disabled()
    expect(stop_platform).to_contain_text("正在停止")
    wait_for_exit = False
    page.clock.fast_forward(4100)
    expect(stop_platform).to_be_enabled()
    assert commands == ["start", "stop", "start", "stop"]


def check_posting_choices(page, helpers, origin, pictures):
    """An exclusion targets a posting, never the employer. Only a confirmed receipt offers undo."""
    button = helpers["button"]
    care = {"revision": 0, "archived": False, "excluded": False, "canExclude": True, "commuteMinutes": 28,
            "answers": {}, "matched": 1, "requested": 1, "stale": False,
            "conditions": {"month13": {"state": "YES", "source": "SALARY", "evidence": "20-35K·13薪"}}}
    row = {"id": 901, "platform": "boss", "jobName": "前线部署工程师", "companyName": "青岚科技",
           "salary": "20-35K·13薪", "location": "深圳 · 1-3 年 · 本科", "score": 86, "decision": "MATCH",
           "jobUrl": "https://www.zhipin.com/job_detail/fixture_one.html", "jdSource": "DETAIL",
           "jdSummary": "负责企业应用的现场实施、接口联调和流程自动化。", "delivered": 0,
           "matchedEvidence": "企业应用交付、数据迁移、接口联调", "missingSkills": "跨部门交付的量化成果",
           "resumeLabel": "应用开发工程师", "care": care,
           "companyBrief": {"riskLevel": "LOW", "riskScore": 0, "stance": "NONE", "scale": "100-499 人"},
           "bossFacts": {"activity": "刚刚活跃", "observedAt": "2026-12-22T09:42:00", "closed": False},
           "radar": {"roundId": 6, "observedAt": "2026-12-22T09:42:00", "lastOpenAt": "2026-12-22T09:42:00",
                     "kind": "REPEAT"}, "deliveryReview": {"revision": "a" * 64, "message": "合成问候"}}
    other = dict(row, id=902, jobName="数据应用工程师", score=82, salary="18-28K", missingSkills=None,
                 jobUrl="https://www.zhipin.com/job_detail/fixture_two.html", companyBrief=None, radar=None, bossFacts=None,
                 care=dict(care, commuteMinutes=None, requested=0, matched=0, conditions={}))
    unknown = dict(other, id=903, jobName="待核实岗位", decision="NO_AI", score=0, jobUrl=None, deliveryReview=None,
                   care=dict(other["care"], canExclude=False))
    aged = dict(other, id=904, jobName="过期岗位", deliveryReview=None,
                care=dict(other["care"], canExclude=False, stale=True))
    writes, queries = [], []

    def query(route):
        assert route.request.method == "GET"
        params = parse_qs(urlsplit(route.request.url).query)
        queries.append(params)
        lane = params["lane"][0]
        if lane == "EXCLUDED":
            assert not {"prefer", "strict", "commuteMax", "q", "decision", "minScore", "signal", "radar"} & params.keys()
        if lane in ("ARCHIVED", "EXCLUDED"):
            items = [row] if care["excluded"] else []
        elif lane == "VERIFY":
            items = [unknown]
        elif lane == "STALE":
            items = [aged]
        else:
            items = [other] if care["excluded"] else [row, other]
        route.fulfill(json={"success": True, "items": items, "total": len(items), "page": 1, "minScore": 70})

    def update(route):
        body = route.request.post_data_json
        assert route.request.method == "PUT" and body == {"revision": care["revision"], "excluded": not care["excluded"]}
        writes.append(body)
        if len(writes) == 1:
            return route.fulfill(status=409, json={"success": False})
        if len(writes) == 2:
            return route.fulfill(json={"success": True, "care": care})  # stale reply, not a receipt
        care.update(revision=care["revision"] + 1, archived=body["excluded"], excluded=body["excluded"])
        route.fulfill(json={"success": True, "care": care})

    page.route(origin + "/api/match/candidates?*", query)
    page.route(origin + "/api/match/candidates/901/exclusion", update)
    page.add_init_script("""localStorage.setItem('theme','light');
        localStorage.setItem('getjob.candidate-preferences.v1', JSON.stringify({keys:['month13'], strict:true, commuteMax:null}))""")
    page.set_viewport_size({"width": 1440, "height": 950})
    page.goto(origin + "/candidates")
    item = page.locator("#candidate-card-901")
    second = page.locator("#candidate-card-902")
    lanes = page.get_by_role("group", name="岗位去向")
    expect(item.get_by_text("86 分", exact=True)).to_be_visible()
    assert queries[-1]["strict"] == ["true"]
    expect(item.get_by_text("可核对投递", exact=True)).to_be_visible()
    expect(item.get_by_text("核对简历是否体现：跨部门交付的量化成果", exact=True)).to_be_visible()
    expect(item.get_by_text("本机风险分", exact=False)).not_to_be_visible()
    for value in ("符合 1/1", "28 分钟", "低风险", "刚刚活跃", "2026-12-22"):
        expect(item.get_by_text(value, exact=True)).to_be_visible()
    expect(second.get_by_text("待核实", exact=True)).to_have_count(5)
    for theme, width in (("light", 1440), ("dark", 1440), ("dark", 390), ("light", 390), ("light", 320)):
        page.set_viewport_size({"width": width, "height": 960})
        if page.locator("html").evaluate("el => el.classList.contains('dark')") != (theme == "dark"):
            page.evaluate("localStorage.setItem('theme', '" + theme + "')")
            button(page, "切换深色主题" if theme == "dark" else "切换浅色主题").click()
        page.wait_for_function("dark => document.documentElement.classList.contains('dark') === dark", arg=theme == "dark")
        helpers["assert_width"](page)
        assert item.evaluate("el => el.scrollWidth <= el.clientWidth + 1")
        if pictures:
            item.screenshot(path=pictures / f"decision-{theme}-{width}.png", animations="disabled")
    page.set_viewport_size({"width": 1280, "height": 960})
    item.locator("summary").filter(has_text="展开依据").press("Enter")
    expect(item.get_by_text("本机风险分 0", exact=False)).to_be_visible()
    expect(item.get_by_text("最近明确在招", exact=False)).to_be_visible()
    expect(item.get_by_text("HR 采集时：刚刚活跃")).to_be_visible()
    if pictures:
        item.screenshot(path=pictures / "decision-evidence.png", animations="disabled")
    item.locator("summary").filter(has_text="收起依据").click()
    skip = button(item, "不投此岗")
    for error in ("岗位或任务状态已变化", "未能确认修改结果"):
        skip.click()
        expect(page.get_by_role("alert").filter(has_text=error)).to_be_visible()
        expect(button(page, "撤销")).to_have_count(0)
        expect(item).to_be_visible()
        button(page, "关闭岗位提示").click()
    item.get_by_role("checkbox").check()
    second.get_by_role("checkbox").check()
    skip.click()
    expect(item).to_have_count(0)
    expect(second.get_by_role("checkbox")).to_be_checked()
    button(page, "撤销").click()
    expect(item.get_by_role("checkbox")).not_to_be_checked()
    expect(second.get_by_role("checkbox")).to_be_checked()
    button(page, "关闭岗位提示").click()
    skip.click()
    expect(item).to_have_count(0)
    page.reload()
    expect(second).to_be_visible()
    expect(item).to_have_count(0)
    button(lanes, "已归档").click()
    button(page.get_by_role("group", name="归档范围"), "不再投递").click()
    expect(button(item, "恢复此岗")).to_be_visible()
    expect(item.get_by_role("checkbox")).to_have_count(0)
    expect(button(page, "清空当前池")).to_have_count(0)
    assert queries[-1]["lane"] == ["EXCLUDED"] and exported_row(page)["状态"] == "不再投递"
    button(item, "核实岗位条件", False).click()
    expect(page.get_by_role("dialog").get_by_text("此岗已设为不再投递", exact=False)).to_be_visible()
    expect(page.get_by_label("手动归档此岗位", exact=False)).to_have_count(0)
    button(page.get_by_role("dialog"), "取消").click()
    button(item, "恢复此岗").click()
    expect(item).to_have_count(0)
    button(lanes, "可核对投递").click()
    expect(item).to_be_visible()
    assert queries[-1]["strict"] == ["true"] and care["revision"] == 4
    button(lanes, "需核实").click()
    expect(button(page, "不投此岗")).to_have_count(0)
    button(page, "仅可普通归档").click()
    expect(page.get_by_role("dialog").get_by_text("岗位编号不可靠", exact=False)).to_be_visible()
    button(page.get_by_role("dialog"), "取消").click()
    button(lanes, "长期未观察").click()
    aged_card = page.locator("#candidate-card-904")
    expect(aged_card.get_by_role("checkbox")).to_have_count(0)
    button(aged_card, "仅可普通归档").click()
    expect(page.get_by_role("dialog").get_by_text("长期未观察，只能普通归档", exact=False)).to_be_visible()
    expect(page.get_by_role("dialog").get_by_text("岗位编号不可靠", exact=False)).to_have_count(0)
    assert len(writes) == 6
    page.evaluate("localStorage.removeItem('getjob.candidate-preferences.v1')")
    print("Posting choices: evidence, themes, narrow screens, conflicts, undo, persistence, filters and fallback passed")


def check_preferences(page, helpers, origin, pictures):
    button = helpers["button"]
    care = {"revision": 0, "answers": {}, "archived": False, "stale": False, "commuteMinutes": None,
            "conditions": {"rest": {"source": "SUMMARY", "state": "YES", "evidence": "周末双休"},
                           "bonus": {"source": "AI", "state": "VERIFY", "evidence": "仅在匹配说明中出现，待核实"},
                           "fund": {"source": "SUMMARY", "state": "NO", "evidence": "公积金：不缴纳"},
                           "lunch": {"source": "SUMMARY", "state": "VERIFY", "evidence": "午休：看情况"},
                           "annual": {"source": "SUMMARY", "state": "NO", "evidence": "年假：0天"},
                           "remote": {"source": "MIXED", "state": "CONFLICT", "evidence": "远程办公：是 / 远程办公：否"},
                           "month14": {"source": "SALARY", "state": "YES", "evidence": "15-20K·14薪"}}}
    row = {"id": 993, "companyName": "星云合成", "jobName": "运营分析师", "platform": "liepin", "salary": "15-20K·14薪",
           "jobUrl": "https://www.liepin.com/job/993.shtml", "jdSummary": "周末双休", "score": 85, "decision": "MATCH",
           "benefitTags": "旧年终奖,房补,住房公积金,年假,午休,可远程办公", "delivered": 0, "deliveryReview": {"revision": "c" * 64}}
    searches, writes = [], []

    def query(route):
        params = parse_qs(urlsplit(route.request.url).query)
        searches.append(params)
        lane = params["lane"][0]
        matched = 1 if "prefer" in params else 0
        requested = 3 if "prefer" in params else 0
        if "prefer" in params and care["commuteMinutes"] is not None:
            matched += 1
        visible = lane == "ALL" or lane == ("ARCHIVED" if care["archived"] else "READY")
        items = [dict(row, care=dict(care, requested=requested, matched=matched))] if visible else []
        route.fulfill(json={"success": True, "items": items, "page": 1, "total": len(items), "minScore": 70})

    def save(route):
        assert route.request.method == "PUT"
        body = route.request.post_data_json
        writes.append(body)
        if len(writes) == 1:
            return route.fulfill(status=409, json={"success": False})
        assert body["revision"] == care["revision"]
        care.update(body)
        if body["answers"].get("bonus") is False:
            care["conditions"]["bonus"] = {"source": "USER", "state": "NO", "evidence": "本人已排除"}
        care["revision"] += 1
        route.fulfill(json={"success": True, "care": care})

    page.route(origin + "/api/match/candidates?*", query)
    page.route(origin + "/api/match/candidates/993/care", save)
    page.set_viewport_size({"width": 1440, "height": 960})
    page.goto(origin + "/candidates")
    lanes = page.get_by_role("group", name="岗位去向")
    expect(button(lanes, "可核对投递")).to_have_attribute("aria-pressed", "true")
    expect(page.get_by_label("选择 星云合成 · 运营分析师")).to_be_visible()
    assert searches[-1]["lane"] == ["READY"]
    button(page, "我在意的条件").click()
    dialog = page.get_by_role("dialog")
    button(dialog, "周末双休").click()
    button(dialog, "年终奖").click()
    dialog.get_by_label("单程通勤上限").fill("361")
    expect(dialog.get_by_role("alert")).to_contain_text("0–360")
    dialog.get_by_label("单程通勤上限").fill("35")
    if pictures:
        page.screenshot(path=pictures / "preferences.png", animations="disabled")
    with page.expect_response("**/api/match/candidates?*"):
        button(dialog, "应用 3 项条件").click()
    expect(button(page, "符合 1/3", False)).to_be_visible()
    page.reload()
    expect(button(page, "符合 1/3", False)).to_be_visible()
    assert searches[-1]["commuteMax"] == ["35"] and searches[-1]["prefer"] == ["rest,bonus"]
    button(page, "符合 1/3", False).click()
    expect(dialog.get_by_text("待核实 · 匹配说明")).to_be_visible()
    expect(dialog.get_by_text("符合 · 平台摘要")).to_be_visible()
    for status, raw in (("不符", "公积金：不缴纳"), ("不符", "年假：0天"),
                        ("待核实", "午休：看情况"), ("说法不一", "远程办公：是 / 远程办公：否")):
        expect(dialog.locator("p").filter(has_text=raw)).to_contain_text(status)
    expect(button(dialog, "复制待核实问题")).to_be_visible()
    dialog.get_by_label("我的单程通勤 · 分钟").fill("26")
    dialog.get_by_label("核实年终奖").select_option("false")
    if pictures:
        page.screenshot(path=pictures / "conditions.png", animations="disabled")
    dialog.get_by_label("手动归档此岗位", exact=False).check()
    button(dialog, "保存并归档").click()
    expect(dialog.get_by_role("alert")).to_contain_text("未覆盖")
    assert writes[0] == {"revision": 0, "answers": {"bonus": False}, "archived": True, "commuteMinutes": 26}
    expect(dialog.get_by_label("我的单程通勤 · 分钟")).to_have_value("26")
    button(dialog, "保存并归档").click()
    expect(button(page, "查看全部记录")).to_be_visible()
    button(lanes, "已归档").click()
    expect(button(page, "查看与恢复", False)).to_be_visible()
    expect(page.get_by_label("选择 星云合成 · 运营分析师")).to_have_count(0)
    assert exported_row(page)["福利标签"] == "周末双休、至少 14 薪"
    markdown = download(page, "MD")
    assert "周末双休、至少 14 薪" in markdown
    assert not any(text in markdown for text in ("年终奖", "房补", "住房公积金", "年假", "午休", "可远程办公", "26 分钟"))
    page.set_viewport_size({"width": 390, "height": 844})
    button(page, "查看与恢复", False).click()
    helpers["assert_width"](page)
    assert dialog.evaluate("el => el.scrollWidth <= el.clientWidth + 1")
    dialog.get_by_label("手动归档此岗位", exact=False).uncheck()
    button(dialog, "保存并恢复").click()
    expect(button(page, "查看全部记录")).to_be_visible()
    button(lanes, "可核对投递").click()
    expect(page.get_by_label("选择 星云合成 · 运营分析师")).to_be_visible()
    assert len(writes) == 3 and writes[-1]["revision"] == 1 and not writes[-1]["archived"]
    button(page, "我在意的条件", False).click()
    dialog.get_by_label("只看全部明确满足的岗位").check()
    with page.expect_response("**/api/match/candidates?*"):
        button(dialog, "应用 3 项条件").click()
    assert searches[-1]["strict"] == ["true"]
    page.goto(origin + "/candidates?candidateId=993")
    expect(page.get_by_text("正在核对候选 #993", exact=False)).to_be_visible()
    expect(button(page, "核实岗位条件", False)).to_be_visible()
    assert "prefer" not in searches[-1] and searches[-1]["lane"] == ["ALL"]
    page.evaluate("localStorage.removeItem('getjob.candidate-preferences.v1')")
    # 全量导出按钮只在超过 25 条时显示，不能用当前页冒充跨页结果。
    def export_pages(route):
        params = parse_qs(urlsplit(route.request.url).query)
        assert route.request.method == "GET" and params["page"] == ["1"]
        size = int(params["size"][0])
        items = [dict(row, id=1001 + i, jobName=f"合成岗位 {i + 1}", care=dict(care, matched=0, requested=0))
                 for i in range(min(size, 26))]
        route.fulfill(json={"success": True, "page": 1, "minScore": 70, "items": items, "total": 26})

    page.route(origin + "/api/match/candidates?*", export_pages)
    page.goto(origin + "/candidates")
    with page.expect_download() as file:
        button(page, "导出全部 CSV").click()
    exported = file.value.path().read_text(encoding="utf-8-sig")
    records = list(csv.DictReader(StringIO(exported)))
    assert len(records) == 26 and records[-1]["岗位"] == "合成岗位 26"
    assert all(record["福利标签"] == "周末双休、至少 14 薪" for record in records)
    assert not any(text in exported for text in ("年终奖", "房补", "住房公积金", "年假", "午休", "可远程办公", "26 分钟"))
    print("Conditions: preference persistence, evidence, export, minutes, conflict, archive, restore and direct links passed")


def check_upgrades(page, helpers, origin, pictures):
    button = helpers["button"]
    item = {"id": 820, "companyName": "云杉示例", "jobName": "供应链分析师", "platform": "boss", "salary": "20-25K",
            "location": "上海", "jdSummary": "负责库存周转与 SQL 报表", "jdSource": "DETAIL", "score": 91,
            "decision": "MATCH", "delivered": 0, "updatedAt": "2026-12-01T10:00:00", "createdAt": "2026-11-28T09:00:00",
            "radar": {"roundId": 9, "kind": "CHANGED", "previousSalary": "18-20K", "recordedSalary": "20-25K",
                      "observedAt": "2026-12-01T10:00:00", "previousJd": "仅负责 SQL 报表",
                      "recordedJd": "负责库存周转与 SQL 报表", "repostOf": 514},
            "matchedEvidence": "这里是只能揭晓后看到的依据"}
    summary = {"id": 9, "newCount": 0, "observed": 1, "changed": 1, "repeated": 0, "closed": 0,
               "uncertain": 0, "reposts": 1, "actions": 0, "recent": [{"id": 9, "startedAt": "2026-12-01T10:00:00"}]}
    requests, jev_calls, awaiting_review = [], [], []
    policy = {"minScore": 85, "maxCardClicksPerHour": 20, "previewReserve": 0}

    def pool(route):
        requests.append(parse_qs(urlsplit(route.request.url).query))
        if requests[-1].get("roundId") == ["8"]:
            return route.fulfill(status=409, json={"success": False, "message": "过期"})
        route.fulfill(json={"success": True, "items": [item], "page": 1, "total": 1, "minScore": 85, "round": summary})

    def profile(route):
        if route.request.method == "PUT":
            assert route.request.post_data_json == {"previewReserve": 3}
            policy.update(previewReserve=3)
        route.fulfill(json={"success": True, "data": policy})

    def jev(route):
        step = route.request.url.rsplit("/", 1)[1]
        jev_calls.append(step)
        if step == "status":
            return route.fulfill(json={"available": True})
        data = route.request.post_data_json
        state = {"title": item["jobName"], "jd": item["jdSummary"], "criteria": "合成技能 SQL"}
        if step == "preview":
            return route.fulfill(json={"preview": state})
        assert data == {"confirmed": True, "candidateId": 820, "preview": state, "criteria": state["criteria"]}
        answers = {k: {"choice": choice, "confidence": 0.9} for k, choice in
                   {"duties": "strong", "skills": "partial", "employment": "risk", "clarity": "clear"}.items()}
        awaiting_review.append((route, {"answers": answers, "score": 80, "difference": -11, "verify": True}))

    page.route(origin + "/api/match/candidates?*", pool)
    page.route(origin + "/api/match/profile", profile)
    page.route(origin + "/api/match/jev/*", jev)
    page.route(origin + "/api/risk/status", lambda route: route.fulfill(json={"data": {
        "remainingCardClicks": 3, "remainingDeliveries": 9, "todayDelivered": 0, "dailyLimit": 20}}))
    page.goto(origin + "/candidates?platform=boss&radar=ROUND")
    radar = page.get_by_role("region", name="岗位变化雷达")
    expect(button(radar, "本轮观察", False)).to_have_attribute("aria-pressed", "true")
    with page.expect_response("**/api/match/candidates?*"):
        button(radar, "有变化", False).press("Enter")
    with page.expect_response("**/api/match/candidates?*"):
        page.get_by_label("候选排序").select_option("HR")
    with page.expect_response("**/api/match/candidates?*"):
        page.get_by_label("招聘信号").select_option("ACTIVE")
    assert requests[-1]["radar"] == ["CHANGED"] and requests[-1]["sort"] == ["HR"]
    assert requests[-1]["signal"] == ["ACTIVE"] and requests[-1]["page"] == ["1"]
    page.locator("summary").filter(has_text="展开依据").first.click()
    page.get_by_text("对照本轮 JD 变化").click()
    expect(page.get_by_text("仅负责 SQL 报表", exact=True)).to_be_visible()
    expect(page.get_by_text("疑似重发 · 与更早的", exact=False)).to_be_visible()
    page.get_by_label("BOSS 预留投递复核", exact=False).select_option("3")
    expect(button(page, "BOSS直聘 抓岗预览")).to_be_disabled()
    expect(button(page, "按规则重新找岗并发起沟通")).to_be_enabled()
    expect(page.get_by_text("预览最多再用 0 次", exact=False)).to_be_visible()
    helpers["assert_width"](page)
    if pictures:
        radar.scroll_into_view_if_needed()
        radar.screenshot(path=pictures / "radar.png", animations="disabled")
    summary["recent"].append({"id": 8, "startedAt": "2026-11-30T10:00:00"})
    with page.expect_response("**/api/match/candidates?*"):
        page.get_by_label("候选排序").select_option("SEEN")
    page.get_by_label("观察轮次").select_option("8")
    expect(page.get_by_text("所选轮次已过期或不存在。", exact=False)).to_be_visible()
    with page.expect_response("**/api/match/candidates?*"):
        button(page, "查看最近一轮").press("Enter")
    expect(page.get_by_label("观察轮次")).to_have_value("")
    assert "roundId" not in requests[-1]
    requests.clear()
    fields = ("id", "platform", "jobName", "companyName", "jdSummary", "location", "salary")
    blind = {k: item[k] for k in fields}
    page.route(origin + "/api/match/blind-sample?*", lambda route: route.fulfill(
        json={"success": True, "items": [blind, {**blind, "id": 821}], "total": 2, "page": 1}))
    page.goto(origin + "/candidates?blind=1")
    panel = page.get_by_role("region", name="独立判断")
    expect(panel).to_contain_text("云杉示例")
    assert not requests and not jev_calls
    for phrase in ("原 AI：", "91 分", "AI达标", item["matchedEvidence"]):
        expect(panel).not_to_contain_text(phrase)
    button(panel, "不合适").press("Enter")
    expect(panel).to_contain_text(item["matchedEvidence"])
    assert requests[-1]["candidateId"] == ["820"] and not jev_calls
    button(panel, "Jev 独立复评").click()
    panel.get_by_label("目标职责与已有技能").fill("合成技能 SQL")
    button(panel, "本机预览外发内容").click()
    expect(button(panel, "发送并复评一次")).to_be_disabled()
    panel.get_by_role("checkbox", name="已核对以上内容", exact=False).check()
    with page.expect_request("**/api/match/jev/review"):
        button(panel, "发送并复评一次").click()
    expect(button(panel, "不保存，看下一条")).to_be_disabled()
    route, result = awaiting_review.pop()
    route.fulfill(json=result)
    expect(panel).to_contain_text("独立复评 80 分")
    expect(button(panel, "不保存，看下一条")).to_be_enabled()
    assert jev_calls == ["status", "preview", "review"]
    assert not (helpers["state"](page) or {}).get("comparisons")
    button(panel, "不合适").click()
    button(panel, "仅在本机保存这条对照").click()
    expect(page.get_by_role("region", name="本机对照结果")).to_contain_text("误推 1/1 · 100%")
    entries = helpers["state"](page)["comparisons"]
    assert len(entries) == 1 and entries[0]["vote"] == "no" and entries[0]["second"]["score"] == 80
    assert not any(value in str(entries) for value in ("云杉示例", "库存周转", "合成技能", "供应链分析师"))
    page.set_viewport_size({"width": 390, "height": 844})
    helpers["assert_width"](page)
    if pictures:
        page.screenshot(path=pictures / "comparison-mobile.png", full_page=True, animations="disabled")
    page.reload()
    button(panel, "资料不足").press("Enter")
    expect(panel).to_contain_text("你的盲标：资料不足")
    another = page.context.new_page()
    try:
        another.route(origin + "/other-tab", lambda route: route.fulfill(content_type="text/html", body="<title>local</title>"))
        another.goto(origin + "/other-tab")
        another.evaluate("""key => {
            const data = JSON.parse(localStorage.getItem(key))
            data.comparisons[0].basis = 'employment'
            localStorage.setItem(key, JSON.stringify(data))
        }""", helpers["KEY"])
        button(panel, "值得联系").click()
        button(panel, "仅在本机保存这条对照").click()
        expect(panel.get_by_role("alert")).to_contain_text("对照已变化")
        assert helpers["state"](page)["comparisons"][0]["basis"] == "employment"
    finally:
        another.close()
    page.locator("summary").filter(has_text="核对或移除本机记录").click()
    button(page, "移除这条对照").click()
    expect(page.get_by_role("region", name="本机对照结果")).to_contain_text("已保留 0 条")
    assert not helpers["state"](page)["comparisons"]
    item.update(id=823, platform="51job", delivered=1, jobUrl="https://jobs.51job.com/shanghai/823.html",
                deliveryTrace={"day": "2025-11-01", "kind": "APPLICATION_CLICK", "jdSummary": "库存报表",
                               "jdSource": "CARD", "resumeLabel": "", "resumeVersionId": "", "greetingDraft": ""})
    projection = {k: item[k] for k in ("id", "platform", "jobName", "companyName")}
    projection.update(day="2025-11-01", kind="APPLICATION_CLICK")
    session = {"configured": True, "authorized": False}
    reads = []

    def guard(route):
        if route.request.method == "POST":
            session["authorized"] = route.request.post_data_json["code"] == "isolated-workspace-unlock-" * 2
        route.fulfill(json=session)

    def pending(route):
        reads.append(session["authorized"])
        route.fulfill(status=200 if session["authorized"] else 401, json={"success": True, "items": [projection]})

    page.route(origin + "/api/local-access/session", guard)
    page.route(origin + "/api/match/pending-actions", pending)
    page.goto(origin + "/#verify")
    region = page.get_by_role("region", name="候选操作核对")
    expect(region.get_by_label("本地访问码")).to_be_visible()
    assert not reads
    region.get_by_label("本地访问码").fill("isolated-workspace-unlock-" * 2)
    button(region, "解锁此浏览器").press("Enter")
    page.get_by_role("link", name="查看该候选").click()
    assert reads and all(reads)
    expect(page.get_by_text("正在核对候选 #823", exact=False)).to_be_visible()
    button(page, "转入进度").click()
    page.get_by_role("link", name="回到今天核实").click()
    button(page, "核实操作").click()
    dialog = helpers["dialog"](page)
    button(dialog, "本人核实已发出").click()
    dialog.locator("summary").filter(has_text="登记招聘方消息").click()
    dialog.get_by_label("脱敏消息（可选）").fill("请发一份最新简历，合成私有原话不应保存")
    helpers["expect_selected"](dialog.get_by_label("核对消息分类"), "resume")
    button(dialog, "确认关联消息").click()
    expect(dialog.get_by_role("list", name="招聘方消息记录")).to_contain_text("索要简历")
    assert "合成私有原话" not in str(helpers["state"](page))
    helpers["close"](page)
    tasks = page.get_by_role("list", name="今日必跟进岗位列表")
    expect(tasks.get_by_role("listitem").filter(has_text="云杉示例")).to_have_count(1)
    expect(tasks).to_contain_text("待回复 · 索要简历")
    expect(tasks.get_by_role("listitem").filter(has_text="云杉示例")).not_to_contain_text("结果待核实")
    helpers["assert_width"](page)
    if pictures:
        tasks.screenshot(path=pictures / "inbox.png", animations="disabled")
    button(page, "处理首条消息").press("Enter")
    button(dialog, "撤回登记").click()
    button(dialog, "保留消息").click()
    expect(dialog.get_by_role("list", name="招聘方消息记录")).to_be_visible()
    button(dialog, "撤回登记").press("Enter")
    button(dialog, "确认撤回消息").click()
    expect(dialog.get_by_role("list", name="招聘方消息记录")).to_have_count(0)
    helpers["close"](page)
    expect(tasks).not_to_contain_text("待回复 · 索要简历")
    assert helpers["state"](page)["manualActions"][0]["result"] == "confirmed"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--screenshots", type=Path, help="Capture fictional candidate data only.")
    args = parser.parse_args()
    if args.screenshots:
        args.screenshots.mkdir(parents=True, exist_ok=True)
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
        elif parts.path == "/api/match/schedule":
            route.fulfill(json={"success": True, "data": {
                "enabled": False, "platforms": ["boss", "liepin", "51job", "zhilian"],
                "timesText": "09:30", "dailyLimit": 20, "mode": "scan", "weekdaysOnly": True,
                "todayDeliveredCount": 0, "remainingToday": 20, "deliverySlots": 20,
                "deliveryBlockedReason": None, "previewBlockedReason": None,
                "busy": False, "running": False, "scheduleRevision": "fixture-revision"}})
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
            expect(page.locator(".app-page-header h1")).to_have_text("AI 求职助理工作台")
            expect(page.get_by_placeholder("如：后端 / AI 应用开发工程师")).to_have_value("产品分析师")
            expect(page.get_by_label("快速带入候选总池岗位")).to_have_value("402")
            check_copilot(page, helpers, origin)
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
            manual = context.new_page()
            manual.on("pageerror", lambda error: errors.append(str(error)))
            check_no_ai(manual, helpers, origin, args.screenshots)
            manual.close()
            late = context.new_page()
            late.on("pageerror", lambda error: errors.append(str(error)))
            check_late_pool_refresh(late, helpers, origin)
            late.close()
            policy = context.new_page()
            policy.on("pageerror", lambda error: errors.append(str(error)))
            check_current_policy(policy, helpers, origin, args.screenshots)
            policy.close()
            review = context.new_page()
            review.on("pageerror", lambda error: errors.append(str(error)))
            check_boss_review(review, helpers, origin)
            check_closure(review, helpers, recorded, origin)
            review.close()
            upgrades = context.new_page()
            upgrades.on("pageerror", lambda error: errors.append(str(error)))
            check_upgrades(upgrades, helpers, origin, args.screenshots)
            upgrades.close()
            delivery = context.new_page()
            delivery.on("pageerror", lambda error: errors.append(str(error)))
            check_delivery_recovery(delivery, helpers, origin)
            delivery.close()
            queue_page = context.new_page()
            queue_page.on("pageerror", lambda error: errors.append(str(error)))
            check_selected_queue(queue_page, helpers, origin, args.screenshots)
            queue_page.close()
            bulk = context.new_page()
            bulk.on("pageerror", lambda error: errors.append(str(error)))
            check_bulk_review(bulk, helpers, origin, args.screenshots)
            bulk.close()
            care = context.new_page()
            care.on("pageerror", lambda error: errors.append(str(error)))
            check_preferences(care, helpers, origin, args.screenshots)
            care.close()
            choices = context.new_page()
            choices.on("pageerror", lambda error: errors.append(str(error)))
            check_posting_choices(choices, helpers, origin, args.screenshots)
            choices.close()
            check_platform_status(page, helpers, origin)
            assert not blocked and not errors, (blocked, errors)
            browser.close()
    finally:
        server.shutdown()
        server.server_close()
        thread.join()
    print("Selection: threshold change and unavailable policy, stale dialog, review payload and platform-only actions passed")
    print("Bulk: explicit blank JD drafts, partial failure, one confirmed batch, separate deferred review and mobile width passed")
    print("Copilot: actual reply count, per-question drafts, stale results, missing score and partial STAR passed")
    print("Candidate pool: drafts, traces, skills, pagination, exports, filters, widths, daily total and sibling follow-up passed")
    print("Platform settings: focus, retry, poll cleanup, unsaved filters and BOSS keyboard selection passed")
    print("Delivery: pending jobs, four platform confirmations, disconnects, stop, schedule preview and stale rules passed")
    print("BOSS: HR, employer signals, quotas, Jev consent, score comparison and read-only closure refresh passed")
    print("Upgrades: radar filters, reserve, blind pairing, explicit local opt-in, exact action handoff and feedback passed")


if __name__ == "__main__":
    main()
