"""Exercise the built preview JAR and exported UI through real loopback HTTP."""

import argparse
import json
import os
import re
import shutil
import sqlite3
import struct
import subprocess
import time
import uuid
import zlib
from contextlib import closing, contextmanager
from datetime import date, timedelta
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.parse import urlsplit
from zipfile import ZipFile

from playwright.sync_api import expect, sync_playwright

KEY = "get-jobs:workspace:v1"
ADVICE_REQUIREMENTS = "ERP\nPMP 证书"
ADVICE_EXPERIENCE = "维护 SQL 查询\n\n参与 ERP 库存模块上线"
ATTACHMENT_CONTACT = {"fullName": "合成样本用户", "phone": "000-0000-0000", "email": "attachment-fixture@example.invalid"}
ATTACHMENT_EXPERIENCE = "\n".join(["分页样本开始：梳理业务流程", *(
    f"第 {number:02d} 条合成记录：核对库存单据，并按业务流程记录差异。" for number in range(1, 55)
), "分页样本结束：复核所有交接事项"])
SEEKER_TITLE, SEEKER_COMPANY = "数据质量工程师", "示例供应链"
SEEKER_NEXT_TITLE = "数据平台工程师"
SEEKER_DESTINATION = "https://careers.example.invalid/data-quality"
SEEKER_MATCHES = {"boss:101", "zhilian:journey-history"}


def pick(control, value):
    control.click()
    list_id = control.get_attribute("aria-controls")
    listbox = control.page.locator(f'[id="{list_id}"]')
    listbox.locator(f'button[role="option"][data-value="{value}"]').click()


def expect_selected(control, value):
    expect(control).to_have_attribute("data-value", value)


def check_fixture_baseline(database):
    """Independent flat-table filter for this one synthetic task, not the production matcher."""
    with closing(sqlite3.connect(database)) as connection:
        rows = connection.execute("""
            SELECT 'boss:' || id, job_name, location, salary, delivery_status FROM boss_data
            UNION ALL
            SELECT 'zhilian:' || job_id, job_title, location, salary, delivery_status FROM zhilian_data
        """).fetchall()
    qualifying = {}
    for job_id, title, city, salary, status in rows:
        monthly = re.fullmatch(r"(\d+)-\d+K", salary or "")
        if "数据质量" in title and city == "深圳" and monthly and int(monthly[1]) >= 20:
            qualifying[job_id] = status
    assert len(rows) == 6 and set(qualifying) == SEEKER_MATCHES
    assert qualifying["zhilian:journey-history"] == "已投递" and qualifying["boss:101"] != "已投递"


def seed_seeker_history(database):
    with closing(sqlite3.connect(database)) as connection, connection:
        connection.executescript("""
            CREATE TABLE boss_data (
                id INTEGER PRIMARY KEY, job_name TEXT, company_name TEXT, location TEXT, salary TEXT, experience TEXT,
                degree TEXT, job_url TEXT, job_description TEXT, delivery_status TEXT, hr_name TEXT
            );
            CREATE TABLE zhilian_data (
                id INTEGER PRIMARY KEY, job_id TEXT, job_title TEXT, company_name TEXT, location TEXT, salary TEXT,
                experience TEXT, degree TEXT, job_link TEXT, delivery_status TEXT
            );
        """)
        connection.executemany("""
            INSERT INTO boss_data (id,job_name,company_name,location,salary,job_url,job_description,hr_name)
            VALUES (?,?,?,?,?,?,?,?)
        """, [
            (101, SEEKER_TITLE, SEEKER_COMPANY, "深圳", "22-30K", SEEKER_DESTINATION,
             "维护订单校验。\n技能：Java、SQL、Airflow", "synthetic-contact-not-for-import"),
            (102, "数据质量助理", SEEKER_COMPANY, "深圳", "16-18K", None, None, None),
            (103, "数据质量开发", SEEKER_COMPANY, "上海", "22-30K", None, None, None),
            (104, SEEKER_NEXT_TITLE, "示例分析团队", "深圳", "22-30K", None, "技能：SQL、Java", None),
        ])
        connection.executemany("""
            INSERT INTO zhilian_data (id,job_id,job_title,company_name,location,salary,delivery_status)
            VALUES (?,?,?,?,?,?,?)
        """, [
            (1, "journey-history", SEEKER_TITLE, SEEKER_COMPANY, "深圳", "22-30K", "已投递"),
            (2, "journey-noise", "数据质量实习生", SEEKER_COMPANY, "深圳", None, "未投递"),
        ])


