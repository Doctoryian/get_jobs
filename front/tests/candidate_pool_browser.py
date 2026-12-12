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


def main():
    helpers = runpy.run_path(str(Path(__file__).with_name("workspace-browser.py")))
    handler = partial(helpers["StaticExport"], directory=helpers["EXPORT"])
    server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
    thread = Thread(target=server.serve_forever, daemon=True)
    thread.start()
    origin = f"http://127.0.0.1:{server.server_port}"
    blocked = []
    searches = []
    trace = {
        "day": "2026-12-01", "kind": "APPLICATION_CLICK", "resumeLabel": "数据版",
        "resumeVersionId": "v1", "greetingDraft": "当时的草稿", "jdSummary": "当时的招聘要求",
        "jdSource": "CARD",
    }
    job = {
        "id": 401, "companyName": "示例公司", "jobName": "数据分析师", "platform": "51job",
        "benefitTags": "双休,五险一金", "decision": "MATCH", "score": 86, "delivered": 1,
        "jdSource": "CARD", "jdSummary": "最新要求", "deliveryTrace": trace, "resumeLabel": "后改版",
        "jobUrl": "https://jobs.51job.com/shanghai/401.html",
    }

    def route_request(route):
        url = route.request.url
        parts = urlsplit(url)
        if not url.startswith(origin + "/") or route.request.method != "GET":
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
            assert not blocked and not errors, (blocked, errors)
            browser.close()
    finally:
        server.shutdown()
        server.server_close()
        thread.join()
    print("Candidate pool: traces, skills, pagination, CSV/Markdown, filters, unscored state, widths and daily total passed")


if __name__ == "__main__":
    main()
