'use client'

import { useSyncExternalStore } from 'react'
import { emptyWorkspace, parseWorkspace, type Workspace } from './workspace.ts'

const KEY = 'get-jobs:workspace:v1'
const UPDATE = 'get-jobs:workspace-updated'
const EMPTY = emptyWorkspace()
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