@contextmanager
def preview_server(jar, export, java, resume_python=None, seed_history=False):
    with ZipFile(jar) as archive:
        assert "BOOT-INF/classes/com/getjobspreview/LocalPreviewApplication.class" in archive.namelist()
    with TemporaryDirectory(prefix="getjobs-preview-browser-") as folder:
        area = Path(folder)
        shutil.copytree(export, area / "front" / "out")
        database = area / "fixture.sqlite"
        if seed_history:
            seed_seeker_history(database)
            check_fixture_baseline(database)
        code = str(uuid.uuid4())
        env = {key: value for key, value in os.environ.items()
               if not key.upper().startswith(("GETJOBS_", "SPRING_", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS"))}
        env.update(GETJOBS_LOCAL_ACCESS_CODE=code, GETJOBS_PREVIEW_PORT="0",
                   GETJOBS_PREVIEW_DB=str(database),
                   GETJOBS_PREVIEW_TIME_ZONE="Asia/Shanghai", GETJOBS_RESUME_OCR_LANGUAGE="")
        if resume_python:
            env["GETJOBS_RESUME_PYTHON"] = str(resume_python)
        with (area / "server.log").open("wb") as log:
            process = subprocess.Popen([java, "-Dfile.encoding=UTF-8", "-jar", str(jar), "--local-preview"],
                                       cwd=area, env=env, stdout=log, stderr=subprocess.STDOUT,
                                       creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            try:
                end = time.monotonic() + 25
                while time.monotonic() < end and process.poll() is None:
                    output = (area / "server.log").read_text(encoding="utf-8", errors="replace")
                    match = re.search(r"(http://127\.0\.0\.1:\d+)/run-preview", output)
                    if match:
                        yield match[1], code
                        return
                    time.sleep(0.1)
                raise AssertionError("The isolated preview process did not open its loopback address.")
            finally:
                if process.poll() is None:
                    process.terminate()
                    try:
                        process.wait(timeout=6)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait(timeout=6)


def tiny_png():
    def chunk(kind, content):
        return struct.pack(">I", len(content)) + kind + content + struct.pack(">I", zlib.crc32(kind + content))

    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 1, 1, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(b"\x00\x00\x00\x00")) + chunk(b"IEND", b""))


def synthetic_workspace():
    rows = [("ERP 实施顾问", "示例物流", "saved"), ("采购系统专员", "示例零售", "inbox"),
            ("历史岗位", "示例公司", "applied"), ("产品顾问 Offer", "另一家示例公司", "offer"),
            ("交付顾问 Offer", "示例录用公司", "offer")]
    rows.extend((f"用于停止测试的岗位 {number:02d}", "示例团队", "saved") for number in range(1, 9))
    jobs = [
        {"id": str(uuid.uuid4()), "title": title, "company": company, "stage": stage, "source": "manual", "sourceApplied": False,
         "location": "", "salary": "", "workplace": "unknown", "experience": "", "degree": "",
         "skills": ADVICE_REQUIREMENTS if title == "ERP 实施顾问" else "", "description": "",
         "url": "", "createdAt": "2026-01-01T00:00:00.000Z", "appliedOn": "", "followUp": "", "note": "", "resumeId": "", "prep": []}
        for title, company, stage in rows
    ]
    return {"version": 1, "jobs": jobs, "resumes": [], "openings": [], "candidates": [], "searches": [],
            "filters": {"query": "", "exclude": "", "location": "", "source": "any", "stage": "any", "workplace": "any",
                        "minimumK": "", "includeUnknownSalary": False, "order": "newest"},
            "preferences": {"roles": "", "location": "", "skills": "", "minimumK": "", "workplace": "any"}}


def review_revision(page, origin, source_id, original_version, screenshots):
    workspace_url = origin + "/api/local-preview/workspace"
    before = page.request.get(workspace_url).json()
    page.set_viewport_size({"width": 1280, "height": 1000})
    page.reload()
    pick(page.get_by_label("已确认的简历版本"), original_version)
    page.get_by_label("搜索岗位或公司").fill("ERP")
    page.get_by_role("checkbox", name=re.compile("ERP 实施顾问")).check()
    page.get_by_role("button", name="按岗位调整简历").click()
    panel = page.get_by_role("dialog", name="按岗位调整简历")
    expect(panel.get_by_label("岗位要求")).to_have_value(ADVICE_REQUIREMENTS)
    panel.get_by_role("button", name="查看本机对照").click()
    expect(panel.get_by_text("简历有相关表述")).to_be_visible()
    expect(panel.get_by_text("待核实", exact=True)).to_be_visible()
    expect(panel.get_by_text("项目证据：维护 SQL 查询", exact=False)).to_be_visible()
    expect(panel.get_by_text("ERP、SQL", exact=True)).to_be_visible()
    adopt = panel.get_by_role("checkbox", name="采用技能顺序调整")
    save = panel.get_by_role("button", name="另存已核对版本")
    adopt.check()
    expect(save).to_be_disabled()
    panel.get_by_label("岗位要求").fill(ADVICE_REQUIREMENTS + "\nKubernetes")
    expect(save).to_have_count(0)
    panel.get_by_role("button", name="查看本机对照").click()
    expect(panel.get_by_text("待核实", exact=True)).to_have_count(2)
    if screenshots:
        panel.get_by_role("heading", name="3. 审核并另存新版").scroll_into_view_if_needed()
        page.screenshot(path=str(screenshots / "b5-resume-review.png"), animations="disabled")
    for width in (390, 320):
        page.set_viewport_size({"width": width, "height": 900})
        assert panel.evaluate("(el) => el.scrollWidth <= el.clientWidth"), f"advice overflow at {width}px"
    adopt.check()
    panel.get_by_label("新版本名称").fill("ERP 实施 · 核对新版")
    panel.get_by_role("checkbox", name="我已核对选中的调整，另存为独立版本").check()
    save.click()
    expect(panel.get_by_text("已另存「ERP 实施 · 核对新版」。", exact=False)).to_be_visible()
    after = page.request.get(workspace_url).json()
    assert len(after["versions"]) == len(before["versions"]) + 1 and after["runs"] == before["runs"]
    panel.get_by_role("button", name="选用新版准备下一轮").click()
    expect(panel).to_have_count(0)
    expect(page.get_by_text("已选用新版。点击「预览本批」核对下一轮；不会自动启动。")).to_be_visible()
    assert page.request.get(workspace_url).json()["runs"] == before["runs"]
    page.get_by_role("button", name="预览本批").click()
    expect(page.get_by_text(re.compile("^待开始 · 简历：ERP 实施 · 核对新版"))).to_be_visible()
    versions = page.request.get(origin + "/api/resume-imports/" + source_id).json()["versions"]
    by_label = {item["label"]: item["fields"] for item in versions}
    assert by_label["ERP 系统实施 · 合成简历"]["skills"] == "SQL、ERP"
    assert by_label["ERP 实施 · 核对新版"]["skills"] == "ERP、SQL"
    assert by_label["ERP 实施 · 核对新版"]["evidence"] == ADVICE_EXPERIENCE
    print("Live Chromium: JD prefill, evidence/gaps, stale review reset, explicit selective save, 390/320 and next preview without auto-start.")


def follow_up_and_offer(page, origin, version, screenshots):
    local_day = date.fromisoformat(page.evaluate("""() => {
        const now = new Date();
        return [now.getFullYear(), String(now.getMonth() + 1).padStart(2, '0'),
          String(now.getDate()).padStart(2, '0')].join('-');
    }"""))
    yesterday = (local_day - timedelta(days=1)).isoformat()
    tomorrow = (local_day + timedelta(days=1)).isoformat()
    page.set_viewport_size({"width": 1280, "height": 1000})
    page.get_by_role("link", name="返回今天").click()
    page.get_by_role("tab", name="求职进度").click()
    job = page.get_by_role("button", name="ERP 实施顾问", exact=True)
    job.click()
    details = page.get_by_role("dialog", name="ERP 实施顾问")
    details.get_by_label("跟进备注").fill("保留原有跟进备注")
    details.get_by_role("button", name="保存进度与准备").click()
    job.click()
    details.get_by_role("button", name="新增面试记录").click()
    details.get_by_label("轮次名称").fill("业务一面")
    details.get_by_label("面试日期").fill(yesterday)
    details.get_by_label("面试时间").fill("10:15")
    details.get_by_role("button", name="保存面试记录").click()
    expect(details.get_by_text("面试记录已保存。")).to_be_visible()
    details.get_by_role("button", name="关闭窗口").click()
    reminders = page.get_by_role("region", name="面试与回复提醒")
    expect(reminders.get_by_role("heading", name=re.compile("已过期的面试安排"))).to_be_visible()
    reminders.get_by_role("button", name="ERP 实施顾问 · 业务一面").click()
    details.get_by_role("button", name="编辑面试：业务一面").click()
    details.get_by_label("面试日期").fill(tomorrow)
    details.get_by_label("面试时间").fill("12:30")
    details.get_by_role("button", name="保存面试记录").click()
    details.get_by_text("改期历史 · 1 次", exact=True).click()
    expect(details.get_by_text(f"原安排：{yesterday} 10:15")).to_be_visible()
    details.get_by_role("button", name="新增面试记录").click()
    details.get_by_label("轮次名称").fill("技术反馈")
    pick(details.get_by_label("本轮状态"), "awaiting")
    details.get_by_label("面试日期").fill(yesterday)
    details.get_by_label("本轮回访日期").fill(yesterday)
    details.get_by_label("面试结果和要点").fill("完成技术沟通，等招聘方回复")
    details.get_by_label("面试下一步").fill("回访技术面结果")
    details.get_by_role("button", name="保存面试记录").click()
    expect(details.get_by_label("跟进备注")).to_have_value("保留原有跟进备注")
    expect(details.get_by_text("下一步：回访技术面结果")).to_be_visible()
    details.get_by_role("button", name="关闭窗口").click()
    expect(reminders.get_by_role("heading", name=re.compile("待回复"))).to_be_visible()
    expect(reminders.get_by_text(f"示例物流 · 已逾期 · {yesterday}", exact=True)).to_be_visible()
    page.get_by_role("tab", name="今天").click()
    follow_up = page.get_by_role("list", name="今日必跟进岗位列表").get_by_role("listitem")
    expect(follow_up).to_have_count(1)
    expect(follow_up.get_by_text(f"技术反馈 · 待回复已逾期（{yesterday}）", exact=True)).to_be_visible()
    expect(follow_up.get_by_text("下一步：回访技术面结果", exact=True)).to_be_visible()
    expect(reminders.get_by_role("heading", name=re.compile("近期面试"))).to_be_visible()
    expect(reminders.get_by_role("button", name="ERP 实施顾问 · 业务一面")).to_be_visible()
    expect(reminders.get_by_text(f"示例物流 · {tomorrow} 12:30", exact=True)).to_be_visible()
    expect(reminders.get_by_text("技术反馈", exact=False)).to_have_count(0)
    if screenshots:
        page.screenshot(path=str(screenshots / "interview-reminders.png"), full_page=True, animations="disabled")
    follow_up.get_by_role("button", name="更新面试：ERP 实施顾问 · 示例物流", exact=True).click()
    expect(details.get_by_label("跟进备注")).to_have_value("保留原有跟进备注")
    expect(details.get_by_role("button", name="编辑面试：技术反馈")).to_be_visible()
    details.get_by_role("button", name="关闭窗口").click()

    workspace_url = origin + "/api/local-preview/workspace"
    before = page.request.get(workspace_url).json()
    browser_record = page.evaluate("(key) => localStorage.getItem(key)", KEY)
    ids = {job["title"]: job["id"] for job in json.loads(browser_record)["jobs"]}
    offer_id, other_id = ids["交付顾问 Offer"], ids["产品顾问 Offer"]
    page.get_by_role("tab", name="求职进度").click()
    page.get_by_role("button", name="交付顾问 Offer", exact=True).click()
    page.get_by_role("dialog", name="交付顾问 Offer").get_by_role("link", name="记录接受 Offer").press("Enter")
    cycle = page.get_by_role("region", name="Offer 与试跑状态")
    choose_offer = cycle.get_by_label("要确认已接受的 Offer")
    decision = cycle.get_by_role("checkbox", name="我已实际接受这份 Offer，并同意暂停本机试跑")
    accept = cycle.get_by_role("button", name="确认接受并暂停试跑")
    expect_selected(choose_offer, offer_id)
    expect(cycle).to_be_focused()
    assert urlsplit(page.url).fragment == f"offer-decision?job={offer_id}"
    expect(decision).not_to_be_checked()
    expect(accept).to_be_disabled()
    decision.check()
    pick(choose_offer, other_id)
    expect_selected(choose_offer, other_id)
    expect(decision).not_to_be_checked()
    expect(accept).to_be_disabled()
    page.get_by_role("link", name="返回求职进度").click()
    expect(page.get_by_role("tab", name="求职进度")).to_have_attribute("aria-selected", "true")

    preview = origin + "/run-preview#offer-decision"
    for suffix in (f"?job={offer_id}&job={other_id}", f"?job={ids['ERP 实施顾问']}", "?job=missing-offer"):
        page.goto(preview + suffix)
        expect(cycle.get_by_role("alert")).to_contain_text("请回到求职进度核对")
        expect_selected(choose_offer, "")
        expect(decision).to_be_disabled()
        expect(accept).to_be_disabled()
    page.goto(preview)
    expect_selected(choose_offer, "")
    expect(cycle.get_by_role("alert")).to_have_count(0)
    page.goto(preview + f"?job={offer_id}")
    expect_selected(choose_offer, offer_id)
    expect(decision).not_to_be_checked()
    expect(accept).to_be_disabled()
    assert page.request.get(workspace_url).json() == before
    assert page.evaluate("(key) => localStorage.getItem(key)", KEY) == browser_record
    pick(page.get_by_label("已确认的简历版本"), version)
    page.get_by_label("搜索岗位或公司").fill("用于停止测试")
    for row in page.get_by_role("checkbox", name=re.compile("用于停止测试")).all():
        row.check()
    page.get_by_role("button", name="预览本批").click()
    start = page.get_by_role("button", name="启动本机试跑")
    expect(start).to_be_enabled()
    start.click()
    expect(page.get_by_role("button", name="停止试跑")).to_be_visible()
    decision.check()
    with page.expect_response(origin + "/api/local-preview/search-cycle/accept") as accepted:
        accept.click()
    assert accepted.value.status == 200 and accepted.value.request.post_data_json["jobId"] == offer_id
    expect(cycle.get_by_text("本机试跑已暂停", exact=False)).to_be_visible()
    expect(page.get_by_text(re.compile("^已停止 · 简历"))).to_be_visible()
    assert page.get_by_text("已确认接受 Offer，此动作未试跑。", exact=True).count() > 0
    stored = json.loads(page.evaluate("(key) => localStorage.getItem(key)", KEY))
    interview_job = next(item for item in stored["jobs"] if item["title"] == "ERP 实施顾问")
    assert interview_job["note"] == "保留原有跟进备注" and len(interview_job["interviews"]) == 2
    assert next(item for item in stored["jobs"] if item["title"] == "交付顾问 Offer")["stage"] == "offer"
    for width in (390, 320):
        page.set_viewport_size({"width": width, "height": 900})
        assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), f"offer UI overflow at {width}px"
    if screenshots:
        cycle.scroll_into_view_if_needed()
        page.screenshot(path=str(screenshots / "offer-paused.png"), animations="disabled")
    page.reload()
    expect(cycle.get_by_text("本机试跑已暂停", exact=False)).to_be_visible()
    page.goto(preview + f"?job={other_id}")
    expect(cycle.get_by_text("已确认接受 示例录用公司 · 交付顾问 Offer", exact=False)).to_be_visible()
    expect(accept).to_have_count(0)
    pick(page.get_by_label("已确认的简历版本"), version)
    page.get_by_label("搜索岗位或公司").fill("用于停止测试的岗位 01")
    page.get_by_role("checkbox", name=re.compile("用于停止测试的岗位 01")).check()
    page.get_by_role("button", name="预览本批").click()
    expect(start).to_be_disabled()
    expect(page.get_by_text("已暂停。恢复本机求职后才可启动。")).to_be_visible()
    resume = cycle.get_by_role("button", name="恢复本机求职")
    expect(resume).to_be_disabled()
    cycle.get_by_role("checkbox", name="我确认恢复本机求职，之后仍由我手动启动").check()
    resume.click()
    expect(cycle.get_by_text("本机试跑已恢复", exact=False)).to_be_visible()
    expect(start).to_be_enabled()
    runs = page.request.get(origin + "/api/local-preview/workspace").json()["runs"]
    assert runs[0]["state"] == "PREPARED" and all(run["state"] != "RUNNING" for run in runs)
    print("Live Chromium: interview history and reminders, exact two-Offer handoff and rejection, explicit pause/resume, 390/320 and no replay.")


def job_advice_handoff(page, origin, source, original_version, screenshots):
    def stored(tab):
        return json.loads(tab.evaluate("(key) => localStorage.getItem(key)", KEY))

    state = stored(page)
    original_resume = f"rv_{source}_{original_version}"
    target = next(row for row in state["jobs"] if row["title"] == "ERP 实施顾问")
    job_id = target["id"]
    target.update(resumeId=original_resume, prep=["confirmed", "tailored", "reviewed"])
    state["resumes"] = [{"id": original_resume, "name": "ERP 系统实施 · 合成简历", "target": target["title"],
                         "summary": "", "skills": "SQL、ERP", "evidence": "项目：" + ADVICE_EXPERIENCE}]
    page.evaluate("([key, state]) => localStorage.setItem(key, JSON.stringify(state))", [KEY, state])
    workspace_url = origin + "/api/local-preview/workspace"
    baseline = page.request.get(workspace_url).json()
    writes = []

    def record(request):
        if request.url.startswith(origin + "/api/") and request.method not in {"GET", "HEAD"}:
            writes.append((request.method, request.url.removeprefix(origin)))

    context = page.context
    context.on("request", record)
    try:
        page.set_viewport_size({"width": 1280, "height": 980})
        assert page.goto(origin + "/#radar").ok
        page.get_by_role("button", name=target["title"], exact=True).click()
        details = page.get_by_role("dialog", name=target["title"])
        draft = "只在原标签页暂存的跟进"
        details.get_by_label("跟进备注").fill(draft)
        shortcut = details.get_by_role("link", name="按这个岗位调整简历")
        expected_hash = f"#job-advice?job={job_id}&resume={original_resume}"
        expect(shortcut).to_have_attribute("href", "/run-preview" + expected_hash)
        with context.expect_page() as opened:
            shortcut.click()
        advice = opened.value
        try:
            expect(advice.get_by_role("heading", name="按岗位调整简历", exact=True)).to_be_visible()
            assert advice.url == origin + "/run-preview" + expected_hash
            region = advice.get_by_role("region", name="岗位简历调整")
            expect(region.get_by_role("heading", name=target["title"])).to_be_visible()
            expect(region.get_by_text(target["company"], exact=True)).to_be_visible()
            expect_selected(region.get_by_label("已确认的简历版本"), original_version)
            expect(advice.get_by_role("button", name="启动本机试跑")).to_have_count(0)
            expect(details.get_by_label("跟进备注")).to_have_value(draft)
            assert stored(advice) == state and not writes
            for width in (390, 320):
                advice.set_viewport_size({"width": width, "height": 900})
                assert advice.evaluate("document.documentElement.scrollWidth <= innerWidth"), f"job advice overflow at {width}px"
            if screenshots:
                advice.set_viewport_size({"width": 390, "height": 900})
                advice.screenshot(path=str(screenshots / "job-advice-entry-mobile.png"), animations="disabled")

            region.get_by_role("button", name="打开简历对照").click()
            panel = advice.get_by_role("dialog", name="按岗位调整简历")
            expect(panel.get_by_label("岗位要求")).to_have_value(ADVICE_REQUIREMENTS)
            panel.get_by_role("button", name="查看本机对照").click()
            panel.get_by_role("checkbox", name="采用技能顺序调整").check()
            label = "岗位直达 · 核对新版"
            panel.get_by_label("新版本名称").fill(label)
            panel.get_by_role("checkbox", name="我已核对选中的调整，另存为独立版本").check()
            panel.get_by_role("button", name="另存已核对版本").click()
            expect(panel.get_by_text(f"已另存「{label}」。", exact=False)).to_be_visible()
            after_save = page.request.get(workspace_url).json()
            saved_version = next(item for item in after_save["versions"] if item["label"] == label)
            saved_id = f"rv_{source}_{saved_version['versionId']}"
            assert after_save["runs"] == baseline["runs"] and stored(advice) == state
            panel.get_by_role("button", name="关联新版并返回岗位").click()
            attached = advice.get_by_role("dialog", name=target["title"])
            expect_selected(attached.get_by_label("关联简历版本"), saved_id)
            assert advice.url == origin + f"/#radar?job={job_id}"
            attachment = attached.get_by_role("link", name="准备投递附件")
            expect(attachment).to_have_attribute("href", f"/resume-import#resume-attachment?job={job_id}&resume={saved_id}")
            expect(attached.get_by_label("核对岗位信息与招聘方")).to_be_checked()
            expect(attached.get_by_label("检查附件和投递文案")).not_to_be_checked()
            next_state = stored(advice)
            assert next_state["jobs"] == [dict(row, resumeId=saved_id, prep=["confirmed"]) if row["id"] == job_id else row
                                          for row in state["jobs"]]
            assert next_state["resumes"][0]["skills"] == "ERP、SQL" and next_state["resumes"][1:] == state["resumes"]

            expect(details.get_by_text("关联简历已在别处更新，请重新核对当前版本。")).to_be_visible()
            expect(details.get_by_label("跟进备注")).to_have_value(draft)
            expect(details.get_by_label("检查附件和投递文案")).to_be_disabled()
            follow_up = "2026-12-08"
            attached.get_by_label("下一次跟进").fill(follow_up)
            pick(attached.get_by_label("求职进度"), "interview")
            attached.get_by_role("button", name="保存进度与准备").click()
            expect(advice).to_have_url(origin + "/#radar")
            expect(attached).to_have_count(0)
            details.get_by_role("button", name="保存进度与准备").click()
            expect(page.get_by_text("已保存求职进度，保留了在别处更新的关联简历和准备清单。")).to_be_visible()
            unchanged = stored(page)
            written = next(row for row in unchanged["jobs"] if row["id"] == job_id)
            assert written == dict(target, resumeId=saved_id, prep=["confirmed"], note=draft, stage="interview", followUp=follow_up)

            assert advice.goto(origin + f"/run-preview#job-advice?job={job_id}").ok
            base = advice.get_by_label("已确认的简历版本")
            expect_selected(base, "")
            open_dialog = advice.get_by_role("button", name="打开简历对照")
            expect(open_dialog).to_be_disabled()
            pick(base, original_version)
            expect(open_dialog).to_be_enabled()
            return_link = advice.get_by_role("link", name="返回岗位详情")
            expect(return_link).to_have_attribute("href", f"/#radar?job={job_id}")
            return_link.click()
            expect(attached.get_by_label("跟进备注")).to_have_value(draft)
            attached.get_by_role("button", name="关闭窗口").click()
            expect(advice).to_have_url(origin + "/#radar")
            advice.goto(origin + "/run-preview#job-advice?job=missing-job")
            expect(advice.get_by_role("alert").filter(has_text="找不到可调整的岗位")).to_be_visible()
            advice.goto(origin + "/run-preview#job-advice?job=a&job=b")
            expect(advice.get_by_role("alert").filter(has_text="岗位链接无效")).to_be_visible()
            expect(advice.get_by_role("button", name="打开简历对照")).to_have_count(0)
            assert stored(advice) == unchanged and page.request.get(workspace_url).json()["runs"] == baseline["runs"]
            assert writes == [("POST", "/api/local-preview/resume-advice/preview"), ("POST", "/api/local-preview/resume-advice/versions")]
        finally:
            advice.close()
    finally:
        context.remove_listener("request", record)
    print("Live Chromium: job-to-advice handoff, exact reviewed base, separate save/apply, cross-tab draft and stale overwrite guard, 390/320, no run created.")


def review_version_handoff(page, origin, source, original_version):
    def snapshot(tab):
        return json.loads(tab.evaluate("key => localStorage.getItem(key)", KEY))

    fixture = snapshot(page)
    target = next(row for row in fixture["jobs"] if row["title"] == "ERP 实施顾问")
    original = f"rv_{source}_{original_version}"
    original_label = "ERP 系统实施 · 合成简历"
    assert target["resumeId"] != original and any(row["id"] == original for row in fixture["resumes"])
    missing = f"rv_{source}_{uuid.uuid4()}"
    missing_label = "合成不可用版本"
    fixture["resumes"].append({"id": missing, "name": missing_label, "target": target["title"],
                               "summary": "", "skills": "", "evidence": ""})
    day = page.evaluate("""() => {
        const now = new Date();
        return new Date(now.getTime() - now.getTimezoneOffset() * 60000).toISOString().slice(0, 10);
    }""")
    real = {"jobId": target["id"], "title": target["title"], "company": target["company"],
            "day": day, "channel": "email", "kind": "application", "result": "confirmed",
            "resumeLabel": original_label, "resumeVersionId": original, "replyOn": day}
    fixture["manualActions"] = [real, dict(real, channel="official", resumeLabel=missing_label, resumeVersionId=missing)]
    page.evaluate("([key, data]) => localStorage.setItem(key, JSON.stringify(data))", [KEY, fixture])

    context = page.context
    endpoint = origin + "/api/local-preview/workspace"
    starting_versions = page.request.get(endpoint).json()["versions"]
    headers = {"Origin": origin}
    imported = page.request.post(origin + "/api/resume-imports", headers=headers,
                                 multipart={"file": {"name": "recent-fixture.png", "mimeType": "image/png", "buffer": tiny_png()}})
    assert imported.status == 201
    recent_source = imported.json()["source"]["id"]
    for index in range(101 - len(starting_versions)):
        created = page.request.post(origin + f"/api/resume-imports/{recent_source}/versions", headers=headers,
                                    data={"confirmed": True, "label": f"近期干扰版 {index:03d}", "fields": {"skills": "SQL"}})
        assert created.status == 201
    baseline = page.request.get(endpoint).json()
    recent_ids = {row["versionId"] for row in baseline["versions"]}
    current_version = target["resumeId"].rsplit("_", 1)[-1]
    assert len(recent_ids) == 100 and original_version not in recent_ids and current_version in recent_ids
    exact = f"/api/resume-imports/{source}/versions/{original_version}/reference"
    missing_path = f"/api/resume-imports/{source}/versions/{missing.rsplit('_', 1)[-1]}/reference"
    writes, sources_read = [], []

    def record(request):
        if request.url.startswith(origin + "/api/") and request.method not in {"GET", "HEAD"}:
            writes.append((request.method, request.url.removeprefix(origin)))
        elif request.url.startswith(origin + "/api/resume-imports/"):
            sources_read.append(request.url.removeprefix(origin))

    context.on("request", record)
    try:
        page.set_viewport_size({"width": 390, "height": 900})
        page.goto(origin + "/")
        review = page.get_by_role("region", name="近 7 天求职复盘", exact=True)
        review.locator("summary").filter(has_text="按核对版回看本期投递").press("Enter")
        cards = review.get_by_role("list", name="本期核对版结果").locator(":scope > li")
        for version, label in ((missing, missing_label), (original, original_label)):
            card = cards.filter(has=page.get_by_text(label, exact=True))
            card.get_by_text("查看投递明细", exact=True).press("Enter")
            link = card.get_by_role("link", name="用投递版对照岗位", exact=False)
            expect(link).to_have_attribute("href", f"/run-preview#job-advice?job={target['id']}&resume={version}")
            if version == original:
                context.route(origin + exact, lambda route: route.abort(), times=1)
            with context.expect_page() as opened:
                link.press("Enter")
            advice = opened.value
            try:
                region = advice.get_by_role("region", name="岗位简历调整")
                base = region.get_by_label("已确认的简历版本")
                open_dialog = region.get_by_role("button", name="打开简历对照")
                if version == missing:
                    expect_selected(base, "")
                    expect(open_dialog).to_be_disabled()
                    expect(region.get_by_text("带入的核对版本在本机不可用", exact=False)).to_be_visible()
                    assert sources_read == [missing_path]
                    continue
                expect(region.get_by_role("alert").filter(has_text="读取原版本未完成")).to_be_visible()
                expect_selected(base, "")
                pick(base, current_version)
                with advice.expect_response(origin + exact) as retried:
                    region.get_by_role("button", name="重试读取原版本").click()
                assert retried.value.status == 200
                assert set(retried.value.json()) == {"sourceId", "versionId", "label", "createdAt"}
                base.click()
                list_id = base.get_attribute("aria-controls")
                expect(base.page.locator(f'[id="{list_id}"] button[role="option"][data-value="{original_version}"]')).to_have_count(1)
                base.page.keyboard.press("Escape")
                expect_selected(base, current_version)
                advice.reload()
                expect_selected(base, original_version)
                assert sources_read == [missing_path, exact, exact, exact]
                expect(region.get_by_role("heading", name=target["title"], exact=True)).to_be_visible()
                assert snapshot(advice) == fixture and page.request.get(endpoint).json() == baseline and not writes
                open_dialog.click()
                panel = advice.get_by_role("dialog", name="按岗位调整简历")
                expect(panel.get_by_label("岗位要求")).to_have_value(ADVICE_REQUIREMENTS)
                with advice.expect_response(origin + "/api/local-preview/resume-advice/preview") as compared:
                    panel.get_by_role("button", name="查看本机对照").click()
                assert compared.value.status == 200 and compared.value.request.post_data_json["versionId"] == original_version
                panel.get_by_role("checkbox", name="采用技能顺序调整").check()
                next_label = "本期复盘 · 合成修订"
                panel.get_by_label("新版本名称").fill(next_label)
                panel.get_by_role("checkbox", name="我已核对选中的调整，另存为独立版本").check()
                panel.get_by_role("button", name="另存已核对版本").click()
                expect(panel.get_by_text(f"已另存「{next_label}」。", exact=False)).to_be_visible()
                after_save = page.request.get(endpoint).json()
                new_version = next(item for item in after_save["versions"] if item["label"] == next_label)
                assert after_save["runs"] == baseline["runs"] and snapshot(advice) == fixture
                panel.get_by_role("button", name="关联新版并返回岗位").click()
                draft = advice.get_by_role("dialog", name=target["title"])
                new_id = f"rv_{source}_{new_version['versionId']}"
                expect_selected(draft.get_by_label("关联简历版本"), new_id)
                final = snapshot(advice)
                assert final["jobs"] == [dict(row, resumeId=new_id, prep=["confirmed"]) if row["id"] == target["id"] else row
                                         for row in fixture["jobs"]]
                assert final["manualActions"] == fixture["manualActions"]
                assert final["resumes"][1:] == fixture["resumes"] and final["resumes"][0]["id"] == new_id
                assert page.request.get(endpoint).json()["runs"] == baseline["runs"]
            finally:
                advice.close()
        assert writes == [("POST", "/api/local-preview/resume-advice/preview"), ("POST", "/api/local-preview/resume-advice/versions")]
    finally:
        context.remove_listener("request", record)
    print("Live Chromium: historical version outside 100, exact metadata only, missing stays blank, retry preserves manual choice, explicit revision preserves history.")


def application_attachment(browser, page, origin, source, screenshots, allowed):
    workspace_raw = page.evaluate("key => localStorage.getItem(key)", KEY)
    state = json.loads(workspace_raw)
    target = next(item for item in state["jobs"] if item["title"] == "ERP 实施顾问")
    resume_id = target["resumeId"]
    assert resume_id.startswith(f"rv_{source}_")
    version = next(item for item in state["resumes"] if item["id"] == resume_id)
    assert version["name"] == "岗位直达 · 核对新版"
    assert all(value not in workspace_raw for value in ATTACHMENT_CONTACT.values())
    href = f"/resume-import#resume-attachment?job={target['id']}&resume={resume_id}"
    detail_url = f"/api/resume-imports/{source}"
    draft = "附件不应包含这份跟进草稿"
    context = page.context

    locked_context = browser.new_context(service_workers="block")
    try:
        locked_context.route("**/*", allowed)
        locked_context.add_init_script(f"if (location.origin === {json.dumps(origin)}) "
                                       f"localStorage.setItem({json.dumps(KEY)}, {json.dumps(workspace_raw)})")
        locked = locked_context.new_page()
        request_paths = []
        locked.on("request", lambda request: request_paths.append(request.url.removeprefix(origin)))
        assert locked.goto(origin + href).ok
        expect(locked.get_by_label("本地访问码")).to_be_visible()
        expect(locked.get_by_role("link", name="返回岗位详情")).to_have_attribute("href", f"/#radar?job={target['id']}")
        expect(locked.locator(".ws-attachment-print")).to_have_count(0)
        assert not any(path.startswith("/api/resume-imports") for path in request_paths)
        assert locked.request.get(origin + detail_url).status == 401
    finally:
        locked_context.close()

    calls = []

    def record(request):
        if request.url.startswith(origin + "/api/"):
            calls.append((request.method, request.url.removeprefix(origin)))

    context.on("request", record)
    try:
        page.set_viewport_size({"width": 1280, "height": 980})
        page.get_by_role("button", name=target["title"], exact=True).click()
        origin_details = page.get_by_role("dialog", name=target["title"])
        origin_details.get_by_label("跟进备注").fill(draft)
        link = origin_details.get_by_role("link", name="准备投递附件")
        expect(link).to_have_attribute("href", href)
        expect(link).to_have_attribute("rel", "noopener noreferrer")
        with context.expect_page() as opened:
            link.click()
        attachment = opened.value
        try:
            expect(attachment.get_by_role("heading", name="准备投递附件", exact=True)).to_be_visible()
            expect(attachment.get_by_text(f"{target['company']} · 核对版：{version['name']}")).to_be_visible()
            paper = attachment.get_by_role("article", name="投递附件预览")
            expect(paper.get_by_text("ERP、SQL", exact=True)).to_be_visible()
            expect(paper).to_contain_text("分页样本结束：复核所有交接事项")
            expect(attachment.get_by_role("heading", name="选择简历原件")).to_have_count(0)
            assert all(value not in attachment.locator("body").inner_text() for value in ATTACHMENT_CONTACT.values())
            print_page = attachment.locator(".ws-attachment-print")
            expect(print_page).to_have_count(1)
            output_options = {"prefer_css_page_size": True, "display_header_footer": False}
            if screenshots:
                output_options["path"] = str(screenshots / "application-resume-default.pdf")
            assert attachment.pdf(**output_options).startswith(b"%PDF-")

            email = attachment.get_by_label("在附件中包含邮箱")
            expect(email).not_to_be_checked()
            email.press("Space")
            expect(email).to_be_checked()
            expect(paper).to_contain_text(ATTACHMENT_CONTACT["email"])
            expect(print_page).to_contain_text(ATTACHMENT_CONTACT["email"], use_inner_text=False)
            expect(paper).not_to_contain_text(ATTACHMENT_CONTACT["phone"])
            expect(paper).not_to_contain_text(ATTACHMENT_CONTACT["fullName"])
            attachment.evaluate("() => { window.testPrintCount = 0; window.print = () => { window.testPrintCount += 1; }; }")
            attachment.get_by_role("button", name="打印 / 另存 PDF").click()
            assert attachment.evaluate("window.testPrintCount") == 1
            if screenshots:
                output_options["path"] = str(screenshots / "application-resume-email-only.pdf")
            assert attachment.pdf(**output_options).startswith(b"%PDF-")
            with attachment.expect_download() as download:
                attachment.get_by_role("button", name="下载同内容文本").click()
            text = Path(download.value.path()).read_text(encoding="utf-8")
            assert all(value in text for value in (ATTACHMENT_CONTACT["email"], "ERP、SQL", "分页样本结束：复核所有交接事项"))
            assert not any(value in text for value in (ATTACHMENT_CONTACT["phone"], ATTACHMENT_CONTACT["fullName"], version["name"], draft))
            for width in (390, 320):
                attachment.set_viewport_size({"width": width, "height": 900})
                assert attachment.evaluate("document.documentElement.scrollWidth <= innerWidth"), f"attachment overflow at {width}px"
                if screenshots and width == 390:
                    attachment.evaluate("window.scrollTo(0, 0)")
                    attachment.screenshot(path=str(screenshots / "application-attachment-mobile.png"), animations="disabled")

            attachment.reload()
            expect(email).not_to_be_checked()
            expect(paper).not_to_contain_text(ATTACHMENT_CONTACT["email"])
            expect(origin_details.get_by_label("跟进备注")).to_have_value(draft)
            attachment.get_by_role("link", name="返回岗位详情").click()
            reopened = attachment.get_by_role("dialog", name=target["title"])
            expect_selected(reopened.get_by_label("关联简历版本"), resume_id)
            expect(reopened.get_by_label("跟进备注")).to_have_value(target["note"])
            assert page.evaluate("key => localStorage.getItem(key)", KEY) == workspace_raw

            missing_id = f"rv_{source}_{uuid.uuid4()}"
            missing_href = href.replace(resume_id, missing_id)
            responses = calls.count(("GET", detail_url))
            assert attachment.goto(origin + missing_href).ok
            expect(attachment.get_by_role("alert").filter(has_text="所选核对版不在当前工作台")).to_be_visible()
            assert calls.count(("GET", detail_url)) == responses
            ghost = dict(state, resumes=[*state["resumes"], dict(version, id=missing_id)])
            try:
                attachment.evaluate("([key, raw]) => localStorage.setItem(key, raw)", [KEY, json.dumps(ghost)])
                attachment.reload()
                unavailable = attachment.get_by_role("alert").filter(has_text="没有这份确切的核对版")
                expect(unavailable).to_be_visible()
                with attachment.expect_response(lambda response: response.url == origin + detail_url and response.status == 200):
                    attachment.get_by_role("button", name="重新读取核对版").click()
                expect(unavailable).to_be_visible()
                expect(attachment.locator(".ws-attachment-print")).to_have_count(0)
            finally:
                attachment.evaluate("([key, raw]) => localStorage.setItem(key, raw)", [KEY, workspace_raw])
        finally:
            attachment.close()
    finally:
        context.remove_listener("request", record)
    assert calls.count(("GET", detail_url)) >= 3
    expected_reads = {detail_url, "/api/local-access/session", "/api/health"}  # Existing sidebar health check.
    assert all(method == "GET" and path in expected_reads for method, path in calls)
    assert page.evaluate("key => localStorage.getItem(key)", KEY) == workspace_raw
    print("Live Chromium: locked route and 401, exact revised résumé, default/opt-in contact isolation, A4 PDF and TXT, 390/320, no writes or original download.")


def sync_reviewed_version(browser, origin, code, source, version):
    """A fresh browser has no workspace or authorization, but shares the local résumé database."""
    context = browser.new_context(service_workers="block", viewport={"width": 390, "height": 844})
    calls, blocked, errors = [], [], []
    session = "/api/local-access/session"
    catalog = "/api/resume-imports/versions/recent"
    detail = "/api/resume-imports/" + source

    def guard(route):
        method, url = route.request.method, route.request.url
        path = url.removeprefix(origin)
        if url.startswith(origin + "/") and method == "GET" and not path.startswith("/api/"):
            route.continue_()
        elif (method, path) in [("GET", session), ("POST", session), ("GET", catalog), ("GET", detail)]:
            calls.append((method, path))
            route.continue_()
        else:
            blocked.append((method, urlsplit(url).path))
            route.abort()

    try:
        context.route("**/*", guard)
        page = context.new_page()
        page.on("pageerror", lambda error: errors.append(str(error)))
        assert page.goto(origin + "/#materials").ok
        sync = page.get_by_role("button", name="同步本机核对版", exact=True)
        expect(sync).to_be_visible()
        assert not calls and not blocked
        sync.click()
        dialog = page.get_by_role("dialog", name="同步本机核对版")
        dialog.get_by_label("本地访问码").fill(code)
        assert calls == [("GET", session)]
        dialog.get_by_role("button", name="解锁此浏览器").click()
        select = dialog.get_by_role("button", name=f"同步「{version['label']}」到工作台")
        expect(select).to_be_enabled()
        assert calls == [("GET", session), ("POST", session), ("GET", catalog)]
        assert page.evaluate("key => localStorage.getItem(key)", KEY) is None
        select.click()
        heading = page.get_by_role("heading", name=version["label"], exact=True)
        expect(heading).to_be_visible()
        page.reload()
        expect(heading).to_be_visible()
        raw = page.evaluate("key => localStorage.getItem(key)", KEY)
        [saved] = json.loads(raw)["resumes"]
        assert saved["id"] == f"rv_{source}_{version['id']}" and saved["target"] == version["fields"]["target"]
        assert all(value not in raw for value in ATTACHMENT_CONTACT.values())
        assert calls[3:] == [("GET", detail)] and not blocked and not errors, (blocked, errors)
        print("Live Chromium: fresh browser, explicit unlock, catalog then selected source only, reload and no contact fields.")
    finally:
        context.close()


def browser_check(browser, origin, code, screenshots):
    state = json.dumps(synthetic_workspace(), ensure_ascii=True)
    context = browser.new_context(viewport={"width": 1280, "height": 1000}, service_workers="block")
    context.set_default_timeout(8000)
    blocked, errors = [], []

    def allowed(route):
        if route.request.url.startswith(origin + "/"):
            route.continue_()
        else:
            blocked.append(route.request.url)
            route.abort()

    try:
        context.route("**/*", allowed)
        context.on("page", lambda tab: tab.on("pageerror", lambda error: errors.append(str(error))))
        context.add_init_script(f"if (location.origin === {json.dumps(origin)} && !localStorage.getItem({json.dumps(KEY)})) "
                                f"localStorage.setItem({json.dumps(KEY)}, {json.dumps(state)})")
        page = context.new_page()
        assert page.goto(origin + "/").ok
        page.get_by_role("link", name="打开本机试跑").click()
        expect(page.get_by_role("heading", name="本地授权")).to_be_visible()
        expect(page.get_by_role("heading", name="选择简历和岗位")).to_have_count(0)
        page.get_by_label("本地访问码").fill(code)
        page.get_by_role("button", name="解锁此浏览器").click()
        expect(page.get_by_role("link", name="去确认简历")).to_be_visible()

        headers = {"Origin": origin}
        imported = page.request.post(origin + "/api/resume-imports", headers=headers,
                                     multipart={"file": {"name": "trial.png", "mimeType": "image/png", "buffer": tiny_png()}})
        assert imported.status == 201, f"fixture import HTTP {imported.status}"
        source = imported.json()["source"]["id"]
        confirmed = page.request.post(origin + "/api/resume-imports/" + source + "/versions", headers=headers,
                                      data={"confirmed": True, "label": "ERP 系统实施 · 合成简历",
                                            "fields": {**ATTACHMENT_CONTACT, "target": "ERP 实施顾问", "skills": "SQL、ERP",
                                                       "evidence": ADVICE_EXPERIENCE,
                                                       "experience": "未取得 PMP 证书\n" + ATTACHMENT_EXPERIENCE}})
        assert confirmed.status == 201
        reviewed = confirmed.json()
        sync_reviewed_version(browser, origin, code, source, reviewed)
        version = reviewed["id"]
        page.reload()
        pick(page.get_by_label("已确认的简历版本"), version)
        page.get_by_label("搜索岗位或公司").fill("采购")
        page.get_by_role("checkbox", name=re.compile("采购系统专员")).check()
        page.get_by_role("button", name="预览本批").click()
        expect(page.get_by_role("button", name="启动本机试跑")).to_be_disabled()
        expect(page.get_by_text("没有可试跑的动作，请先核对岗位。")).to_be_visible()

        page.get_by_label("搜索岗位或公司").fill("ERP")
        page.get_by_role("checkbox", name=re.compile("ERP 实施顾问")).check()
        expect(page.get_by_text("选择已更改，请重新预览。")).to_be_visible()
        page.get_by_label("搜索岗位或公司").fill("历史")
        page.get_by_role("checkbox", name=re.compile("历史岗位")).check()
        page.get_by_role("button", name="预览本批").click()
        expect(page.get_by_text("模拟打招呼 · 已跳过")).to_be_visible()
        expect(page.get_by_text("模拟投递 · 待核实")).to_be_visible()
        page.get_by_role("button", name="启动本机试跑").click()
        expect(page.get_by_text(re.compile("^试跑结束 · 简历"))).to_be_visible(timeout=10000)
        expect(page.get_by_text("模拟打招呼 · 模拟完成")).to_be_visible()
        expect(page.get_by_text("模拟投递 · 模拟完成")).to_be_visible()
        for title in ("模拟打招呼", "模拟投递"):
            daily = page.locator("article").filter(has=page.get_by_role("heading", name=title, exact=True))
            expect(daily.get_by_text("模拟完成", exact=True).locator("..").locator("dd")).to_have_text("1")
        with page.expect_response(lambda response: response.url.startswith(origin + "/api/local-preview/report?")
                                  and response.status == 200):
            page.get_by_role("button", name="刷新日报").click()
        with page.expect_response(lambda response: response.url == origin + "/api/local-preview/workspace"
                                  and response.status == 200):
            page.get_by_role("button", name="刷新试跑记录").click()
        if screenshots:
            screenshots.mkdir(parents=True, exist_ok=True)
            page.screenshot(path=str(screenshots / "b4-preview-desktop.png"), full_page=True, animations="disabled")

        for width in (390, 320):
            page.set_viewport_size({"width": width, "height": 900})
            page.reload()
            page.get_by_role("button", name="查看批次").first.click()
            expect(page.get_by_text(re.compile("^试跑结束 · 简历"))).to_be_visible()
            assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), f"page overflow at {width}px"
            if screenshots and width == 390:
                page.screenshot(path=str(screenshots / "b4-preview-mobile.png"), full_page=True, animations="disabled")

        pick(page.get_by_label("已确认的简历版本"), version)
        page.get_by_label("搜索岗位或公司").fill("用于停止测试")
        for row in page.get_by_role("checkbox", name=re.compile("用于停止测试")).all():
            row.check()
        page.get_by_role("button", name="预览本批").click()
        page.get_by_role("button", name="启动本机试跑").click()
        page.get_by_role("button", name="停止试跑").click()
        expect(page.get_by_text(re.compile("^已停止 · 简历"))).to_be_visible()
        assert page.get_by_text("模拟投递 · 已取消", exact=True).count() > 0
        review_revision(page, origin, source, version, screenshots)
        assert page.evaluate("(key) => localStorage.getItem(key)", KEY) == state
        follow_up_and_offer(page, origin, version, screenshots)
        job_advice_handoff(page, origin, source, version, screenshots)
        application_attachment(browser, page, origin, source, screenshots, allowed)
        review_version_handoff(page, origin, source, version)
        assert not blocked, f"unexpected non-loopback browser requests ({len(blocked)})"
        assert not errors, f"browser page errors ({len(errors)})"
        print("Live Chromium: authorization, mixed plan, execution/report, manual reloads, 390/320, stop and unchanged job stages; 0 non-loopback requests.")
    finally:
        context.close()


