'use client'

import { useCallback, useEffect, useRef, useState } from 'react'
import { API_BASE } from '@/lib/api'
import type { Platform } from '@/lib/workspace'
import { bossBlock, type BossQuota, type BossReport } from './BossStatus'

// 焦点与定时刷新共用一次读取。手动刷新、操作回执和已确认的队列终态可以替换旧请求。
export function usePlatformDeliveryStatus(platform: Platform, api = API_BASE, onLogin?: (loggedIn: boolean) => void) {
  const [isDelivering, setIsDelivering] = useState(false)
  const [stopPending, setStopPending] = useState(false)
  const [lastSummary, setLastSummary] = useState('')
  const [lastRun, setLastRun] = useState<BossReport>()
  const [quota, setQuota] = useState<BossQuota | null>(null)
  const [statusRead, setStatusRead] = useState<'pending' | 'ready' | 'failed'>('pending')
  const request = useRef<AbortController | null>(null)
  const quotaRequest = useRef<AbortController | null>(null)
  const wasRunning = useRef(false)

  const syncDeliveryStatus = useCallback(async (replace = true) => {
    if (request.current && !replace) return
    request.current?.abort()
    if (replace) quotaRequest.current?.abort()
    const controller = new AbortController()
    request.current = controller
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(15_000)])
    const readQuota = (force: boolean) => {
      if (platform !== 'boss' || (!force && quotaRequest.current && !quotaRequest.current.signal.aborted)) return
      quotaRequest.current?.abort()
      quotaRequest.current = controller
      const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(15_000)])
      void fetch(`${api}/api/risk/status`, { cache: 'no-store', signal })
        .then(response => response.ok ? response.json() : null)
        .catch(() => null)
        .then(value => {
          if (controller.signal.aborted) return
          const next = value?.success === undefined || value.success === true ? value?.data : null
          const valid = [next?.remainingDeliveries, next?.remainingCardClicks].every(n => Number.isSafeInteger(n) && n >= 0) &&
            (next?.activeAlert === undefined || typeof next.activeAlert === 'boolean') &&
            (next?.cardQuotaError == null || typeof next.cardQuotaError === 'string')
          setQuota(previous => {
            // 不完整的单项额度不能解除另一项限制；已知接管需明确收到解除信号。
            if (valid && (!previous?.activeAlert || next.activeAlert !== undefined)) return next
            if (next?.activeAlert === true) return { ...previous, activeAlert: true }
            if (bossBlock(previous, true)) return previous
            if (!bossBlock(next) && (!previous || bossBlock(previous))) return previous
            return { ...previous, cardQuotaError: 'BOSS 额度信息不完整，请刷新任务状态后核实' }
          })
        })
        .finally(() => { if (quotaRequest.current === controller) quotaRequest.current = null })
    }
    try {
      const response = await fetch(`${api}/api/${platform}/status`, { cache: 'no-store', signal })
      const data = response.ok ? await response.json() : null
      if (controller.signal.aborted) return
      if (typeof data?.isRunning !== 'boolean' || (data.isStopping !== undefined &&
        (typeof data.isStopping !== 'boolean' || (data.isStopping && !data.isRunning)))) throw new Error('平台状态不完整')
      // 首次打开也可能恰好遇到最后一岗结算。先确认平台状态，额度异步读取，不阻塞停止。
      readQuota(replace || (wasRunning.current && !data.isRunning))
      wasRunning.current = data.isRunning
      setIsDelivering(data.isRunning)
      // 旧服务没有停止字段时，受理后仍需等待平台确认退出。
      if (!data.isRunning || data.isStopping !== undefined) setStopPending(data.isStopping === true)
      setLastSummary(typeof data.lastSummary === 'string' ? data.lastSummary : '')
      setLastRun(data.lastRun)
      if (typeof data.isLoggedIn === 'boolean') onLogin?.(data.isLoggedIn)
      setStatusRead('ready')
    } catch {
      // 保留上次的停止入口，未读取到可信状态前禁止启动新操作。
      if (!controller.signal.aborted) setStatusRead('failed')
    } finally {
      if (request.current === controller) request.current = null
    }
  }, [api, platform, onLogin])

  useEffect(() => {
    const refresh = () => void syncDeliveryStatus(false)
    refresh()
    window.addEventListener('focus', refresh)
    return () => {
      window.removeEventListener('focus', refresh)
      request.current?.abort()
      quotaRequest.current?.abort()
      request.current = null
      quotaRequest.current = null
      wasRunning.current = false
    }
  }, [syncDeliveryStatus])

  const polling = isDelivering || statusRead === 'failed'
  useEffect(() => {
    if (!polling) return
    const timer = window.setInterval(() => void syncDeliveryStatus(false), 4000)
    return () => window.clearInterval(timer)
  }, [polling, syncDeliveryStatus])

  const stop = { pending: stopPending, accepted: () => setStopPending(true) }
  return { isDelivering, setIsDelivering, lastSummary, lastRun, quota, statusRead, syncDeliveryStatus, stop }
}
