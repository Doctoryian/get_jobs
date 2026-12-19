'use client'

import { useCallback, useEffect, useState } from 'react'
import { Building2, Loader2, Save } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { API_BASE } from '@/lib/api'

type Registry = { apiUrl: string; apiHeader: string; apiKeyConfigured: boolean; configured: boolean; needsRepair?: boolean }
const endpoint = API_BASE + '/api/company/registry-config'

export default function CompanyRegistryConfigCard() {
  const [saved, setSaved] = useState<Registry>()
  const [busy, setBusy] = useState<'load' | 'save' | 'clear' | null>('load')
  const [form, setForm] = useState({ apiUrl: '', apiHeader: 'Authorization', apiKey: '' })
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null)

  const accept = useCallback((data: Registry) => {
    if (typeof data?.apiUrl !== 'string' || typeof data.apiHeader !== 'string'
      || typeof data.apiKeyConfigured !== 'boolean' || typeof data.configured !== 'boolean') throw new Error()
    setSaved(data)
    setForm({ apiUrl: data.apiUrl, apiHeader: data.apiHeader, apiKey: '' })
  }, [])

  const load = useCallback(async (signal?: AbortSignal) => {
    setBusy('load')
    setMessage(null)
    try {
      const res = await fetch(endpoint, { cache: 'no-store', signal })
      const json = await res.json()
      if (!res.ok || !json.success) throw new Error()
      if (!signal?.aborted) accept(json.data)
    } catch {
      if (!signal?.aborted) setMessage({ ok: false, text: '无法读取工商接口配置，请检查本机授权后重试。' })
    } finally {
      if (!signal?.aborted) setBusy(null)
    }
  }, [accept])

  useEffect(() => {
    const controller = new AbortController()
    void load(controller.signal)
    return () => controller.abort()
  }, [load])

  function edit(patch: Partial<typeof form>) {
    const resetKey = !!form.apiKey && (patch.apiUrl != null || patch.apiHeader != null)
    setForm({ ...form, ...patch, ...(resetKey && { apiKey: '' }) })
    setMessage(resetKey ? { ok: false, text: '地址或请求头已变更，请重新输入专用密钥。' } : null)
  }

  async function save(clearKey = false) {
    if (!saved || busy) return
    if (clearKey && !window.confirm('清除本机已存的工商密钥并放弃此处未保存的输入？已有企业档案不会删除。')) return
    setBusy(clearKey ? 'clear' : 'save')
    setMessage(null)
    try {
      const fields = clearKey ? { apiUrl: saved.apiUrl, apiHeader: saved.apiHeader, apiKey: '' } : form
      const res = await fetch(endpoint, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ ...fields, clearKey }),
      })
      const json = await res.json()
      if (!res.ok || !json.success) {
        setMessage({ ok: false, text: res.status === 401 ? '本机授权已失效，请刷新后重新授权。' : json.message || '保存失败，请检查接口配置。' })
        return
      }
      if (clearKey && json.data?.apiKeyConfigured !== false) throw new Error()
      accept(json.data)
      setMessage({ ok: true, text: clearKey ? '已清除工商密钥。' : '配置已保存，未发起工商查询。' })
    } catch {
      setMessage({ ok: false, text: '未能确认保存结果，请刷新后核对工商配置。' })
    } finally {
      setBusy(null)
    }
  }

  return (
    <Card aria-busy={!!busy}>
      <CardHeader className="pb-4">
        <CardTitle className="flex items-center gap-2"><Building2 className="size-5 text-primary" aria-hidden />工商查询 API</CardTitle>
        <CardDescription>可选服务，Get Job 不提供工商密钥。没有接口也能在企业档案里手动填写或粘贴企查查文本。</CardDescription>
      </CardHeader>
      <CardContent className="space-y-4 text-sm">
        {!saved && (busy ? <p role="status">正在读取本机配置…</p> :
          <Button type="button" variant="outline" onClick={() => void load()}>重新读取</Button>)}
        {saved && <>
          <div className="rounded-xl border bg-muted/40 px-3 py-2.5">
            <strong>{saved.needsRepair ? '旧配置不可用，请重新填写' : saved.configured ? '已配置 · 按需查询' : '未完成配置'}</strong>
            <span className="ml-2 text-muted-foreground">{saved.apiKeyConfigured ? '密钥已保存，不回显' : '未保存密钥'}</span>
          </div>
          <fieldset disabled={!!busy} className="grid min-w-0 gap-4 md:grid-cols-2">
            <div className="space-y-2 md:col-span-2">
              <Label htmlFor="company-api-url">HTTPS 接口地址</Label>
              <Input id="company-api-url" value={form.apiUrl} autoComplete="off" spellCheck={false}
                onChange={e => edit({ apiUrl: e.target.value })} placeholder="https://api.test/?q={company}" />
              <p className="text-xs leading-5 text-muted-foreground">只在路径或查询参数中使用 <code>{'{company}'}</code>，省略时会追加 keyword 参数。不要把密钥写入地址。</p>
            </div>
            <div className="space-y-2">
              <Label htmlFor="company-api-header">鉴权请求头</Label>
              <Input id="company-api-header" value={form.apiHeader} autoComplete="off" spellCheck={false}
                onChange={e => edit({ apiHeader: e.target.value })} placeholder="Authorization" />
              <p className="text-xs leading-5 text-muted-foreground">使用 Authorization 且只填密钥时，自动添加 APPCODE 前缀。</p>
            </div>
            <div className="space-y-2">
              <Label htmlFor="company-api-key">工商 API Key / AppCode</Label>
              <Input id="company-api-key" type="password" value={form.apiKey} autoComplete="new-password" spellCheck={false}
                onChange={e => edit({ apiKey: e.target.value })} placeholder={saved.apiKeyConfigured ? '留空保留原密钥' : '填写工商接口专用密钥'} />
              <p className="text-xs leading-5 text-muted-foreground">修改地址或请求头时，请重新填写专用密钥或先清除原密钥。</p>
            </div>
          </fieldset>
          <div className="flex flex-wrap gap-2">
            <Button type="button" disabled={!!busy} onClick={() => void save()}>
              {busy === 'save' ? <Loader2 className="animate-spin" /> : <Save />}保存工商接口配置
            </Button>
            {saved.apiKeyConfigured && <Button type="button" variant="outline" disabled={!!busy} onClick={() => void save(true)}>
              清除已存密钥
            </Button>}
          </div>
        </>}
        {message && <p role={message.ok ? 'status' : 'alert'} className={message.ok ? 'text-emerald-800 dark:text-emerald-300' : 'text-destructive'}>{message.text}</p>}
        <p className="border-t pt-4 leading-6 text-muted-foreground">在企业档案点击「拉取工商 API」才会向你配置的服务商发送公司名和工商凭据，可能产生费用。不会使用 AI 或 Jev 密钥。</p>
      </CardContent>
    </Card>
  )
}