def verify_export(attachment, origin, version, exported, allowed, screenshots):
    """Exercise the actual browser print output, not a fabricated text extraction."""
    _, source_id, version_id = version["id"].split("_")
    source = f"/api/resume-imports/{source_id}"
    verify = f"{source}/versions/{version_id}/verify-export"
    allowed.add(verify)
    panel = attachment.get_by_role("region", name="核对导出的 PDF")
    choose = panel.get_by_label("选择已导出的 PDF")
    run = panel.get_by_role("button", name="本机回读并核对")
    originals = attachment.request.get(origin + "/api/resume-imports").json()
    before = attachment.request.get(origin + source).json()
    state = attachment.evaluate("key => localStorage.getItem(key)", KEY)

    def file(data):
        return {"name": "synthetic.pdf", "mimeType": "application/pdf", "buffer": data}

    def submit(data, status=200):
        choose.set_input_files(file(data))
        with attachment.expect_response(origin + verify, timeout=30000) as response:
            run.click()
        assert response.value.status == status, response.value.status
        assert "no-store" in response.value.headers["cache-control"]
        result = response.value.json()
        assert not any(value in str(result) for value in ("示例订单", "理工学院", "合成姓名", "fixture@example.invalid"))
        return result

    expect(run).to_be_disabled()
    result = submit(exported)
    assert result["complete"] and result["headerMatches"] and result["readable"], result
    assert result["sections"] == {key: "matched" for key in ("experience", "evidence", "education")}
    expect(panel).to_contain_text("三段经历与当前成稿文字一致")
    if screenshots:
        screenshots.mkdir(parents=True, exist_ok=True)
        (screenshots / "verified-synthetic-zh.pdf").write_bytes(exported)
        panel.screenshot(path=screenshots / "pdf-check.png", animations="disabled")
    email = attachment.get_by_label("在附件中包含邮箱")
    email.check()
    expect(panel).not_to_contain_text("三段经历与当前成稿文字一致")
    expect(run).to_be_disabled()
    mismatch = submit(exported)
    assert not mismatch["headerMatches"] and not mismatch["complete"]
    assert submit(attachment.pdf(prefer_css_page_size=True))["complete"]
    email.uncheck()
    print_sections = attachment.locator(".ws-attachment-print section")
    education = print_sections.filter(has=attachment.locator("h2", has_text="教育经历"))
    education.evaluate("(node) => node.style.display = 'none'")
    missing = submit(attachment.pdf(prefer_css_page_size=True))
    assert not missing["complete"] and missing["sections"]["education"] == "missing", missing
    education.evaluate("(node) => node.style.display = ''")
    project = print_sections.filter(has=attachment.locator("h2", has_text="项目经历")).locator("p")
    previous = project.text_content()
    project.evaluate("(node) => node.textContent += '未核实：提升 20 万元。'")
    changed = submit(attachment.pdf(prefer_css_page_size=True))
    assert not changed["complete"] and changed["sections"]["evidence"] == "different", changed
    project.evaluate("(node, text) => node.textContent = text", previous)
    submit(b"not a PDF", 422)
    expect(panel.get_by_role("alert")).to_contain_text("PDF 文件头")
    wrong = verify.replace(version_id, str(uuid.uuid4()))
    assert attachment.request.post(origin + wrong, headers={"Origin": origin}, multipart={"file": file(exported)}).status == 404
    assert attachment.request.post(origin + verify, headers={"Origin": "https://cross-site.invalid"},
                                   multipart={"file": file(exported)}).status == 403
    assert attachment.request.get(origin + "/api/resume-imports").json() == originals
    assert attachment.request.get(origin + source).json() == before
    assert attachment.evaluate("key => localStorage.getItem(key)", KEY) == state
    print("PDF readback: Chinese work, project, education, opt-in contact, mismatch, omission, extra facts, corrupt file, "
          "wrong version and origin passed; no new version or import.", flush=True)


