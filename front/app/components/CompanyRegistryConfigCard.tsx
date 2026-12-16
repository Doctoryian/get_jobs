'use client'

import { useState } from 'react'
import { Building2, CheckCircle2, Loader2, Save } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { API_BASE } from '@/lib/api'

/**
 * 可选合规企业工商 API 配置卡片（默认折叠且按需加载，不在 /ai-config 首屏产生多余请求）。
 */
export default function CompanyRegistryConfigCard() {
  const [open, setOpen] = useState(false)
  const [loaded, setLoaded] = useState(false)
  const [busy, setBusy] = useState(false)
  const [apiUrl, setApiUrl] = useState('')
  const [apiHeader, setApiHeader] = useState('Authorization')
  const [apiKey, setApiKey] = useState('')
  const [keyConfigured, setKeyConfigured] = useState(false)
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null)

  async function loadConfig() {
    setBusy(true)
    setMessage(null)
    try {
      const res = await fetch(`${API_BASE}/api/company/registry-config`, { cache: 'no-store' })
      const json = await res.json()
      if (!res.ok || !json?.success) throw new Error(json?.message || '读取工商接口配置失败')
      setApiUrl(json.data?.apiUrl || '')
      setApiHeader(json.data?.apiHeader || 'Authorization')
      setKeyConfigured(Boolean(json.data?.apiKeyConfigured))
      setLoaded(true)
    } catch (e) {
      setMessage({ ok: false, text: e instanceof Error ? e.message : '读取失败' })
    } finally {
      setBusy(false)
    }
  }

  async function saveConfig(clearKey = false) {
    setBusy(true)
    setMessage(null)
    try {
      const res = await fetch(`${API_BASE}/api/company/registry-config`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ apiUrl, apiHeader, apiKey, clearKey }),
      })
      const json = await res.json()
      if (!res.ok || !json?.success) throw new Error(json?.message || '保存失败')
      setApiUrl(json.data?.apiUrl || '')
      setApiHeader(json.data?.apiHeader || 'Authorization')
      setKeyConfigured(Boolean(json.data?.apiKeyConfigured))
      setApiKey('')
      setMessage({ ok: true, text: clearKey ? '已清除工商 API 密钥。' : '工商查询 API 配置已保存（仅允许 HTTPS 外部接口）。' })
    } catch (e) {
      setMessage({ ok: false, text: e instanceof Error ? e.message : '保存失败' })
    } finally {
      setBusy(false)
    }
  }

  return (
    <Card>
      <CardHeader className="pb-3">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <CardTitle className="flex items-center gap-2 text-base">
              <Building2 className="size-4 text-primary" aria-hidden />
              企业工商查询接口（可选 · 站内企业档案增强）
            </CardTitle>
            <CardDescription className="mt-1">
              默认使用本机四平台企业画像 + 粘贴企查查文本解析 + AI 企业深评，无需额外配置。若你购买了企查查/天眼查开放平台或阿里云市场合规工商 API，可在此填入以一键拉取成立年限与参保人数并缓存。
            </CardDescription>
          </div>
          <Button
            type="button"
            size="sm"
            variant="outline"
            onClick={() => {
              const next = !open
              setOpen(next)
              if (next && !loaded) void loadConfig()
            }}
          >
            {open ? '收起配置' : '展开配置'}
          </Button>
        </div>
      </CardHeader>
      {open && (
        <CardContent className="space-y-4">
          <div className="grid gap-4 md:grid-cols-2">
            <div className="space-y-1.5 md:col-span-2">
              <Label htmlFor="company-api-url">HTTPS 接口 URL（支持 {'{company}'} 占位符）</Label>
              <Input
                id="company-api-url"
                value={apiUrl}
                onChange={e => setApiUrl(e.target.value)}
                placeholder="例如 https://api.example.com/company/info?keyword={company}"
              />
            </div>
            <div className="space-y-1.5">
              <Label htmlFor="company-api-header">鉴权请求头</Label>
              <Input
                id="company-api-header"
                value={apiHeader}
                onChange={e => setApiHeader(e.target.value)}
                placeholder="默认 Authorization（自动补 APPCODE 前缀）"
              />
            </div>
            <div className="space-y-1.5">
              <Label htmlFor="company-api-key">API Key / AppCode</Label>
              <Input
                id="company-api-key"
                type="password"
                value={apiKey}
                onChange={e => setApiKey(e.target.value)}
                placeholder={keyConfigured ? '已保存，留空保留原密钥' : '粘贴你的工商接口密钥'}
                autoComplete="new-password"
              />
            </div>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <Button type="button" size="sm" disabled={busy} onClick={() => void saveConfig(false)}>
              {busy ? <Loader2 className="mr-1 size-3.5 animate-spin" /> : <Save className="mr-1 size-3.5" />}
              保存工商接口配置
            </Button>
            {keyConfigured && (
              <Button type="button" size="sm" variant="ghost" disabled={busy} onClick={() => void saveConfig(true)}>
                清除已存密钥
              </Button>
            )}
            {message && (
              <span className={`inline-flex items-center gap-1 text-xs ${message.ok ? 'text-emerald-600 dark:text-emerald-400' : 'text-rose-600 dark:text-rose-400'}`}>
                {message.ok && <CheckCircle2 className="size-3.5" />}
                {message.text}
              </span>
            )}
          </div>
        </CardContent>
      )}
    </Card>
  )
}
