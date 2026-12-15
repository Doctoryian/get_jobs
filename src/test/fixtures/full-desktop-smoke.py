"""Headless smoke for an isolated full GetJob Windows app. Never opens user data."""

import argparse
import http.cookiejar
import json
import os
import shutil
import socket
import sqlite3
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
from contextlib import closing
from pathlib import Path
from zipfile import ZipFile


def check(condition, reason):
    if not condition:
        raise AssertionError(reason)


class LocalRequests(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise AssertionError("Unexpected HTTP redirect in desktop test")


def smoke(home, root):
    home = Path(home).resolve(strict=True)
    app = home / "GetJob.exe"
    cwd = root / "cwd"
    data = root / "profile"
    for directory in (cwd, data):
        decoy = directory / "src/main/resources/dist"
        decoy.mkdir(parents=True, exist_ok=True)
        (decoy / "candidates.html").write_bytes(b"not-the-installed-desktop")
        (decoy / "unpackaged.html").write_bytes(b"not-the-installed-desktop")
    with socket.socket() as reserve:
        reserve.bind(("127.0.0.1", 0))
        port = reserve.getsockname()[1]
    origin = f"http://127.0.0.1:{port}"
    env = {
        key: value
        for key, value in os.environ.items()
        if key.upper()
        in {
            "SYSTEMROOT",
            "WINDIR",
            "SYSTEMDRIVE",
            "TEMP",
            "TMP",
            "PROGRAMFILES",
            "PROGRAMFILES(X86)",
            "PROGRAMW6432",
            "COMSPEC",
            "PATHEXT",
            "NUMBER_OF_PROCESSORS",
            "PROCESSOR_ARCHITECTURE",
            "USERNAME",
            "OS",
            "PROGRAMDATA",
        }
    }
    system = Path(os.environ["SystemRoot"])
    env["PATH"] = os.pathsep.join(
        map(
            str,
            [system / "System32", system, system / "System32/WindowsPowerShell/v1.0"],
        )
    )
    for var in ("USERPROFILE", "APPDATA", "LOCALAPPDATA"):
        shadow = root / var.lower()
        shadow.mkdir(exist_ok=True)
        env[var] = str(shadow)
    env["GETJOBS_DATA_DIR"] = str(data)
    env["GETJOBS_DESKTOP_PORT"] = str(port)
    env["GETJOBS_LOCAL_DEV_PROXY"] = "true"
    check(
        not shutil.which("node.exe", path=env["PATH"]), "node present on isolated PATH"
    )
    http_client = urllib.request.build_opener(
        LocalRequests(),
        urllib.request.ProxyHandler({}),
        urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()),
    )

    def fetch(path, body=None, source=origin, method=None):
        request = urllib.request.Request(
            origin + path,
            data=body,
            method=method,
            headers={
                "Origin": source,
                "Content-Type": "application/json",
                "Accept-Encoding": "identity",
            },
        )
        try:
            with http_client.open(request, timeout=4) as response:
                return response.status, response.read()
        except urllib.error.HTTPError as problem:
            problem.close()
            return problem.code, b""

    driver = home / "patchright-driver"
    version = subprocess.run(
        [str(driver / "node.exe"), str(driver / "package/cli.js"), "--version"],
        cwd=cwd,
        env=env,
        capture_output=True,
        timeout=15,
        check=True,
        creationflags=subprocess.CREATE_NO_WINDOW,
    )
    check(
        version.stdout.strip()
        == b"Version " + (driver / ".version").read_bytes().strip(),
        "bundled driver version mismatch",
    )
    database = data / "db/getjobs.db"
    database.parent.mkdir(exist_ok=True)
    shutil.copyfile(home / "app/getjobs.db.template", database)
    with closing(sqlite3.connect(database)) as db, db:
        db.execute("""insert into gj_job_match_candidate
            (id,platform,company_name,job_name,job_url,decision,score,delivered,matched_evidence,updated_at)
            values (73,'liepin','Sample Ltd','Analyst','https://www.liepin.com/job/73.shtml',
            'MATCH',88,1,'demo','2026-07-01 01:02:03')""")
        db.execute(
            """insert into gj_job_match_candidate
            (id,platform,company_name,job_name,job_url,decision,score,delivered,matched_evidence)
            values (74,'boss','Example','Engineer','https://www.zhipin.com/job_detail/74.html',
            'MATCH',80,0,?)""",
            ("AI空响应",),
        )
        db.execute("""insert into gj_job_match_candidate
            (id,platform,company_name,job_name,job_url,decision,score,delivered,jd_summary)
            values (75,'boss','Sample','Specialist','https://www.zhipin.com/job_detail/fixture75.html',
            'MATCH',89,0,'SQL and reporting')""")
        db.execute("""insert into boss_data
            (encrypt_id,hr_active_status,recruitment_status,updated_at)
            values ('fixture75','昨天活跃','职位已关闭','2026-07-01 01:02:03')""")
        db.execute("update gj_job_match_candidate set jd_summary='SQL and reporting' where id=74")
    started = time.monotonic()
    proc = subprocess.Popen(
        [str(app), "--headless"],
        env=env,
        cwd=cwd,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        creationflags=subprocess.CREATE_NO_WINDOW,
    )
    try:
        while time.monotonic() - started < 90:
            check(proc.poll() is None, "desktop process exited prematurely")
            try:
                if fetch("/api/local-access/session")[0] == 200:
                    break
            except OSError:
                check(proc.poll() is None, "desktop not running during startup")
            time.sleep(0.35)
        else:
            raise AssertionError("application not ready")
        check(
            (data / "local-access-code.txt").is_file(),
            "isolated access code not created",
        )
        code = (data / "local-access-code.txt").read_text().strip()
        pool = "/api/match/candidates"
        check(fetch(pool)[0] == 401, "anonymous request accepted")
        jev = "/api/match/jev"
        closed = "/api/match/boss-closed"
        pending = "/api/match/pending-actions"
        blind = "/api/match/blind-sample"
        profile = "/api/match/profile"
        reserve = b'{"previewReserve":3}'
        for path in (jev + "/status", closed, pending, blind):
            check(fetch(path)[0] == 401, "anonymous review or posting query accepted")
        check(fetch(profile, reserve, method="PUT")[0] == 401, "anonymous reserve accepted")
        check(
            fetch("/api/local-access/session", b'{"code":"wrong"}')[0] == 401,
            "invalid code accepted",
        )
        payload = json.dumps({"code": code}).encode()
        check(
            fetch("/api/local-access/session", payload, "https://outside.invalid")[0]
            == 403,
            "external origin accepted",
        )
        dev_status = fetch(
            "/api/local-access/session", payload, "http://127.0.0.1:6866"
        )[0]
        check(fetch("/api/local-access/session", payload)[0] == 200, "login failed")
        check(json.loads(fetch(jev + "/status")[1]) == {"available": False}, "unexpected model key")
        state = {"candidateId": 74, "criteria": "SQL reporting"}
        preview = json.loads(fetch(jev + "/preview", json.dumps(state).encode())[1])["preview"]
        check(preview == {"criteria": state["criteria"], "jd": "SQL and reporting", "title": "Engineer"},
              "review preview differs from expected fields")
        review = dict(state, preview=preview, confirmed=True)
        check(fetch(jev + "/review", json.dumps(review).encode())[0] == 400, "unconfigured review accepted")
        check(json.loads(fetch(closed)[1])["ids"] == ["fixture75"], "closure status missing")
        check(json.loads(fetch("/api/boss/status")[1])["isRunning"] is False, "unexpected worker")
        quota = json.loads(fetch("/api/risk/status")[1])["data"]
        check(quota["remainingCardClicks"] > 0 and quota["remainingDeliveries"] > 0
              and quota["cardRetryAt"] == quota["deliveryRetryAt"] == 0, "fresh quota missing")
        check(fetch(profile, reserve, "https://outside.invalid", "PUT")[0] == 403, "cross-origin reserve accepted")
        check(fetch(profile, b'{"previewReserve":-1}', method="PUT")[0] == 400, "negative reserve accepted")
        check(fetch(profile, reserve, method="PUT")[0] == 200, "reserve write failed")
        updated = json.loads(fetch("/api/risk/status")[1])["data"]
        check(json.loads(fetch(profile)[1])["data"]["previewReserve"] == 3
              and updated["remainingCardClicks"] == quota["remainingCardClicks"]
              and updated["remainingDeliveries"] == quota["remainingDeliveries"], "reserve changed hard limits")
        paths = [
            "/",
            "/assistant",
            "/candidates",
            "/resume-import",
            "/run-preview",
            "/ai-config",
            "/env-config",
        ]
        for platform in ("boss", "liepin", "51job", "zhilian"):
            paths.extend(["/" + platform, "/" + platform + "/analysis"])
        mismatched = []
        with ZipFile(home / "app/GetJob.jar") as jar:
            for path in paths:
                expected = jar.read(
                    "BOOT-INF/classes/dist/" + (path[1:] or "index") + ".html"
                )
                status, body = fetch(path)
                if body != expected or status != 200:
                    mismatched.append(path)
        decoy_status = fetch("/unpackaged")[0]
        check(
            not mismatched,
            "working-directory content overrode bundled route: " + str(mismatched),
        )
        check(decoy_status == 404, "unpackaged file or fallback HTML was served")
        check(dev_status == 403, "desktop inherited developer-origin bypass")
        for path in (pool + "?size=301", pool + "?page=0", pool + "?candidateId=-1",
                     pool + "?radar=unexpected", pool + "?roundId=0", pool + "?sort=random", blind + "?page=0"):
            check(fetch(path)[0] == 400, "invalid candidate query accepted")
        status, result = fetch(pool + "?size=25")
        check(status == 200 and json.loads(result)["success"], "candidate page failed")
        parsed = json.loads(result)
        rows = {item["id"]: item for item in parsed["items"]}
        check(
            parsed["total"] == 3
            and rows[73]["delivered"] == 1
            and not rows[73].get("deliveryTrace"),
            "legacy action changed",
        )
        check(
            rows[74]["decision"] == "SCORE_FAILED" and rows[74]["score"] == 0,
            "legacy scoring failure promoted",
        )
        check(rows[75]["decision"] == "SKIP_CLOSED" and rows[75]["score"] == 89
              and rows[75]["bossFacts"]["activity"] == "昨天活跃" and rows[75]["bossFacts"]["closed"],
              "HR signal or closed posting projection missing")
        check(json.loads(fetch(pool + "?decision=SKIP_CLOSED")[1])["total"] == 1, "closed filter mismatch")
        check(
            json.loads(fetch(pool + "?decision=PENDING")[1])["total"] == 0,
            "legacy records auto-eligible",
        )
        check(parsed["round"]["observed"] == 0 and not json.loads(fetch(pending)[1])["items"],
              "legacy data invented an observation or pending date")
        samples = json.loads(fetch(blind)[1])["items"]
        check([row["id"] for row in samples] == [73, 74, 75] and all(
            set(row) <= {"id", "platform", "companyName", "jobName", "salary", "location", "jdSummary"}
            for row in samples), "blind sample leaked outcomes or dropped blocked items")
        check(fetch(pool + "?roundId=987")[0] == 409, "missing round silently returned inventory")
        with closing(sqlite3.connect(database)) as db, db:
            db.execute("insert into gj_candidate_round(id,started_at) values (1,'2026-12-01T09:00:00')")
            db.execute("""insert into gj_candidate_observation(candidate_id,round_id,kind,observed_at)
                values (75,1,'CLOSED','2026-12-01T09:01:00')""")
            trace = {"day": "2026-12-01", "kind": "CONTACT_CLICK", "jdSummary": "private sample",
                     "greetingDraft": "private draft", "resumeLabel": "", "resumeVersionId": "", "jdSource": "SUMMARY"}
            db.execute("update gj_job_match_candidate set delivery_trace=? where id=73", (json.dumps(trace),))
        result = json.loads(fetch(pool + "?radar=CLOSED&sort=SEEN&roundId=1")[1])
        check(result["round"]["closed"] == 1 and result["total"] == 1 and result["items"][0]["id"] == 75,
              "historical round disagrees with selected list")
        check(json.loads(fetch(pending)[1])["items"] == [
            {"id": 73, "jobName": "Analyst", "companyName": "Sample Ltd", "platform": "liepin",
             "day": trace["day"], "kind": trace["kind"]}], "pending action is not a minimal dated projection")
        with closing(sqlite3.connect(database.as_uri() + "?mode=ro", uri=True)) as db:
            cols = {
                c[1] for c in db.execute("pragma table_info(gj_job_match_candidate)")
            }
            check(
                {"posting_key", "delivery_trace", "jd_source"}.issubset(cols),
                "schema upgrade incomplete",
            )
            check(
                db.execute("pragma quick_check").fetchone() == ("ok",),
                "database consistency check failed",
            )
            check(
                db.execute(
                    "select score,decision from gj_job_match_candidate where id=74"
                ).fetchone()
                == (80, "MATCH"),
                "legacy record was rewritten",
            )
        check(proc.poll() is None, "process did not stay up")
        return {
            "routes": len(paths),
            "no_system_node": True,
            "auth_checks": 11,
            "legacy_rows": 3,
            "round_filter_reserve_blind_pending": "ok",
            "boss_quota_and_closures": "ok",
            "jev_without_key": "blocked",
            "schema": "ok",
        }
    finally:
        if proc.poll() is None:
            proc.terminate()
        proc.wait(timeout=18)


def cleanup_fixture(scratch):
    # Windows may briefly retain a lock on the isolated SQLite file after process exit.
    for attempt in range(20):
        try:
            scratch.cleanup()
            return
        except PermissionError as error:
            if getattr(error, "winerror", None) != 32 or attempt == 19:
                raise
            time.sleep(0.1)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("home", type=Path)
    args = parser.parse_args()
    scratch = tempfile.TemporaryDirectory(prefix="getjob-full-check-")
    try:
        result = smoke(args.home, Path(scratch.name))
    finally:
        cleanup_fixture(scratch)
    print(json.dumps(result))
