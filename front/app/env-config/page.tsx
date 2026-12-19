'use client'

import { useCallback, useState, useEffect } from 'react'
import Link from 'next/link'
import { BiSave, BiKey, BiLinkExternal, BiCodeAlt, BiInfoCircle } from 'react-icons/bi'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import PageHeader from '@/app/components/PageHeader'
import { Checkbox } from '@/app/workspace/ui'
import { API_BASE } from '@/lib/api'
import { cn } from '@/lib/utils'

const EMPTY_DRAFT = { hookUrl: '', baseUrl: '', apiKey: '', model: '' }
const EMPTY_STATUS = {
  hookUrlConfigured: false, baseUrlConfigured: false, apiKeyConfigured: false, modelConfigured: false, botEnabled: false,
}
const FIELDS = {
  hookUrl: 'HOOK_URL', baseUrl: 'BASE_URL', apiKey: 'API_KEY', model: 'MODEL',
} as const
type Field = keyof typeof FIELDS

function savedPlaceholder(configured: boolean, example: string) {
  return configured ? '已配置，留空保留原值' : example
}

export default function EnvConfig() {
  const [draft, setDraft] = useState(EMPTY_DRAFT)
  const [status, setStatus] = useState(EMPTY_STATUS)
  const [clear, setClear] = useState<Partial<Record<Field, boolean>>>({})
  const [showApiKey, setShowApiKey] = useState(false)
  const [loading, setLoading] = useState(true)
  const [saving, setSaving] = useState(false)
  const [loadFailed, setLoadFailed] = useState(false)
  const [showSaveDialog, setShowSaveDialog] = useState(false)
  const [saveResult, setSaveResult] = useState<{ success: boolean; message: string } | null>(null)

  // 旧值从不进入表单。开关可以读回，其他字段只接收“是否配置”。
  const fetchConfig = useCallback(async () => {
    try {
      setLoading(true)
      setLoadFailed(false)
      const response = await fetch(`${API_BASE}/api/config`, {
        method: 'GET',
        headers: {
          'Content-Type': 'application/json',
        },
      })

      if (!response.ok) {
        throw new Error('获取配置失败')
      }

      const result = await response.json()

      if (!result.success || !result.data) throw new Error('获取配置失败')
      setStatus({
        hookUrlConfigured: result.data.hookUrlConfigured === true,
        baseUrlConfigured: result.data.baseUrlConfigured === true,
        apiKeyConfigured: result.data.apiKeyConfigured === true,
        modelConfigured: result.data.modelConfigured === true,
        botEnabled: result.data.botEnabled === true,
      })
    } catch {
      setLoadFailed(true)
    } finally {
      setLoading(false)
    }
  }, [])

  useEffect(() => {
    void fetchConfig()
  }, [fetchConfig])

  const handleSave = async () => {
    setSaving(true)
    try {
      const configMap: Record<string, string> = { BOT_IS_SEND: status.botEnabled ? '1' : '0' }
      for (const key of Object.keys(FIELDS) as Field[]) {
        if (clear[key]) configMap[FIELDS[key]] = ''
        else if (draft[key].trim()) configMap[FIELDS[key]] = draft[key].trim()
      }

      const response = await fetch(`${API_BASE}/api/config`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
        },
        body: JSON.stringify(configMap),
      })

      if (response.status === 400) {
        setSaveResult({ success: false, message: '请核对旧版 AI 地址和密钥格式。更换或清除地址时，需同时重填或清除原密钥。' })
        return
      }
      if (!response.ok) throw new Error('保存配置失败')

      const result = await response.json()

      if (result.success) {
        setDraft(EMPTY_DRAFT)
        setClear({})
        setShowApiKey(false)
        await fetchConfig()
        setSaveResult({ success: true, message: '保存成功' })
      } else {
        throw new Error('保存配置失败')
      }
    } catch {
      setSaveResult({ success: false, message: '保存配置失败：网络或服务异常。' })
    } finally {
      setSaving(false)
      setShowSaveDialog(true)
    }
  }

  const editDisabled = loading || loadFailed || saving

  function clearField(key: Field, configured: boolean, label: string) {
    if (!configured) return null
    return (
      <Checkbox
        checked={clear[key] === true}
        disabled={editDisabled}
        onChange={(e) => setClear({ ...clear, [key]: e.target.checked })}
      >
        保存时清除{label}
      </Checkbox>
    )
  }

  return (
    <div className="space-y-6">
      <PageHeader
        icon={<BiCodeAlt className="text-2xl" />}
        title="环境配置"
        subtitle="管理旧版 AI 参数与企业微信通知。"
        actions={
          <Button
            onClick={handleSave}
            size="sm"
            disabled={editDisabled}
          >
            <BiSave className="mr-1" /> 保存配置
          </Button>
        }
      />

      {loading && (
        <Card className="bg-muted">
          <CardContent className="pt-6">
            <p className="text-center text-sm text-muted-foreground">加载配置中...</p>
          </CardContent>
        </Card>
      )}
      {loadFailed && <div role="alert" className="flex flex-wrap items-center gap-3 text-sm">
        无法读取配置状态，已暂停保存。
        <Button type="button" variant="outline" onClick={fetchConfig}>重试加载</Button>
      </div>}

      <div className="space-y-6">
        {/* 企业微信 Webhook */}
        <Card className="animate-in fade-in slide-in-from-bottom-5 duration-700">
          <CardHeader className="flex items-start gap-4">
            <div className="min-w-0 space-y-2">
              <CardTitle className="flex items-center gap-2">
                <BiLinkExternal className="text-primary" />
                企业微信 Webhook
              </CardTitle>
              <CardDescription>配置企业微信群机器人，用于接收通知消息</CardDescription>
            </div>
            <div>
              <button
                type="button"
                role="switch"
                aria-checked={status.botEnabled}
                aria-label="企业微信发送开关"
                disabled={editDisabled}
                onClick={() => setStatus({ ...status, botEnabled: !status.botEnabled })}
                className={cn(
                  'relative inline-flex h-7 w-12 shrink-0 items-center rounded-full border transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring',
                  status.botEnabled ? 'border-transparent bg-primary' : 'border-input bg-muted'
                )}
              >
                <span
                  aria-hidden="true"
                  className={`h-5 w-5 rounded-full transition-transform ${status.botEnabled ? 'translate-x-6 bg-primary-foreground' : 'translate-x-0.5 bg-muted-foreground'}`}
                />
              </button>
            </div>
          </CardHeader>
          <CardContent>
            <div className="space-y-2">
              <Label htmlFor="hookUrl">Webhook URL</Label>
              <Input
                id="hookUrl"
                type="password"
                autoComplete="new-password"
                disabled={editDisabled || clear.hookUrl}
                value={draft.hookUrl}
                onChange={(e) => setDraft({ ...draft, hookUrl: e.target.value })}
                placeholder={savedPlaceholder(status.hookUrlConfigured, '输入新的企业微信 Webhook 地址')}
              />
              <p className="text-xs text-muted-foreground">
                企业微信群机器人地址，用于接收通知消息。
              </p>
              {clearField('hookUrl', status.hookUrlConfigured, ' Webhook')}
            </div>
          </CardContent>
        </Card>

        {/* API 配置 */}
        <Card className="animate-in fade-in slide-in-from-bottom-6 duration-700">
          <CardHeader>
            <CardTitle className="flex items-center gap-2">
              <BiCodeAlt className="text-primary" />
              API 配置
            </CardTitle>
            <CardDescription>
              仅在未启用独立服务商时使用。此处不会更新已启用的 DeepSeek 等服务商。
              <Link href="/ai-config?section=ai" prefetch={false} className="ml-1 text-primary underline">前往 AI 服务商设置</Link>
            </CardDescription>
          </CardHeader>
          <CardContent>
            <div className="grid grid-cols-1 md:grid-cols-2 gap-6">
              <div className="space-y-2">
                <Label htmlFor="baseUrl">API Base URL</Label>
                <Input
                  id="baseUrl"
                  type="text"
                  autoComplete="off"
                  disabled={editDisabled || clear.baseUrl}
                  value={draft.baseUrl}
                  onChange={(e) => setDraft({ ...draft, baseUrl: e.target.value })}
                  placeholder={savedPlaceholder(status.baseUrlConfigured, 'https://api.example.com/v1')}
                />
                {clearField('baseUrl', status.baseUrlConfigured, ' API 地址')}
              </div>

              <div className="space-y-2">
                <Label htmlFor="model">AI模型</Label>
                <Input
                  id="model"
                  type="text"
                  disabled={editDisabled || clear.model}
                  value={draft.model}
                  onChange={(e) => setDraft({ ...draft, model: e.target.value })}
                  placeholder={savedPlaceholder(status.modelConfigured, '输入模型名称')}
                />
                {clearField('model', status.modelConfigured, '模型名称')}
              </div>
            </div>
          </CardContent>
        </Card>

        {/* API 密钥 */}
        <Card className="animate-in fade-in slide-in-from-bottom-7 duration-700">
          <CardHeader>
            <CardTitle className="flex items-center gap-2">
              <BiKey className="text-primary" />
              API 密钥
            </CardTitle>
            <CardDescription>旧版 AI 密钥。更换接口地址时需重新输入密钥或勾选清除。</CardDescription>
          </CardHeader>
          <CardContent>
            <div className="space-y-2">
              <Label htmlFor="apiKey">API Key</Label>
              <div className="relative">
                <Input
                  id="apiKey"
                  type={showApiKey ? 'text' : 'password'}
                  autoComplete="new-password"
                  disabled={editDisabled || clear.apiKey}
                  value={draft.apiKey}
                  onChange={(e) => setDraft({ ...draft, apiKey: e.target.value })}
                  placeholder={savedPlaceholder(status.apiKeyConfigured, '输入新的 API Key')}
                />
                <Button
                  onClick={() => setShowApiKey(!showApiKey)}
                  variant="ghost"
                  size="sm"
                  className="absolute right-1 top-1/2 -translate-y-1/2 h-7"
                  type="button"
                  disabled={!draft.apiKey || editDisabled || clear.apiKey}
                >
                  {showApiKey ? '隐藏' : '显示'}
                </Button>
              </div>
              <p className="text-xs text-muted-foreground">
                此处只能替换或清除密钥，不能查看已保存的值。
              </p>
              {clearField('apiKey', status.apiKeyConfigured, ' API 密钥')}
            </div>
          </CardContent>
        </Card>

        {/* 安全提示 */}
        <Card className="border-primary/20 bg-primary/5 animate-in fade-in slide-in-from-bottom-8 duration-700">
          <CardContent className="pt-6">
            <div className="flex gap-3">
              <BiInfoCircle className="h-5 w-5 text-primary flex-shrink-0 mt-0.5" />
              <div>
                <p className="text-sm text-foreground">
                  配置保存在本机数据库。这里不显示已保存的值；留空不会覆盖，勾选「清除」后才会删除对应配置。
                </p>
              </div>
            </div>
          </CardContent>
        </Card>

        {/* 操作按钮已移至页头右上角 */}

        {/* 保存结果弹框 —— 与 Boss 配置一致样式 */}
        {showSaveDialog && saveResult && (
          <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/30" role="dialog" aria-modal="true">
            <div className="bg-white dark:bg-neutral-900 rounded-2xl shadow-2xl w-[92%] max-w-sm border border-gray-200 dark:border-neutral-800 animate-in fade-in zoom-in-95">
              <Card className="border-0">
                <CardHeader className="pb-2">
                  <CardTitle className="text-lg flex items-center gap-2">
                    <BiSave className={saveResult.success ? 'text-green-500' : 'text-red-500'} />
                    {saveResult.success ? '保存成功' : '保存失败'}
                  </CardTitle>
                </CardHeader>
                <CardContent className="pt-0">
                  <p className="text-sm text-muted-foreground mb-4">{saveResult.message}</p>
                  <div className="flex justify-end gap-2">
                    <Button
                      onClick={() => setShowSaveDialog(false)}
                      className={`rounded-full px-4 ${saveResult.success ? 'bg-gradient-to-r from-green-500 to-emerald-600 hover:from-green-600 hover:to-emerald-700 text-white' : 'bg-gradient-to-r from-red-500 to-rose-600 hover:from-red-600 hover:to-rose-700 text-white'}`}
                    >
                      知道了
                    </Button>
                  </div>
                </CardContent>
              </Card>
            </div>
          </div>
        )}
      </div>
    </div>
  )
}
