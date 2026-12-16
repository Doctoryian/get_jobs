'use client'

import { useEffect, useMemo, useSyncExternalStore } from 'react'
import { bossPostingId, emptyWorkspace, parseWorkspace, withBossClosures, type Workspace } from './workspace.ts'

const KEY = 'get-jobs:workspace:v1'
const MIRROR_OPT_IN_KEY = 'get-jobs:workspace-mirror:v1'
const UPDATE = 'get-jobs:workspace-updated'
const EMPTY = emptyWorkspace()
let mirrorTimer: ReturnType<typeof setTimeout> | undefined

export function isWorkspaceMirrorEnabled(): boolean {
  try {
    return window.localStorage.getItem(MIRROR_OPT_IN_KEY) === '1'
  } catch {
    return false
  }
}

export function setWorkspaceMirrorEnabled(enabled: boolean): void {
  try {
    if (enabled) window.localStorage.setItem(MIRROR_OPT_IN_KEY, '1')
    else window.localStorage.removeItem(MIRROR_OPT_IN_KEY)
  } catch {
    // ignore storage restriction
  }
}

export async function syncWorkspaceMirrorNow(data: Workspace): Promise<{
  updatedAt: string; jobsCount: number; resumesCount: number; sizeBytes: number
}> {
  const raw = JSON.stringify(data)
  const response = await fetch('/api/workspace/mirror', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ payload: raw }),
  })
  const json = await response.json().catch(() => null)
  if (!response.ok || !json?.success) {
    throw new Error(typeof json?.message === 'string' ? json.message : '同步本机数据库镜像失败，请确认本机服务正在运行。')
  }
  const saved = json.data ?? json
  return {
    updatedAt: String(saved.updatedAt || ''),
    jobsCount: Number(saved.jobsCount ?? data.jobs.length),
    resumesCount: Number(saved.resumesCount ?? data.resumes.length),
    sizeBytes: Number(saved.bytesSize ?? saved.sizeBytes ?? raw.length),
  }
}

export async function fetchWorkspaceMirror(): Promise<{
  exists: boolean; rawJson?: string; updatedAt?: string; jobsCount?: number; resumesCount?: number
}> {
  const response = await fetch('/api/workspace/mirror', { cache: 'no-store' })
  const json = await response.json().catch(() => null)
  if (!response.ok || !json?.success) {
    throw new Error(typeof json?.message === 'string' ? json.message : '读取本机数据库镜像失败，请确认本机服务正在运行。')
  }
  const mirror = json.data ?? json
  const rawJson = typeof mirror.payload === 'string' ? mirror.payload : (typeof mirror.rawJson === 'string' ? mirror.rawJson : undefined)
  if (!mirror.exists || !rawJson) {
    return { exists: false }
  }
  return {
    exists: true,
    rawJson,
    updatedAt: String(mirror.updatedAt || ''),
    jobsCount: Number(mirror.jobsCount ?? 0),
    resumesCount: Number(mirror.resumesCount ?? 0),
  }
}

function scheduleBackgroundMirror(raw: string) {
  if (!isWorkspaceMirrorEnabled()) return
  if (mirrorTimer) clearTimeout(mirrorTimer)
  mirrorTimer = setTimeout(() => {
    mirrorTimer = undefined
    void fetch('/api/workspace/mirror', {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ payload: raw }),
    }).catch(() => { /* silent background mirror: localStorage is already authoritative */ })
  }, 1500)
}
type Snapshot = { data: Workspace; ready: boolean; error: string }
const SERVER: Snapshot = { data: EMPTY, ready: false, error: '' }
const UNAVAILABLE: Snapshot = { data: EMPTY, ready: true, error: '浏览器存储不可用。可体验示例，但无法保存工作台。' }
let current: { raw: string | null; snapshot: Snapshot } | undefined

export function readWorkspaceSnapshot(): Snapshot {
  let raw: string | null
  try {
    raw = window.localStorage.getItem(KEY)
  } catch {
    return UNAVAILABLE
  }
  if (current && current.raw === raw) return current.snapshot
  let snapshot: Snapshot
  try {
    snapshot = { data: raw ? parseWorkspace(raw) : EMPTY, ready: true, error: '' }
  } catch {
    snapshot = { data: EMPTY, ready: true, error: '本机工作台数据无法读取，未覆盖原记录。请从备份恢复，或确认后重置。' }
  }
  current = { raw, snapshot }
  return snapshot
}

