'use client'

import Link from 'next/link'
import { useCallback, useEffect, useState } from 'react'
import { ArrowRight, Loader2, Power, Scale, ShieldCheck } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { API_BASE } from '@/lib/api'

type Settings = { enabled: boolean; credentialConfigured: boolean; available: boolean }
type Action = 'load' | 'toggle' | 'test'
const endpoint = API_BASE + '/api/match/jev/'

export default function JevSettingsCard() {
  const [settings, setSettings] = useState<Settings>()
  const [busy, setBusy] = useState<Action | null>('load')
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null)

  const request = useCallback(async (action: Action, enabled?: boolean, signal?: AbortSignal) => {
    setBusy(action)
    setMessage(null)
    try {
      const verify = action === 'test'
      const response = await fetch(endpoint + (verify ? 'test' : 'settings'), {
        method: verify ? 'POST' : action === 'toggle' ? 'PUT' : 'GET',
        cache: 'no-store', signal,
        ...(action === 'toggle' && {
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ enabled }),
        }),
      })
      const result = await response.json()
      if (signal?.aborted) return
      if (!response.ok) {
        setMessage({ ok: false, text: response.status === 401 ? '本机授权已失效，请刷新后重新授权。'
          : action === 'load' ? '读取 Jev 设置失败，请检查本机服务后重试。'
          : result.message || '操作未完成，请检查本机服务后重试。' })
        return
      }
      if (verify) {
        if (result.success !== true) throw new Error()
        setMessage({ ok: true, text: result.message || '已核对 TypeSafe 模型列表，未执行复评。' })
      } else {
        if (typeof result.enabled !== 'boolean' || typeof result.credentialConfigured !== 'boolean'
          || typeof result.available !== 'boolean' || (action === 'toggle' && result.enabled !== enabled)) throw new Error()
        setSettings(result)
        if (action === 'toggle') setMessage({ ok: true, text: enabled ? '已启用，尚未联网验证。' : '已停用，不影响 AI 服务商。' })
      }
    } catch {
      if (!signal?.aborted) setMessage({ ok: false, text: action === 'load' ? '读取 Jev 设置失败，请重试。'
        : action === 'test' ? '验证未完成，请检查本机服务和网络。' : '未确认启停结果，请刷新后核对。' })
    } finally {
      if (!signal?.aborted) setBusy(null)
    }
  }, [])

  useEffect(() => {
    const controller = new AbortController()
    void request('load', undefined, controller.signal)
    return () => controller.abort()
  }, [request])

  return (
    <Card aria-busy={!!busy}>
      <CardHeader className="pb-4">
        <CardTitle className="flex items-center gap-2"><Scale className="size-5 text-primary" aria-hidden />Jev 独立复评</CardTitle>
        <CardDescription>给候选岗位多一份判断，不改变原评分、投递门槛或 AI 服务商。启用不会自动发起复评。</CardDescription>
      </CardHeader>
      <CardContent className="space-y-4 text-sm">
        {!settings && (busy ? <p role="status">正在读取本机状态…</p> :
          <Button type="button" variant="outline" onClick={() => void request('load')}>重新读取</Button>)}
        {settings && <>
          <dl className="grid gap-3 sm:grid-cols-2">
            <div className="rounded-xl border bg-muted/40 p-4">
              <dt className="text-xs text-muted-foreground">本机环境变量 · <code>TYPESAFE_API_KEY</code></dt>
              <dd className="mt-1 font-medium">{settings.credentialConfigured ? '已检测到凭据' : '未检测到凭据'}</dd>
            </div>
            <div className="rounded-xl border bg-muted/40 p-4">
              <dt className="text-xs text-muted-foreground">候选岗位复评</dt>
              <dd className="mt-1 font-medium">{!settings.enabled ? '已停用' : settings.available ? '已启用 · 逐岗确认' : '不可用 · 请检查凭据'}</dd>
            </div>
          </dl>
          <p className="leading-6">在 Windows 用户环境变量中设置或更新 <code>TYPESAFE_API_KEY</code> 后，请从托盘完全退出并重启 Get Job。这里只保存启停偏好，不保存或显示密钥。</p>
          <div className="flex flex-wrap gap-2">
            <Button type="button" variant={settings.enabled ? 'outline' : 'default'}
              disabled={!!busy || (!settings.enabled && !settings.credentialConfigured)}
              onClick={() => void request('toggle', !settings.enabled)}>
              {busy === 'toggle' ? <Loader2 className="animate-spin" /> : <Power />}{settings.enabled ? '停用 Jev' : '启用 Jev'}
            </Button>
            <Button type="button" disabled={!!busy || !settings.available} onClick={() => void request('test')}>
              {busy === 'test' ? <Loader2 className="animate-spin" /> : <ShieldCheck />}验证 Jev
            </Button>
          </div>
        </>}
        {message && <p role={message.ok ? 'status' : 'alert'} className={message.ok ? 'text-emerald-800 dark:text-emerald-300' : 'text-destructive'}>{message.text}</p>}
        <div className="space-y-2 border-t pt-4 leading-6 text-muted-foreground">
          <p>「验证 Jev」只向 TypeSafe 查询模型列表，不发送岗位或简历。实际复评时，确认后才会向云端发送岗位名称、JD 和你填写的目标与技能，可能产生费用。</p>
          <Link href="/candidates" prefetch={false} className="inline-flex items-center gap-1 font-medium text-primary hover:underline">前往候选岗位<ArrowRight className="size-4" aria-hidden /></Link>
        </div>
      </CardContent>
    </Card>
  )
}
