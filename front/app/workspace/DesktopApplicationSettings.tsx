"use client";

import { Briefcase, ExternalLink, RefreshCw } from "lucide-react";
import { useCallback, useEffect, useRef, useState } from "react";
import { LocalDesktopSettingsGate } from "@/app/components/LocalAccessGate";
import { Button } from "@/components/ui/button";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { Field, Message } from "./ui";

const BASE = "/api/desktop";
const TABS = { general: "通用", update: "更新", about: "关于" } as const;
const CLOSE_LABELS = { ASK: "每次询问", TRAY: "缩到系统托盘", EXIT: "退出 Get Job" } as const;
type SettingsTab = keyof typeof TABS;
type CloseAction = keyof typeof CLOSE_LABELS;
type Snapshot = {
  version: string | null;
  channel: "trial";
  closeAction: CloseAction;
  trayAvailable: boolean;
  autoCheck: boolean;
  updateStatus: "IDLE" | "CHECKING" | "CURRENT" | "AVAILABLE" | "FAILED" | "UNAVAILABLE";
  checkedAt: string | null;
  latestVersion: string | null;
  releasePage: string | null;
  releasesPage: string;
  noticeVersion: string | null;
  preferenceError: "READ_FAILED" | "WRITE_FAILED" | null;
};

type DesktopAction =
  | { kind: "save"; value: { autoCheck?: boolean; closeAction?: CloseAction } }
  | { kind: "check" }
  | { kind: "later"; version: string };

function isTab(value: string): value is SettingsTab {
  return Object.hasOwn(TABS, value);
}

export function readDesktopSettingsTab(hash: string): SettingsTab | null {
  if (hash === "#settings") return "general";
  const tab = hash.slice("#settings/".length);
  return hash.startsWith("#settings/") && isTab(tab) ? tab : null;
}

function settingsHash(tab: SettingsTab) {
  return tab === "general" ? "#settings" : `#settings/${tab}`;
}

async function request(path: string, method = "GET", data?: object): Promise<Snapshot | null> {
  const response = await fetch(BASE + path, {
    method,
    redirect: "error",
    cache: "no-store",
    signal: AbortSignal.timeout(6000),
    ...(data && { headers: { "Content-Type": "application/json" }, body: JSON.stringify(data) }),
  });
  if (response.status === 401) return null;
  if (!response.ok) throw new Error("Desktop settings request did not complete");
  return response.json();
}

function useDesktopSettings() {
  const [snapshot, setSnapshot] = useState<Snapshot | null>(null);
  const [readError, setReadError] = useState(false);
  const [locked, setLocked] = useState(false);
  const [actionError, setActionError] = useState("");
  const [busy, setBusy] = useState(false);
  const latest = useRef(0);
  const updating = useRef(false);
  const invalidatePendingReads = useCallback(() => { latest.current++; }, []);

  const refresh = useCallback(async () => {
    if (updating.current) return;
    const id = ++latest.current;
    try {
      const result = await request("/settings");
      if (id !== latest.current) return;
      setSnapshot(result);
      setLocked(result === null);
      setReadError(false);
    } catch {
      if (id !== latest.current) return;
      setSnapshot(null);
      setLocked(false);
      setReadError(true);
    }
  }, []);
  const checking = snapshot?.updateStatus === "CHECKING";

  useEffect(() => {
    const whenVisible = () => {
      if (document.visibilityState === "visible") void refresh();
    };
    whenVisible();
    const timer = window.setInterval(whenVisible, checking ? 1000 : 30_000);
    window.addEventListener("focus", whenVisible);
    document.addEventListener("visibilitychange", whenVisible);
    return () => {
      invalidatePendingReads();
      window.clearInterval(timer);
      window.removeEventListener("focus", whenVisible);
      document.removeEventListener("visibilitychange", whenVisible);
    };
  }, [checking, invalidatePendingReads, refresh]);

  async function apply(action: DesktopAction) {
    if (updating.current) return;
    updating.current = true;
    invalidatePendingReads();
    setBusy(true);
    setActionError("");
    try {
      const result = action.kind === "save"
        ? await request("/settings", "PUT", action.value)
        : action.kind === "check"
          ? await request("/update/check", "POST")
          : await request("/update/dismiss", "POST", { version: action.version });
      setSnapshot(result);
      setLocked(result === null);
    } catch {
      setActionError(action.kind === "save" ? "未能保存设置，原设置保持不变。" : "操作未完成，请稍后重试。");
    } finally {
      updating.current = false;
      setBusy(false);
    }
  }
  return { snapshot, refresh, locked, readError, actionError, busy, apply };
}