function subscribe(listener: () => void) {
  const storage = (event: StorageEvent) => { if (event.key === KEY || event.key === null) listener() }
  window.addEventListener('storage', storage)
  window.addEventListener(UPDATE, listener)
  return () => {
    window.removeEventListener('storage', storage)
    window.removeEventListener(UPDATE, listener)
  }
}

export function useWorkspace() {
  return useSyncExternalStore(subscribe, readWorkspaceSnapshot, () => SERVER)
}

// 导航角标和工作台读取同一份临时观察值。只有当前页面的负责人轮询，不改 localStorage 或备份。
const NO_STATUS = { closed: new Set<string>(), known: false, failed: false }
let bossStatus = NO_STATUS

export function useBossWorkspace(refreshHere: boolean) {
  const snapshot = useWorkspace()
  const status = useSyncExternalStore(subscribe, () => bossStatus, () => NO_STATUS)
  const observe = refreshHere && snapshot.ready && !snapshot.error &&
    snapshot.data.jobs.some(job => job.source === 'boss' && bossPostingId(job.url))
  useEffect(() => {
    if (!observe) return
    let pending: AbortController | undefined
    const refresh = async () => {
      if (document.hidden) return
      pending?.abort()
      const request = new AbortController()
      pending = request
      try {
        const signal = AbortSignal.any([request.signal, AbortSignal.timeout(8000)])
        const response = await fetch('/api/match/boss-closed', { cache: 'no-store', signal })
        const result = response.ok ? await response.json() : null
        if (!result?.success || !Array.isArray(result.ids) || !result.ids.every((id: unknown) => typeof id === 'string')) {
          throw new Error('无法读取本机岗位状态')
        }
        if (request.signal.aborted) return
        bossStatus = { closed: new Set<string>(result.ids), known: true, failed: false }
      } catch {
        if (request.signal.aborted) return
        bossStatus = { ...bossStatus, failed: true }
      }
      window.dispatchEvent(new Event(UPDATE))
    }
    void refresh()
    window.addEventListener('focus', refresh)
    const timer = window.setInterval(refresh, 60_000)
    return () => { pending?.abort(); window.removeEventListener('focus', refresh); window.clearInterval(timer) }
  }, [observe])
  const data = useMemo(() => withBossClosures(snapshot.data, status.closed), [snapshot.data, status.closed])
  return { ...snapshot, data, statusFailed: observe && status.failed, statusKnown: status.known,
    statusPending: !status.known && !status.failed }
}

export class WorkspaceChangedError extends Error {
  constructor() { super('工作台在确认期间有新变化，未改动任何记录。') }
}

export type WorkspaceCheckpoint = Readonly<{ assertUnchanged: () => void }>

function readReplacementTarget() {
  try {
    return window.localStorage.getItem(KEY)
  } catch {
    throw new Error('无法读取浏览器存储，未改动任何记录。')
  }
}

export function captureWorkspaceCheckpoint(): WorkspaceCheckpoint {
  const expected = readReplacementTarget()
  return {
    assertUnchanged() {
      if (readReplacementTarget() !== expected) throw new WorkspaceChangedError()
    },
  }
}

export function commitWorkspace(change: (data: Workspace) => Workspace) {
  const { data, error } = readWorkspaceSnapshot()
  if (error) throw new Error(error)
  writeWorkspace(change(data))
}

export function replaceWorkspace(data: Workspace, checkpoint: WorkspaceCheckpoint) {
  writeWorkspace(data, () => checkpoint.assertUnchanged())
}

function writeWorkspace(data: Workspace, beforeWrite?: () => void) {
  const raw = JSON.stringify(data)
  parseWorkspace(raw)
  beforeWrite?.()
  try {
    window.localStorage.setItem(KEY, raw)
  } catch {
    throw new Error('保存失败：浏览器存储可能已满或被禁用，原记录未改变。')
  }
  current = { raw, snapshot: { data, ready: true, error: '' } }
  window.dispatchEvent(new Event(UPDATE))
  scheduleBackgroundMirror(raw)
}

export function clearWorkspace(checkpoint: WorkspaceCheckpoint) {
  checkpoint.assertUnchanged()
  try {
    window.localStorage.removeItem(KEY)
  } catch {
    throw new Error('无法清空：浏览器禁止访问本机存储。')
  }
  current = undefined
  window.dispatchEvent(new Event(UPDATE))
}