def seeker_journey(browser, origin, code, fixture, screenshots):
    """Follow one new seeker's UI flow without populating workspace storage directly."""
    context = browser.new_context(viewport={"width": 1280, "height": 920}, timezone_id="Asia/Shanghai",
                                  service_workers="block")
    context.set_default_timeout(8000)
    blocked, errors, source_reads, mock_handoffs = [], [], [], []
    title, company = SEEKER_TITLE, SEEKER_COMPANY
    target_id, next_id = "boss:101", "boss:104"
    next_title, original = SEEKER_NEXT_TITLE, SEEKER_DESTINATION
    history_paths = ["/api/workspace/history/boss", "/api/workspace/history/zhilian"]
    read_api = {"/api/health", "/api/local-access/session", "/api/resume-imports",
                "/api/local-preview/workspace", "/api/local-preview/report"}
    write_api = {"/api/local-access/session", "/api/resume-imports", "/api/local-preview/runs",
                 "/api/local-preview/resume-advice/preview", "/api/local-preview/resume-advice/versions",
                 "/api/local-preview/search-cycle/accept", "/api/local-preview/search-cycle/resume"}

    def guard(route):
        url, method = route.request.url, route.request.method
        if url == original and method == "GET":
            mock_handoffs.append(url)
            route.fulfill(status=200, content_type="text/html", body="<h1>Offline fixture only</h1>")
        elif url.startswith(origin + "/"):
            path = urlsplit(url).path
            if method == "GET" and path in history_paths:
                source_reads.append(path)
                route.continue_()
            elif (method == "GET" and (not path.startswith("/api/") or path in read_api
                                      or re.fullmatch(r"/api/(resume-imports|local-preview/runs)/[a-f0-9-]{36}", path))
                  or method == "POST" and (path in write_api
                                           or re.fullmatch(r"/api/resume-imports/[a-f0-9-]{36}/versions", path))):
                route.continue_()
            else:
                blocked.append((method, path))
                route.abort()
        else:
            blocked.append((method, urlsplit(url).hostname))
            route.abort()

    def click(owner, name):
        owner.get_by_role("button", name=name, exact=True).click()

    def workspace(page):
        return page.evaluate("key => JSON.parse(localStorage.getItem(key))", KEY)

    try:
        context.route("**/*", guard)
        context.on("page", lambda page: page.on("pageerror", lambda error: errors.append(str(error))))
        page = context.new_page()
        assert page.goto(origin + "/").ok
        assert workspace(page) is None
        page.get_by_role("tab", name="岗位雷达", exact=True).click()
        click(page, "导入本机记录")
        history_gate = page.get_by_role("dialog", name="导入本机岗位记录")
        expect(history_gate.get_by_label("本地访问码")).to_be_visible()
        expect(history_gate.get_by_role("button", name="预览本机记录")).to_have_count(0)
        history_gate.get_by_label("本地访问码").fill(code)
        click(history_gate, "解锁此浏览器")
        expect(history_gate.get_by_role("button", name="预览本机记录")).to_be_enabled()
        assert not source_reads
        click(history_gate, "关闭窗口")
        page.get_by_role("tab", name="简历材料", exact=True).click()
        page.get_by_role("link", name="导入 PDF／图片简历").click()
        expect(page.get_by_role("heading", name="导入与核对简历")).to_be_visible()
        expect(page.get_by_label("本地访问码")).to_have_count(0)
        page.get_by_label("简历文件").set_input_files(str(fixture))
        with page.expect_response(lambda response: response.url == origin + "/api/resume-imports"
                                  and response.request.method == "POST", timeout=30000) as request:
            click(page, "识别并保存原件")
        uploaded = request.value
        assert uploaded.status == 201, f"synthetic text PDF import returned HTTP {uploaded.status}"
        assert uploaded.json()["recognition"]["pages"][0]["method"] == "pdf-text"
        expect(page.get_by_label("目标方向", exact=True)).to_have_value(title)
        expect(page.get_by_label("可证实的技能", exact=True)).to_have_value("Java、SQL")
        label = "数据质量 · 核对版"
        page.get_by_label("核对版本名称").fill(label)
        page.get_by_role("checkbox", name="我已对照原件核对", exact=False).check()
        click(page, "保存核对版本")
        expect(page.get_by_label("只读核对版本")).to_contain_text("维护示例订单校验流程")
        page.locator("summary").filter(has_text="逐句核对出处").click()
        sources = page.get_by_role("list", name="核对版逐句出处")
        expect(sources).to_contain_text("原件第 1 页 · PDF 文字层")
        expect(sources).not_to_contain_text("fixture@example.invalid")
        click(page, "添加到岗位工作台")
        expect(page.get_by_text("已在岗位工作台添加核对快照", exact=False)).to_be_visible()
        version = workspace(page)["resumes"][0]
        assert version["name"] == label and "fixture@example.invalid" not in json.dumps(workspace(page))
        page.get_by_role("link", name="返回简历材料").click()
        page.get_by_role("tab", name="岗位雷达", exact=True).click()
        radar = page.get_by_role("tabpanel", name="岗位雷达")
        click(radar, "导入本机记录")
        popup = page.get_by_role("dialog")
        for channel, imported in (("boss", 4), ("zhilian", 2)):
            pick(popup.get_by_label("选择来源"), channel)
            click(popup, "预览本机记录")
            popup.get_by_label("选择本页全部").check()
            click(popup, f"导入所选（{imported}）")
            expect(popup.get_by_text(f"导入 {imported} 条，跳过 0 条重复记录。")).to_be_visible()
        popup.get_by_label("选择本页全部").check()
        click(popup, "导入所选（2）")
        expect(popup.get_by_text("导入 0 条，跳过 2 条重复记录。")).to_be_visible()
        click(popup, "关闭窗口")
        expect(radar.get_by_role("article")).to_have_count(6)
        assert "synthetic-contact-not-for-import" not in json.dumps(workspace(page))
        next_card = radar.get_by_role("article").filter(has=page.get_by_role("button", name=next_title, exact=True))
        click(next_card, "收藏")
        filter_started = time.monotonic()
        radar.get_by_label("搜索岗位、公司或技能").fill("数据质量")
        radar.get_by_label("工作地点").fill("深圳")
        click(radar, "更多筛选与排序")
        radar.get_by_label("最低月薪下限（K）").fill("20")
        click(radar, "筛选")
        expect(radar.get_by_role("article")).to_have_count(2)
        for source_label in ("BOSS 直聘", "智联招聘"):
            matched = radar.get_by_role("article").filter(has=page.get_by_text(source_label, exact=True))
            expect(matched.get_by_role("button", name=title, exact=True)).to_be_visible()
        marked = radar.get_by_role("article").filter(has=page.get_by_text("智联招聘", exact=True))
        expect(marked.get_by_text("历史来源标为已投递", exact=True)).to_be_visible()
        click(radar, "只看有跨渠道线索")
        expect(radar.get_by_role("article")).to_have_count(1)
        click(radar, title)
        detail = page.get_by_role("dialog", name=title)
        expect(detail.get_by_text("跨渠道投递线索 · 1 条")).to_be_visible()
        filter_ms = round((time.monotonic() - filter_started) * 1000)
        started = time.monotonic()
        pick(detail.get_by_label("关联简历版本"), version["id"])
        detail.get_by_text("逐项核对简历证据", exact=True).click()
        for clue in ("Java · 找到线索", "SQL · 找到线索", "Airflow · 待补证据"):
            expect(detail.get_by_text(clue, exact=True)).to_be_visible()
        detail.get_by_text("预览与复制开场文案", exact=True).click()
        expect(detail.get_by_text(f"您好，我想应聘{company}的{title}岗位。", exact=False)).to_be_visible()
        with context.expect_page() as opened:
            detail.get_by_role("link", name="准备投递附件").click()
        attachment = opened.value
        try:
            card = attachment.get_by_role("article", name="投递附件预览")
            expect(card).to_contain_text("维护示例订单校验流程")
            expect(card).not_to_contain_text("fixture@example.invalid")
            exported = attachment.pdf(prefer_css_page_size=True)
            assert exported.startswith(b"%PDF-")
            preparation_ms = round((time.monotonic() - started) * 1000)
            verify_export(attachment, origin, version, exported, write_api, screenshots)
        finally:
            attachment.close()
        pick(detail.get_by_label("求职进度"), "saved")
        click(detail, "保存进度与准备")
        simulation = context.new_page()
        assert simulation.goto(origin + "/run-preview").ok
        pick(simulation.get_by_label("已确认的简历版本"), version["id"].rsplit("_", 1)[1])
        simulation.get_by_label("搜索岗位或公司").fill(title)
        planned_job = simulation.get_by_role("checkbox", name=re.compile(f"{title}.*已收藏"))
        planned_job.check()
        click(simulation, "预览本批")
        start_simulation = simulation.get_by_role("button", name="启动本机试跑", exact=True)
        expect(start_simulation).to_be_enabled()
        click(radar, title)
        click(detail, "前往原渠道")
        with context.expect_page() as opened:
            detail.get_by_role("link", name="确认打开原渠道").click()
        site = opened.value
        try:
            expect(site.get_by_role("heading", name="Offline fixture only")).to_be_visible()
        finally:
            site.close()
        assert not workspace(page).get("manualActions"), "opening a link must not record a submission"
        log = detail.get_by_role("region", name="人工操作留痕")
        click(log, "登记投递")
        editor = log.get_by_role("form", name="新增人工操作")
        today = editor.get_by_label("操作日期").input_value()
        assert today
        pick(editor.get_by_label("实际操作渠道"), "official")
        pick(editor.get_by_label("操作结果"), "confirmed")
        pick(editor.get_by_label("关联实际投递的核对版（可选）"), version["id"])
        click(editor, "保存人工操作")
        caption = f"{today} · 企业官网 · 投递"
        expect(log.get_by_text(caption, exact=True)).to_be_visible()
        saved = workspace(page)["manualActions"]
        assert len(saved) == 1 and saved[0]["jobId"] == target_id and saved[0]["resumeVersionId"] == version["id"]
        expect(start_simulation).to_be_disabled()
        expect(simulation.get_by_text("工作台记录有变化，请重新预览这批岗位。")).to_be_visible()
        expect(simulation.get_by_text("本人确认曾投递 · 不进入试跑", exact=True)).to_be_visible()
        expect(simulation.get_by_role("button", name="预览本批", exact=True)).to_be_disabled()
        assert simulation.request.get(origin + "/api/local-preview/workspace").json()["runs"][0]["state"] == "PREPARED"
        simulation.get_by_label("搜索岗位或公司").fill(next_title)
        simulation.get_by_role("checkbox", name=re.compile(next_title)).check()
        expect(simulation.get_by_text("已选 2 / 12 个，其中 1 个不进入试跑", exact=True)).to_be_visible()
        with simulation.expect_response(origin + "/api/local-preview/runs") as mixed:
            click(simulation, "预览本批")
        assert mixed.value.ok and {action["jobId"] for action in mixed.value.json()["actions"]} == {next_id}
        assert [job["id"] for job in mixed.value.request.post_data_json["jobs"]] == [next_id]
        simulation.close()
        click(log, "记录实际操作")
        pick(editor.get_by_label("实际操作渠道"), "official")
        pick(editor.get_by_label("操作类型"), "application")
        pick(editor.get_by_label("操作结果"), "failed")
        click(editor, "保存人工操作")
        expect(log.get_by_role("alert")).to_contain_text("这条操作已经确认发出")
        assert workspace(page)["manualActions"] == saved
        click(editor, "取消记录")
        click(detail, "关闭窗口")
        follow_up_started = time.monotonic()
        page.get_by_role("tab", name="求职进度", exact=True).click()
        missing = page.get_by_role("region", name="已投未安排跟进")
        expect(missing.get_by_role("listitem")).to_have_count(1)
        click(missing, f"设置跟进日期：{title} · {company}")
        detail.get_by_label("下一次跟进").fill(today)
        click(detail, "保存进度与准备")
        expect(missing).to_have_count(0)
        follow_up_ms = round((time.monotonic() - follow_up_started) * 1000)
        due = page.get_by_role("heading", name="今天与逾期 1 项", exact=True).locator("..")
        click(due, f"{title} · {company}")
        click(log, f"登记回复：{caption}")
        reply = log.get_by_role("form", name="登记投递回复")
        reply.get_by_label("首次收到回复日期").fill(today)
        click(reply, "保存回复记录")
        rounds = detail.get_by_role("region", name="面试轮次")
        click(rounds, "新增面试记录")
        round_form = rounds.get_by_role("form", name="编辑面试记录")
        round_form.get_by_label("轮次名称").fill("数据质量技术面")
        round_form.get_by_label("面试日期").fill((date.fromisoformat(today) + timedelta(days=1)).isoformat())
        round_form.get_by_label("面试时间").fill("14:30")
        click(round_form, "保存面试记录")
        before = next(job for job in workspace(page)["jobs"] if job["id"] == target_id)["interviews"]
        assert len(before) == 1
        click(log, f"关联面试：{caption}")
        link = log.get_by_role("form", name="关联已有面试")
        pick(link.get_by_label("已有面试轮次"), before[0]["id"])
        click(link, "保存面试关联")
        expect(log.get_by_text("已关联面试：数据质量技术面", exact=True)).to_be_visible()
        page.set_viewport_size({"width": 390, "height": 844})
        click(detail, "关闭窗口")
        page.get_by_role("tab", name="今天", exact=True).click()
        page.reload()
        report = page.get_by_role("region", name="人工操作日报")
        total = report.get_by_text("本人确认投递", exact=True).locator("..").locator("dd")
        expect(total).to_have_text("1")
        follow = page.get_by_role("region", name="近 7 天求职复盘")
        expect(follow.get_by_text("本期收到的回复 · 1 条", exact=True)).to_be_visible()
        expect(page.get_by_text("数据质量技术面", exact=False).first).to_be_visible()
        for width in (390, 320):
            page.set_viewport_size({"width": width, "height": 844})
            assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), f"journey overflows at {width}px"
        final = workspace(page)
        target = next(job for job in final["jobs"] if job["id"] == target_id)
        final_rounds = target["interviews"]
        expected_trace = json.dumps([target_id, today, "official", "application"], ensure_ascii=False, separators=(",", ":"))
        assert len(final_rounds) == 1 and final_rounds[0]["applicationKey"] == expected_trace
        assert {key: value for key, value in final_rounds[0].items() if key != "applicationKey"} == before[0]
        assert target["followUp"] == today and final["manualActions"] == [dict(saved[0], replyOn=today)]

        click(report, "查看岗位")
        with context.expect_page() as opened:
            detail.get_by_role("link", name="按这个岗位调整简历").click()
        next_page = opened.value
        next_page.set_viewport_size({"width": 1280, "height": 920})
        click(next_page, "打开简历对照")
        advice = next_page.get_by_role("dialog", name="按岗位调整简历")
        requirements = advice.get_by_label("岗位要求")
        assert requirements.input_value().splitlines()[0] == "Java、SQL、Airflow"
        requirements.fill("SQL\nAirflow")
        click(advice, "查看本机对照")
        expect(advice.get_by_text("Airflow", exact=True).locator("..")).to_contain_text("待核实")
        advice.get_by_text("核对每项来自底稿的哪一处").click()
        expect(advice.get_by_text("底稿第 2 项 → 新版第 1 项")).to_be_visible()
        advice.get_by_role("checkbox", name="采用技能顺序调整").check()
        revised_label = "数据质量 · 下一轮核对版"
        advice.get_by_label("新版本名称").fill(revised_label)
        advice.get_by_role("checkbox", name="我已核对选中的调整，另存为独立版本").check()
        with next_page.expect_response(origin + "/api/local-preview/resume-advice/versions") as revised:
            click(advice, "另存已核对版本")
        assert revised.value.status == 201 and workspace(next_page) == final
        revision = revised.value.json()["version"]
        revised_id = f"rv_{revision['sourceId']}_{revision['versionId']}"
        click(advice, "关联新版并返回岗位")
        attached = next_page.get_by_role("dialog", name=title)
        expect_selected(attached.get_by_label("关联简历版本"), revised_id)
        materials = {row["id"]: row for row in workspace(next_page)["resumes"]}
        assert materials[version["id"]] == version
        assert materials[revised_id]["skills"] == "SQL、Java" and materials[revised_id]["evidence"] == version["evidence"]
        assert workspace(next_page)["manualActions"] == final["manualActions"]
        click(attached, "编辑面试：数据质量技术面")
        pick(attached.get_by_label("本轮状态"), "completed")
        attached.get_by_label("面试日期").fill(today)
        click(attached, "保存面试记录")
        click(attached, "记录复盘故事")
        form = attached.get_by_role("form", name="编辑面试故事")
        form.get_by_label("面试问题").fill("不保存的草稿")
        click(form, "放弃草稿")
        assert "不保存的草稿" not in str(workspace(next_page))
        click(attached, "记录复盘故事")
        for key, value in (("面试问题", "怎么核对重复订单？"), ("情境与任务", "历史批次重复"), ("本人行动", "我核对订单流水"),
                           ("实际结果", "定位两笔重复记录"), ("下次改进", "导入前先去重")):
            form.get_by_label(key).fill(value)
        click(form, "保存这条故事")
        expect(attached.get_by_text("已保存故事", exact=False)).to_be_visible()
        pick(attached.get_by_label("求职进度"), "offer")
        click(attached, "保存进度与准备")
        next_page.get_by_role("tab", name="求职进度", exact=True).click()
        pipeline = next_page.get_by_role("tabpanel", name="求职进度")
        next_page.reload()
        pipeline.locator("summary").filter(has_text="面试故事库").click()
        search = pipeline.get_by_label("搜索面试故事")
        stories = pipeline.get_by_role("list", name="可复用的面试故事")
        search.fill("不匹配的关键词")
        expect(stories.get_by_role("listitem")).to_have_count(0)
        search.fill("流水")
        expect(stories.get_by_role("listitem")).to_have_count(1)
        expect(stories).to_contain_text("数据质量技术面")
        expect(stories).to_contain_text("本人行动：我核对订单流水")
        next_page.evaluate("Object.defineProperty(navigator, 'clipboard', {value:{writeText: async value => window.storyCopy=value}})")
        click(stories, "复制故事")
        expect(stories.get_by_text("已复制", exact=True)).to_be_visible()
        copied = next_page.evaluate("window.storyCopy")
        assert "我核对订单流水" in copied and company not in copied
        for width in (320, 390):
            next_page.set_viewport_size({"width": width, "height": 844})
            assert next_page.evaluate("document.documentElement.scrollWidth <= innerWidth")
        if screenshots:
            stories.screenshot(path=screenshots / "story-mobile.png", animations="disabled")
        next_page.set_viewport_size({"width": 1280, "height": 920})
        assert workspace(next_page)["resumes"] == list(materials.values())
        print("Interview story: discarded draft, explicit save, reload, search, copy and narrow screen passed.", flush=True)
        pipeline.get_by_role("button", name=re.compile("已获录用邀约")).click()
        click(pipeline, title)
        workspace_url = origin + "/api/local-preview/workspace"
        offer_snapshot = workspace(next_page)
        assert not next_page.request.get(workspace_url).json()["cycle"]["paused"]
        attached.get_by_role("link", name="记录接受 Offer", exact=True).click()
        cycle = next_page.get_by_role("region", name="Offer 与试跑状态")
        expect_selected(cycle.get_by_label("要确认已接受的 Offer"), target_id)
        accept = cycle.get_by_role("button", name="确认接受并暂停试跑")
        expect(accept).to_be_disabled()
        cycle.get_by_role("checkbox", name="我已实际接受这份 Offer，并同意暂停本机试跑").check()
        click(cycle, "确认接受并暂停试跑")
        expect(cycle.get_by_text("本机试跑已暂停", exact=False)).to_be_visible()
        next_page.reload()
        expect(cycle.get_by_text("本机试跑已暂停", exact=False)).to_be_visible()
        pick(next_page.get_by_label("已确认的简历版本"), revision["versionId"])
        next_page.get_by_label("搜索岗位或公司").fill(next_title)
        next_page.get_by_role("checkbox", name=re.compile(next_title)).check()
        with next_page.expect_response(origin + "/api/local-preview/runs") as next_plan:
            click(next_page, "预览本批")
        assert next_plan.value.ok and next_plan.value.json()["run"]["versionLabel"] == revised_label
        assert {action["jobId"] for action in next_plan.value.json()["actions"]} == {next_id}
        start = next_page.get_by_role("button", name="启动本机试跑", exact=True)
        expect(start).to_be_disabled()
        expect(cycle.get_by_role("button", name="恢复本机求职")).to_be_disabled()
        cycle.get_by_role("checkbox", name="我确认恢复本机求职，之后仍由我手动启动").check()
        click(cycle, "恢复本机求职")
        expect(cycle.get_by_text("本机试跑已恢复", exact=False)).to_be_visible()
        expect(start).to_be_enabled()
        next_state = next_page.request.get(workspace_url).json()
        assert not next_state["cycle"]["paused"] and next_state["cycle"]["offer"]["jobId"] == target_id
        assert all(run["state"] == "PREPARED" for run in next_state["runs"])
        assert workspace(next_page) == offer_snapshot
        assert offer_snapshot["manualActions"] == final["manualActions"]

        assert source_reads == history_paths
        assert mock_handoffs == [original] and not blocked and not errors, (blocked, errors)
        print(f"Live seeker journey: one authorization → real text PDF → 6 SQLite jobs / 2 source reads / 2 duplicate skips → 2 filter matches"
              f" → 1 cross-source clue → reviewed PDF in {preparation_ms} ms (test timing)"
              " → stale simulation blocked → 1 submission / 1 follow-up / 1 linked interview"
              " → selective revision → Offer paused after reload → manual resume / next plan not started;"
              " 390/320px; 0 external requests sent.")
        print("SEEKER_METRICS " + json.dumps({
            "fixture": "synthetic-sqlite-v1",
            "matches_against_baseline": len(SEEKER_MATCHES),
            "shortlist_to_detail_ms": filter_ms,
            "version_to_pdf_ms": preparation_ms,
            "resolve_unscheduled_follow_up_ms": follow_up_ms,
            "unscheduled_before": 1,
            "unscheduled_after": 0,
            "exact_reply_interview_links": len(final_rounds),
        }))
    finally:
        context.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--export", default=Path(__file__).resolve().parents[1] / "out", type=Path)
    parser.add_argument("--screenshots", type=Path)
    parser.add_argument("--java", required=True)
    parser.add_argument("--seeker-journey-pdf", type=Path, help="Run the empty-workspace journey with the generated synthetic text.pdf.")
    parser.add_argument("--resume-python", type=Path, help="Python with pypdfium2 and Pillow for the isolated PDF journey.")
    args = parser.parse_args()
    if bool(args.seeker_journey_pdf) != bool(args.resume_python):
        parser.error("--seeker-journey-pdf and --resume-python must be supplied together")
    fixture = args.seeker_journey_pdf.resolve(strict=True) if args.seeker_journey_pdf else None
    resume_python = args.resume_python.resolve(strict=True) if args.resume_python else None
    with (preview_server(args.jar.resolve(strict=True), args.export.resolve(strict=True), args.java, resume_python,
                         seed_history=fixture is not None) as (origin, code),
          sync_playwright() as playground):
        browser = playground.chromium.launch(channel="chrome", args=["--disable-background-networking"])
        try:
            if fixture:
                seeker_journey(browser, origin, code, fixture, args.screenshots)
            else:
                browser_check(browser, origin, code, args.screenshots)
        finally:
            browser.close()


if __name__ == "__main__":
    main()