function ReleaseLink({ page, children }: { page: string; children: React.ReactNode }) {
  return (
    <Button asChild variant="outline">
      <a href={page} target="_blank" rel="noopener noreferrer">
        <ExternalLink aria-hidden="true" />
        {children}<span className="sr-only">（在新标签页打开 GitHub）</span>
      </a>
    </Button>
  );
}

function SettingsPanel({ tab, state }: { tab: SettingsTab; state: ReturnType<typeof useDesktopSettings> }) {
  const { snapshot, refresh, locked, readError, actionError, busy, apply } = state;
  useEffect(() => { void refresh(); }, [refresh]);
  if (!snapshot) return (
    <section className="ws-panel ws-stack">
      <Message error={readError || locked}>
        {locked ? "本机授权已过期，请重新解锁。" : readError ? "未能读取桌面设置，请确认 Get Job 正在运行。" : "正在读取桌面设置…"}
      </Message>
      {locked && <Button type="button" variant="outline" onClick={() => window.location.reload()}>重新解锁</Button>}
      {readError && <Button type="button" variant="outline" onClick={() => void refresh()}>重新读取</Button>}
    </section>
  );

  const checkedTime = snapshot.checkedAt
    ? new Date(snapshot.checkedAt).toLocaleString("zh-CN", { hour12: false })
    : null;
  const version = snapshot.version ? `v${snapshot.version}` : "无法读取安装版本";
  const checkDisabled = busy || snapshot.updateStatus === "CHECKING" || snapshot.updateStatus === "UNAVAILABLE";
  const updateMessage = {
    IDLE: "尚未检查。你可以随时手动检查。",
    CHECKING: "正在检查 GitHub 发行版本…",
    CURRENT: "没有可用的更新。",
    AVAILABLE: `发现新版本 v${snapshot.latestVersion}。`,
    FAILED: "暂时无法检查更新。请确认网络能访问 GitHub 后重试，不影响本机工作台。",
    UNAVAILABLE: "无法确定安装版本。请从完整安装包启动 Get Job 后再检查。",
  }[snapshot.updateStatus];
  const checkButton = (fromAbout = false) => (
    <Button type="button" disabled={checkDisabled} onClick={() => {
      if (fromAbout) window.location.hash = settingsHash("update");
      void apply({ kind: "check" });
    }}>
      <RefreshCw aria-hidden="true"/>
      {snapshot.updateStatus === "CHECKING" ? "正在检查…" : "检查更新"}
    </Button>
  );

  return (
    <Tabs value={tab} onValueChange={(value) => {
      if (isTab(value)) window.location.hash = settingsHash(value);
    }} className="ws-stack">
      <TabsList className="grid w-full max-w-md grid-cols-3" aria-label="应用设置分类">
        {Object.entries(TABS).map(([id, label]) => <TabsTrigger className="min-h-11" value={id} key={id}>{label}</TabsTrigger>)}
      </TabsList>
      {snapshot.preferenceError && <Message error>
        {snapshot.preferenceError === "READ_FAILED"
          ? "上次设置无法读取，已使用安全默认值：每次询问、关闭自动检查。"
          : "暂时无法写入本机设置。请检查资料目录后重试。"}
      </Message>}
      {actionError && <Message error>{actionError}</Message>}
      <TabsContent value="general" className="ws-panel ws-stack">
        <div className="ws-heading"><div><h2>桌面窗口</h2><p>选择关闭 Get Job 启动窗口时的行为。浏览器标签页不受此设置影响。</p></div></div>
        <div className="max-w-sm">
          <Field label="关闭窗口时" tip="缩到托盘后，本机工作台继续运行。可在 Windows 通知区域恢复窗口或退出。">
            {(binding) => (
              <select {...binding} value={snapshot.closeAction} disabled={busy}
                className="min-h-11 rounded-md border border-input bg-background px-3 text-sm focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
                onChange={(event) => {
                  const closeAction = event.currentTarget.value;
                  if (closeAction === "ASK" || closeAction === "EXIT" || closeAction === "TRAY") {
                    void apply({ kind: "save", value: { closeAction } });
                  }
                }}>
                {Object.entries(CLOSE_LABELS).map(([action, label]) => (
                  <option key={action} value={action} disabled={action === "TRAY" && !snapshot.trayAvailable}>{label}</option>
                ))}
              </select>
            )}
          </Field>
        </div>
        {!snapshot.trayAvailable && <Message>当前系统托盘不可用，启动器不会隐藏窗口。你仍可选择退出。</Message>}
      </TabsContent>
      <TabsContent value="update" className="ws-stack">
        <section className="ws-panel ws-stack">
          <div className="ws-heading"><div><h2>版本更新</h2><p>当前安装版本：{version} · 非商业试用渠道</p></div></div>
          <p role="status" className="text-sm">{updateMessage}</p>
          {checkedTime && <p className="ws-muted">上次检查：{checkedTime}</p>}
          <div className="flex flex-wrap gap-2">
            {checkButton()}
            {snapshot.updateStatus === "AVAILABLE" && snapshot.releasePage && (
              <ReleaseLink page={snapshot.releasePage}>前往 GitHub 下载</ReleaseLink>
            )}
          </div>
          <p className="ws-muted">便携版只提醒，不会自动下载或安装。请在发行说明中核对是否提供对应的便携包；全功能安装版需另行手动更新。</p>
        </section>
        <section className="ws-panel ws-stack">
          <label className="flex min-h-11 cursor-pointer items-center gap-3 text-sm font-medium">
            <input type="checkbox" className="size-4 accent-primary" checked={snapshot.autoCheck}
              disabled={busy || snapshot.updateStatus === "UNAVAILABLE"} aria-describedby="desktop-automatic-check-tip"
              onChange={(event) => void apply({ kind: "save", value: { autoCheck: event.currentTarget.checked } })}/>
            自动检查并提醒
          </label>
          <p id="desktop-automatic-check-tip" className="ws-muted">
            默认关闭。开启后，Get Job 在启动时和运行中每六小时检查一次，缩到托盘也有效。只查询 GitHub 公开发行，不上传求职资料。
          </p>
        </section>
      </TabsContent>
      <TabsContent value="about" className="ws-panel ws-stack">
        <div className="ws-heading"><div>
          <Briefcase aria-hidden="true" className="mb-2 size-7"/>
          <h2>Get Job</h2><p>便携版 · 本机求职工作台 · Windows x64</p>
        </div></div>
        <dl className="grid gap-4 sm:grid-cols-2">
          <div><dt className="ws-muted">当前安装版本</dt><dd className="font-semibold">{version}</dd></div>
          <div><dt className="ws-muted">发行渠道</dt><dd className="font-semibold">非商业试用</dd></div>
          <div><dt className="ws-muted">更新方式</dt><dd>可选自动提醒，手动安装</dd></div>
          <div><dt className="ws-muted">资料位置</dt><dd className="ws-break">本机数据库：%LOCALAPPDATA%\GetJob<br />求职进度和备份来源：当前浏览器</dd></div>
        </dl>
        <div className="flex flex-wrap gap-2">
          {checkButton(true)}
          <ReleaseLink page={snapshot.releasesPage}>更新记录</ReleaseLink>
        </div>
      </TabsContent>
    </Tabs>
  );
}

export function DesktopSettingsSurfaces({ tab }: { tab: SettingsTab | null }) {
  const state = useDesktopSettings();
  const { snapshot, busy, apply, actionError } = state;
  const notice = snapshot?.noticeVersion;
  return (
    <>
      {notice && snapshot?.latestVersion === notice && (
        <section className="ws-panel ws-heading mb-4" aria-label="版本更新提示">
          <div><h2 role="status">Get Job v{notice} 已发布</h2><p>你可以先继续使用，或查看发行说明后手动安装。</p></div>
          <div className="flex flex-wrap gap-2">
            <Button asChild variant="outline"><a href={`/${settingsHash("update")}`}>查看更新</a></Button>
            <Button type="button" variant="ghost" disabled={busy} onClick={() => void apply({ kind: "later", version: notice })}>
              稍后
            </Button>
          </div>
          {!tab && actionError && <Message error>{actionError}</Message>}
        </section>
      )}
      {tab && <LocalDesktopSettingsGate><SettingsPanel tab={tab} state={state}/></LocalDesktopSettingsGate>}
    </>
  );
}
