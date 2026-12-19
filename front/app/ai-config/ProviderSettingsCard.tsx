'use client'

import { useCallback, useEffect, useState } from 'react'
import { CheckCircle2, CircleAlert, Cloud, KeyRound, Loader2, RotateCcw, ShieldCheck, TestTubeDiagonal } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { API_BASE } from '@/lib/api'
import { cn } from '@/lib/utils'

type Provider = {
  key: string
  label: string
  note?: string
  defaultBaseUrl?: string
  defaultModel?: string
  baseUrlConfigured?: boolean
  baseUrlUpdatedAt?: string
  modelConfigured?: boolean
  apiKeyConfigured?: boolean
  apiKeyUpdatedAt?: string
  customEndpoint?: boolean
  configured?: boolean
}
type Snapshot = { providers: Provider[]; activeProvider?: string; unknownProvider?: boolean; legacyConfigured?: boolean }
type Action = 'test' | 'verify' | 'offline'
const url = API_BASE + '/api/ai/providers'

function initialDraft(provider?: Provider) {
  return {
    baseUrl: provider?.baseUrlConfigured ? '' : provider?.defaultBaseUrl || '',
    model: provider?.modelConfigured ? '' : provider?.defaultModel || '',
    apiKey: '',
  }
}

export default function ProviderSettingsCard() {
  const [snapshot, setSnapshot] = useState<Snapshot>()
  const [selected, setSelected] = useState('')
  const [form, setForm] = useState(initialDraft())
  const [busy, setBusy] = useState<Action | 'load' | null>('load')
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null)

  const accept = useCallback((data: Snapshot, providerKey?: string) => {
    const item = data.providers.find(p => p.key === (providerKey || data.activeProvider)) ?? data.providers[0]
    setSnapshot(data)
    setSelected(item.key)
    setForm(initialDraft(item))
  }, [])

  const load = useCallback(async (signal?: AbortSignal) => {
    try {
      const response = await fetch(url, { cache: 'no-store', signal })
      const data = await response.json()
      if (!response.ok || !data.success || !Array.isArray(data.providers) || !data.providers.length) throw new Error()
      if (!signal?.aborted) accept(data)
    } catch {
      if (!signal?.aborted) setMessage({ ok: false, text: '无法读取服务商配置，请检查本机授权后重试。' })
    } finally {
      if (!signal?.aborted) setBusy(null)
    }
  }, [accept])

  useEffect(() => {
    const controller = new AbortController()
    void load(controller.signal)
    return () => controller.abort()
  }, [load])

  const current = snapshot?.providers.find(p => p.key === selected)
  const active = snapshot?.providers.find(p => p.key === snapshot.activeProvider)
  const initial = initialDraft(current)
  const dirty = form.apiKey !== '' || initial.baseUrl !== form.baseUrl || initial.model !== form.model
  const keyTime = current?.apiKeyUpdatedAt?.replace('T', ' ').slice(0, 19)

  function edit(patch: Partial<typeof form>) {
    const resetKey = patch.baseUrl != null && patch.baseUrl !== form.baseUrl && !!form.apiKey
    setMessage(resetKey ? { ok: false, text: '地址已变更，请重新输入此地址的密钥。' } : null)
    setForm({ ...form, ...patch, ...(resetKey && { apiKey: '' }) })
  }

  function switchTo(item: Provider) {
    if (selected === item.key || busy) return
    if (dirty && !window.confirm('切换服务商将丢弃本卡片的未保存输入，是否继续？')) return
    setMessage(null)
    setSelected(item.key)
    setForm(initialDraft(item))
  }

  async function run(action: Action) {
    if (!current || busy) return
    const testing = action === 'test'
    if (current.customEndpoint && !form.baseUrl.trim() && form.apiKey.trim()
      && !window.confirm('新密钥将用于此前保存的自定义接口。若不确定目标，请取消并填写已核实的地址。是否继续？')) return
    if (action === 'offline' && !window.confirm('跳过联网验证并启用 ' + current.label + '？不正确的配置会影响后续 AI 调用。')) return
    setBusy(action)
    setMessage(null)
    try {
      const response = await fetch(testing ? url + '/test' : url, {
        method: testing ? 'POST' : 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          provider: selected, ...form, expectedBaseUrlUpdatedAt: current.baseUrlUpdatedAt,
          ...(!testing && { activate: true, verify: action === 'verify' }),
        }),
      })
      const result = await response.json()
      if (!response.ok || !result.success) {
        const text = response.status === 401 ? '本机授权已失效，请刷新页面并输入桌面访问码。'
          : result.message || '请求失败，请检查本机服务。'
        setMessage({ ok: false, text: text + (testing ? ' 未保存。' : ' 本次未写入。') })
        return
      }
      if (!testing) {
        if (result.activeProvider !== selected || !Array.isArray(result.providers)
          || !result.providers.some((p: Provider) => p.key === selected && p.configured)
          || result.verified !== (action === 'verify')) {
          setMessage({ ok: false, text: '未能确认保存结果，请刷新后核对服务商与密钥写入时间。' })
          return
        }
        accept(result, selected)
      }
      setMessage({ ok: true, text: result.message || (testing ? '已核对模型，未保存。' : '已保存并启用。') })
    } catch {
      setMessage({ ok: false, text: testing ? '测试未完成，未写入配置。' : '未收到保存结果，请刷新后核对密钥写入时间。' })
    } finally {
      setBusy(null)
    }
  }

  return (
    <Card aria-busy={!!busy}>
      <CardHeader className="pb-4">
        <CardTitle className="flex items-center gap-2"><Cloud className="size-5 text-primary" aria-hidden />AI 服务商</CardTitle>
        <CardDescription>用于岗位匹配、简历诊断和内容生成。只修改密钥时，地址和模型可留空保留。</CardDescription>
      </CardHeader>
      <CardContent className="space-y-4">
        {!current && (busy ? <p role="status">正在读取本机配置…</p> :
          <Button variant="outline" onClick={() => { setBusy('load'); setMessage(null); void load() }}>重新读取</Button>)}
        {snapshot && current && <>
          <div className="flex flex-wrap gap-2" role="group" aria-label="选择 AI 服务商">
            {snapshot.providers.map(p => (
              <button key={p.key} type="button" disabled={!!busy} aria-pressed={p.key === selected}
                onClick={() => switchTo(p)}
                className={cn('inline-flex min-h-11 items-center gap-2 rounded-xl border px-3 py-2 text-sm font-medium transition-colors focus-visible:ring-2 focus-visible:ring-ring',
                  p.key === selected ? 'border-ring bg-accent text-accent-foreground' : 'bg-card hover:bg-muted')}>
                {p.label}
                {p.key === snapshot.activeProvider && <span className="rounded-md bg-primary/10 px-1.5 py-0.5 text-xs text-primary">{p.configured ? '启用中' : '待补全'}</span>}
                {p.configured && p.key !== snapshot.activeProvider && <span className="text-xs text-muted-foreground">已配置</span>}
              </button>
            ))}
          </div>
          {snapshot.unknownProvider && <p role="alert" className="text-sm text-destructive">原服务商无法识别，已暂停 AI 调用。请选择服务商重新启用。</p>}
          {active && !active.configured && <p role="alert" className="text-sm text-destructive">{active.label} 的配置不完整，AI 调用已暂停。请核对预填项、补齐缺少的内容后重新启用。</p>}
          {!snapshot.activeProvider && !snapshot.unknownProvider && snapshot.legacyConfigured &&
            <p className="text-sm">当前使用旧版环境配置。启用服务商后将不再读取旧版密钥。</p>}
          <div className="flex flex-wrap items-center gap-x-3 gap-y-1.5 rounded-xl border bg-muted/40 px-3 py-2.5 text-sm">
            <KeyRound className="size-4 text-primary" aria-hidden />
            <strong>{current.label} · {current.apiKeyConfigured ? '密钥已保存' : '未保存密钥'}</strong>
            {keyTime && <span className="text-xs tabular-nums text-muted-foreground">上次写入 {keyTime}</span>}
            <span className="text-xs text-muted-foreground">{current.customEndpoint ? '已存自定义地址' : current.note}</span>
            {dirty && <span className="font-medium text-amber-800 dark:text-amber-300" role="status">有未保存的输入</span>}
          </div>
          <fieldset disabled={!!busy} className="grid min-w-0 gap-4 md:grid-cols-2">
            <div className="space-y-2">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <Label htmlFor="ai-base-url">Base URL</Label>
                {current.defaultBaseUrl && current.customEndpoint && <button type="button" onClick={() => edit({ baseUrl: current.defaultBaseUrl || '' })}
                  className="inline-flex items-center gap-1 text-xs font-medium text-primary hover:underline">
                  <RotateCcw className="size-3" aria-hidden />使用默认地址
                </button>}
              </div>
              <Input id="ai-base-url" value={form.baseUrl} autoComplete="off" spellCheck={false}
                onChange={e => edit({ baseUrl: e.target.value })}
                placeholder={current.baseUrlConfigured ? '已保存，更换地址需重填密钥' : 'https://api.example.com/v1'} />
            </div>
            <div className="space-y-2">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <Label htmlFor="ai-model">模型名称</Label>
                {current.defaultModel && <button type="button" onClick={() => edit({ model: current.defaultModel || '' })}
                  className="inline-flex items-center gap-1 text-xs font-medium text-primary hover:underline">
                  <RotateCcw className="size-3" aria-hidden />使用 {current.defaultModel}
                </button>}
              </div>
              <Input id="ai-model" value={form.model} onChange={e => edit({ model: e.target.value })}
                autoComplete="off" spellCheck={false} placeholder={current.modelConfigured ? '已保存，留空保留原模型' : '填写模型 ID'} />
            </div>
            <div className="space-y-2 md:col-span-2">
              <Label htmlFor="ai-key">API Key</Label>
              <Input id="ai-key" type="password" value={form.apiKey} autoComplete="new-password" spellCheck={false}
                aria-describedby="ai-key-hint" onChange={e => edit({ apiKey: e.target.value })}
                placeholder={current.apiKeyConfigured ? '不回显已存密钥，粘贴新值即可替换' : '只粘贴密钥，不含 Bearer 前缀'} />
              <p id="ai-key-hint" className="text-xs leading-5 text-muted-foreground">
                {form.apiKey ? '将使用新输入的密钥。' : current.apiKeyConfigured ? '密钥留空时使用该服务商已保存的密钥。' : ''}
                验证只查模型列表，不发送简历或岗位，不代表已测试生成。
              </p>
            </div>
          </fieldset>
          <div className="flex flex-wrap items-center gap-2">
            <Button type="button" disabled={!!busy} onClick={() => void run('verify')}>
              {busy === 'verify' ? <Loader2 className="animate-spin" /> : <ShieldCheck />}验证并启用
            </Button>
            <Button type="button" variant="outline" disabled={!!busy} onClick={() => void run('test')}>
              {busy === 'test' ? <Loader2 className="animate-spin" /> : <TestTubeDiagonal />}仅测试
            </Button>
            <Button type="button" variant="ghost" className="text-muted-foreground" disabled={!!busy}
              onClick={() => void run('offline')}>离线保存并启用</Button>
          </div>
        </>}
        {message && <p role={message.ok ? 'status' : 'alert'} className={cn(
          'flex items-start gap-2 rounded-xl border p-3 text-sm leading-5 [overflow-wrap:anywhere]',
          message.ok ? 'border-emerald-500/30 bg-emerald-500/5 text-emerald-800 dark:text-emerald-300' : 'border-destructive/25 bg-destructive/5 text-destructive',
        )}>
          {message.ok ? <CheckCircle2 className="size-4 shrink-0" /> : <CircleAlert className="size-4 shrink-0" />}
          {message.text}
        </p>}
      </CardContent>
    </Card>
  )
}
