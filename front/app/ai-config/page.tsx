'use client'

import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import {
  BiSave,
  BiBrain,
  BiInfoCircle,
  BiBell,
  BiCloudUpload,
  BiCheckCircle,
  BiErrorCircle,
  BiTestTube,
  BiQr,
  BiRefresh,
  BiSend,
  BiX,
} from 'react-icons/bi'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { Textarea } from '@/components/ui/textarea'
import PageHeader from '@/app/components/PageHeader'
import CompanyRegistryConfigCard from '@/app/components/CompanyRegistryConfigCard'
import { DESKTOP_WORKSPACE } from '@/app/workspace/navigation'
import { Checkbox, SelectField } from '@/app/workspace/ui'
import { API_BASE } from '@/lib/api'
import { encodeQrMatrix, qrSvgPath } from '@/lib/qrcode'

type ProviderItem = {
  key: string
  label: string
  note?: string
  defaultBaseUrl?: string
  defaultModel?: string
  baseUrlConfigured?: boolean
  modelConfigured?: boolean
  apiKeyConfigured?: boolean
  configured?: boolean
  active?: boolean
}

type FeishuReceiveType = 'open_id' | 'chat_id' | 'user_id' | 'email'
type ClawbotMode = 'ilink' | 'webhook'

type NotifyConfig = {
  feishuEnabled: boolean
  feishuConfigured: boolean
  feishuAppEnabled: boolean
  feishuAppConfigured: boolean
  feishuAppDomain: string
  feishuAppReceiveIdType: FeishuReceiveType
  feishuAppIdConfigured: boolean
  feishuAppSecretConfigured: boolean
  feishuAppReceiveIdConfigured: boolean
  wechatEnabled: boolean
  wechatConfigured: boolean
  clawbotEnabled: boolean
  clawbotMode: ClawbotMode
  clawbotConfigured: boolean
  clawbotBaseUrlConfigured: boolean
  defaultClawbotBaseUrl: string
  clawbotTokenConfigured: boolean
  clawbotUserConfigured: boolean
  clawbotContextConfigured: boolean
  clawbotWebhookConfigured: boolean
  clawbotWebhookTokenConfigured: boolean
  summaryEnabled: boolean
  everyN: number
  onStart: boolean
  onFinish: boolean
  dndEnabled: boolean
  dndStart: string
  dndEnd: string
  dndActiveNow: boolean
  clawbotRemoteEnabled: boolean
}

type AiRuntimeStats = {
  totalRequests: number
  totalRetries: number
  totalFailures: number
  scoreCacheHits: number
  scoreCacheMisses: number
  scoreCacheSize: number
  scoreCacheHitRate: number
  aiFailClosed: boolean
}

type RiskConfigState = {
  activeHoursEnabled: boolean
  activeStart: string
  activeEnd: string
  withinActiveHours: boolean
  aiFailClosed: boolean
  healthLabel: string
  healthSummary: string
}

const EMPTY_NOTIFY: NotifyConfig = {
  feishuEnabled: false,
  feishuConfigured: false,
  feishuAppEnabled: false,
  feishuAppConfigured: false,
  feishuAppDomain: 'https://open.feishu.cn',
  feishuAppReceiveIdType: 'open_id',
  feishuAppIdConfigured: false,
  feishuAppSecretConfigured: false,
  feishuAppReceiveIdConfigured: false,
  wechatEnabled: false,
  wechatConfigured: false,
  clawbotEnabled: false,
  clawbotMode: 'ilink',
  clawbotConfigured: false,
  clawbotBaseUrlConfigured: false,
  defaultClawbotBaseUrl: 'https://ilinkai.weixin.qq.com',
  clawbotTokenConfigured: false,
  clawbotUserConfigured: false,
  clawbotContextConfigured: false,
  clawbotWebhookConfigured: false,
  clawbotWebhookTokenConfigured: false,
  summaryEnabled: false,
  everyN: 0,
  onStart: true,
  onFinish: true,
  dndEnabled: true,
  dndStart: '23:00',
  dndEnd: '08:00',
  dndActiveNow: false,
  clawbotRemoteEnabled: false,
}

const EMPTY_NOTIFY_EDIT = {
  feishuWebhook: '',
  clearFeishu: false,
  feishuAppId: '',
  feishuAppSecret: '',
  feishuAppReceiveId: '',
  clearFeishuApp: false,
  wechatWebhook: '',
  clearWechat: false,
  clawbotBaseUrl: '',
  clawbotToken: '',
  clawbotToUserId: '',
  clawbotContextToken: '',
  clearClawbotIlink: false,
  clawbotWebhook: '',
  clawbotWebhookToken: '',
  clearClawbotWebhook: false,
}

const FEISHU_DOMAIN_OPTIONS: Readonly<Record<string, string>> = {
  'https://open.feishu.cn': '飞书国内版 (open.feishu.cn)',
  'https://open.larksuite.com': 'Lark 国际版 (open.larksuite.com)',
}

const FEISHU_RECEIVE_OPTIONS: Readonly<Record<FeishuReceiveType, string>> = {
  open_id: '个人私信 (open_id)',
  chat_id: '飞书群聊 (chat_id)',
  user_id: '租户用户 (user_id)',
  email: '企业邮箱 (email)',
}

function notifyStatus(data: Partial<NotifyConfig>): NotifyConfig {
  const receiveType =
    data.feishuAppReceiveIdType === 'chat_id' ||
    data.feishuAppReceiveIdType === 'user_id' ||
    data.feishuAppReceiveIdType === 'email'
      ? data.feishuAppReceiveIdType
      : 'open_id'
  const clawbotMode: ClawbotMode = data.clawbotMode === 'webhook' ? 'webhook' : 'ilink'
  return {
    feishuEnabled: data.feishuEnabled === true,
    feishuConfigured: data.feishuConfigured === true,
    feishuAppEnabled: data.feishuAppEnabled === true,
    feishuAppConfigured: data.feishuAppConfigured === true,
    feishuAppDomain:
      data.feishuAppDomain === 'https://open.larksuite.com'
        ? 'https://open.larksuite.com'
        : 'https://open.feishu.cn',
    feishuAppReceiveIdType: receiveType,
    feishuAppIdConfigured: data.feishuAppIdConfigured === true,
    feishuAppSecretConfigured: data.feishuAppSecretConfigured === true,
    feishuAppReceiveIdConfigured: data.feishuAppReceiveIdConfigured === true,
    wechatEnabled: data.wechatEnabled === true,
    wechatConfigured: data.wechatConfigured === true,
    clawbotEnabled: data.clawbotEnabled === true,
    clawbotMode,
    clawbotConfigured: data.clawbotConfigured === true,
    clawbotBaseUrlConfigured: data.clawbotBaseUrlConfigured === true,
    defaultClawbotBaseUrl: data.defaultClawbotBaseUrl || 'https://ilinkai.weixin.qq.com',
    clawbotTokenConfigured: data.clawbotTokenConfigured === true,
    clawbotUserConfigured: data.clawbotUserConfigured === true,
    clawbotContextConfigured: data.clawbotContextConfigured === true,
    clawbotWebhookConfigured: data.clawbotWebhookConfigured === true,
    clawbotWebhookTokenConfigured: data.clawbotWebhookTokenConfigured === true,
    summaryEnabled: data.summaryEnabled === true,
    everyN: data.everyN ?? 0,
    onStart: data.onStart !== false,
    onFinish: data.onFinish !== false,
    dndEnabled: data.dndEnabled !== false,
    dndStart: data.dndStart || '23:00',
    dndEnd: data.dndEnd || '08:00',
    dndActiveNow: data.dndActiveNow === true,
    clawbotRemoteEnabled: data.clawbotRemoteEnabled === true,
  }
}

function StatusPill({ ok, text }: { ok: boolean; text: string }) {
  return (
    <span
      className={
        'inline-flex items-center rounded-full border px-2 py-0.5 text-[11px] font-medium ' +
        (ok
          ? 'border-emerald-500/30 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
          : 'border-border bg-background text-muted-foreground')
      }
    >
      {text}
    </span>
  )
}

function QrPreview({ content }: { content: string }) {
  const svg = useMemo(() => {
    if (!content || content.startsWith('data:image/')) return null
    const matrix = encodeQrMatrix(content)
    return matrix ? qrSvgPath(matrix) : null
  }, [content])

  if (content.startsWith('data:image/')) {
    return (
      // eslint-disable-next-line @next/next/no-img-element
      <img
        src={content}
        alt="微信 ClawBot 扫码二维码"
        className="h-44 w-44 rounded-md border border-border bg-white p-2 object-contain"
      />
    )
  }
  if (!svg) {
    return (
      <div className="flex h-44 w-44 items-center justify-center rounded-md border border-border bg-white p-3 text-center text-xs text-slate-600">
        二维码内容过长，请打开下方链接确认
      </div>
    )
  }
  return (
    <svg
      role="img"
      aria-label="微信 ClawBot 扫码二维码"
      viewBox={svg.viewBox}
      shapeRendering="crispEdges"
      className="h-44 w-44 rounded-md border border-border bg-white p-2"
    >
      <rect width="100%" height="100%" fill="#ffffff" />
      <path d={svg.path} fill="#0f172a" />
    </svg>
  )
}

function Toggle({ value, onToggle, label }: { value: boolean; onToggle: () => void; label: string }) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={value}
      aria-label={label}
      onClick={onToggle}
      className={
        'inline-flex h-7 w-12 shrink-0 items-center rounded-full border transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring ' +
        (value ? 'border-transparent bg-primary' : 'border-input bg-muted')
      }
    >
      <span
        aria-hidden="true"
        className={'h-5 w-5 rounded-full transition-transform ' + (value ? 'translate-x-6 bg-primary-foreground' : 'translate-x-0.5 bg-muted-foreground')}
      />
    </button>
  )
}

export default function AiConfigPage() {
  const [aiConfig, setAiConfig] = useState({ introduce: '', prompt: '' })
  const [loading, setLoading] = useState(false)
  const [enableAi, setEnableAi] = useState<number>(0)
  const [strategyMessage, setStrategyMessage] = useState<{ ok: boolean; text: string } | null>(null)

  // AI 供应商
  const [providers, setProviders] = useState<ProviderItem[]>([])
  const [activeProvider, setActiveProvider] = useState<string>('')
  const [selectedProvider, setSelectedProvider] = useState<string>('deepseek')
  const [aiForm, setAiForm] = useState({ baseUrl: '', model: '', apiKey: '' })
  const [aiBusy, setAiBusy] = useState(false)
  const [aiMessage, setAiMessage] = useState<{ ok: boolean; text: string } | null>(null)
  const [aiStats, setAiStats] = useState<AiRuntimeStats | null>(null)
  const [riskCfg, setRiskCfg] = useState<RiskConfigState>({
    activeHoursEnabled: true,
    activeStart: '08:30',
    activeEnd: '22:30',
    withinActiveHours: true,
    aiFailClosed: true,
    healthLabel: '风控健康',
    healthSummary: '',
  })
  const [riskBusy, setRiskBusy] = useState(false)
  const [riskMessage, setRiskMessage] = useState<{ ok: boolean; text: string } | null>(null)

  // 统一通知
  const [notify, setNotify] = useState<NotifyConfig>(EMPTY_NOTIFY)
  const [notifyLoaded, setNotifyLoaded] = useState(false)
  const [notifyEdit, setNotifyEdit] = useState(EMPTY_NOTIFY_EDIT)
  const [notifyBusy, setNotifyBusy] = useState(false)
  const [notifyMessage, setNotifyMessage] = useState<{ ok: boolean; text: string } | null>(null)

  // 微信 ClawBot 扫码绑定 & 会话同步状态
  const [qrState, setQrState] = useState<{
    qrcode: string
    content: string
    status: string
    message: string
    baseUrl: string
  } | null>(null)
  const [clawbotBusy, setClawbotBusy] = useState(false)
  const qrTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null)
  const qrAbortRef = useRef<AbortController | null>(null)

  const stopQrPolling = useCallback(() => {
    if (qrTimerRef.current) {
      clearTimeout(qrTimerRef.current)
      qrTimerRef.current = null
    }
    if (qrAbortRef.current) {
      qrAbortRef.current.abort()
      qrAbortRef.current = null
    }
  }, [])

  useEffect(() => stopQrPolling, [stopQrPolling])

  const fetchAiConfig = useCallback(async () => {
    try {
      const response = await fetch(API_BASE + '/api/ai/config')
      const result = await response.json()
      if (result.success && result.data) {
        setAiConfig({
          introduce: result.data.introduce || '',
          prompt: result.data.prompt || '',
        })
      }
    } catch (error) {
      console.error('加载AI配置失败:', error)
    }
  }, [])

  const fetchEnableAi = useCallback(async () => {
    if (DESKTOP_WORKSPACE) return
    try {
      const response = await fetch(API_BASE + '/api/boss/config')
      if (!response.ok) return
      const result = await response.json()
      const raw = result?.config?.enableAi
      const val = String(raw ?? '').trim().toLowerCase()
      setEnableAi(val === '1' || val === 'true' || val === 'on' ? 1 : Number(raw) === 1 ? 1 : 0)
    } catch (e) {
      console.error('加载enable_ai失败:', e)
    }
  }, [])

  const fetchProviders = useCallback(async () => {
    try {
      const response = await fetch(API_BASE + '/api/ai/providers')
      const result = await response.json()
      const list: ProviderItem[] = result.providers || []
      setProviders(list)
      const active = result.activeProvider || ''
      setActiveProvider(active)
      const initial = active || list[0]?.key || 'deepseek'
      setSelectedProvider(initial)
    } catch (error) {
      console.error('加载AI供应商失败:', error)
    }
  }, [])

  const fetchNotify = useCallback(async () => {
    try {
      const response = await fetch(API_BASE + '/api/notify/config')
      const result = await response.json()
      if (result.success && result.data) {
        setNotify(notifyStatus(result.data))
        setNotifyLoaded(true)
      } else {
        setNotifyMessage({ ok: false, text: '无法读取通知配置，暂不能保存。' })
      }
    } catch {
      setNotifyMessage({ ok: false, text: '无法读取通知配置，暂不能保存。' })
    }
  }, [])

  const fetchRuntimeGuard = useCallback(async () => {
    try {
      const [statsRes, riskRes] = await Promise.all([
        fetch(API_BASE + '/api/ai/stats'),
        fetch(API_BASE + '/api/risk/status'),
      ])
      if (statsRes.ok) {
        const sj = await statsRes.json()
        if (sj?.success && sj.data) setAiStats(sj.data)
      }
      if (riskRes.ok) {
        const rj = await riskRes.json()
        if (rj?.success && rj.data) {
          setRiskCfg({
            activeHoursEnabled: rj.data.activeHoursEnabled !== false,
            activeStart: rj.data.activeStart || '08:30',
            activeEnd: rj.data.activeEnd || '22:30',
            withinActiveHours: rj.data.withinActiveHours !== false,
            aiFailClosed: rj.data.aiFailClosed !== false,
            healthLabel: rj.data.healthLabel || '风控健康',
            healthSummary: rj.data.healthSummary || '',
          })
        }
      }
    } catch {
      // ignore offline
    }
  }, [])

  const saveRiskGuard = async () => {
    setRiskBusy(true)
    setRiskMessage(null)
    try {
      const res = await fetch(API_BASE + '/api/risk/config', {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          activeHoursEnabled: riskCfg.activeHoursEnabled,
          activeStart: riskCfg.activeStart,
          activeEnd: riskCfg.activeEnd,
          aiFailClosed: riskCfg.aiFailClosed,
        }),
      })
      const json = await res.json()
      if (res.ok && json?.success) {
        setRiskMessage({ ok: true, text: json.message || '风控护号策略已保存' })
        void fetchRuntimeGuard()
      } else {
        setRiskMessage({ ok: false, text: json?.message || '保存失败' })
      }
    } catch {
      setRiskMessage({ ok: false, text: '保存失败，请检查后端连接' })
    } finally {
      setRiskBusy(false)
    }
  }

  useEffect(() => {
    fetchAiConfig()
    fetchEnableAi()
    fetchProviders()
    fetchNotify()
    fetchRuntimeGuard()
  }, [fetchAiConfig, fetchEnableAi, fetchProviders, fetchNotify, fetchRuntimeGuard])

  // 只为未配置的字段填入公开预设；已经保存的值不会进入表单。
  useEffect(() => {
    const item = providers.find((p) => p.key === selectedProvider)
    if (!item) return
    setAiForm({
      baseUrl: item.baseUrlConfigured ? '' : item.defaultBaseUrl || '',
      model: item.modelConfigured ? '' : item.defaultModel || '',
      apiKey: '',
    })
  }, [selectedProvider, providers])

  const toggleEnableAi = async () => {
    setStrategyMessage(null)
    const next = enableAi ? 0 : 1
    setEnableAi(next)
    try {
      const response = await fetch(API_BASE + '/api/boss/config', {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ enableAi: next }),
      })
      if (!response.ok) {
        throw new Error('HTTP ' + response.status)
      }
      setStrategyMessage({ ok: true, text: next ? '已启用 AI 生成招呼语' : '已关闭 AI 生成招呼语' })
    } catch (e) {
      console.error('更新enable_ai失败:', e)
      setEnableAi((prev) => (prev ? 0 : 1))
      setStrategyMessage({ ok: false, text: '切换失败，请确认本机授权与后端连接' })
    }
  }

  const handleSaveAiContent = async () => {
    setLoading(true)
    setStrategyMessage(null)
    try {
      const response = await fetch(API_BASE + '/api/ai/config', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(aiConfig),
      })
      const result = await response.json()
      if (response.ok && result.success) {
        setStrategyMessage({ ok: true, text: '生成策略（技能介绍与提示词）已保存' })
      } else {
        setStrategyMessage({ ok: false, text: '保存失败：' + (result.message || '请稍后重试') })
      }
    } catch (error) {
      console.error('保存AI配置失败:', error)
      setStrategyMessage({ ok: false, text: '保存失败，请检查后端服务连接' })
    } finally {
      setLoading(false)
    }
  }

  const saveProvider = async (activate: boolean) => {
    setAiBusy(true)
    setAiMessage(null)
    try {
      const response = await fetch(API_BASE + '/api/ai/providers', {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          provider: selectedProvider,
          baseUrl: aiForm.baseUrl,
          model: aiForm.model,
          apiKey: aiForm.apiKey,
          activate: activate ? 'true' : 'false',
        }),
      })
      const result = await response.json()
      if (result.success) {
        setProviders(result.providers || [])
        setActiveProvider(result.activeProvider || '')
        setAiForm({ baseUrl: '', model: '', apiKey: '' })
        setAiMessage({ ok: true, text: result.message || '已保存' })
      } else {
        setAiMessage({ ok: false, text: result.message || '保存失败' })
      }
    } catch (error) {
      setAiMessage({ ok: false, text: '保存失败，请检查后端服务连接' })
      console.error('保存供应商失败:', error)
    } finally {
      setAiBusy(false)
    }
  }

  const testAi = async () => {
    setAiBusy(true)
    setAiMessage(null)
    try {
      const response = await fetch(
        API_BASE + '/api/ai/chat?content=' + encodeURIComponent('用一句话确认你已就绪')
      )
      const result = await response.json()
      if (result.success) {
        setAiMessage({ ok: true, text: '连通正常：' + String(result.data).slice(0, 80) })
      } else {
        setAiMessage({ ok: false, text: '连通失败：' + (result.message || '未知错误') })
      }
    } catch (error) {
      setAiMessage({ ok: false, text: '连通失败，请检查 baseUrl 与网络' })
      console.error('测试AI失败:', error)
    } finally {
      setAiBusy(false)
    }
  }

  const saveNotify = async () => {
    setNotifyBusy(true)
    setNotifyMessage(null)
    try {
      const payload: Record<string, unknown> = {
        feishuEnabled: notify.feishuEnabled,
        feishuWebhook: notifyEdit.clearFeishu ? '' : notifyEdit.feishuWebhook.trim() || undefined,
        feishuAppEnabled: notify.feishuAppEnabled,
        feishuAppDomain: notify.feishuAppDomain,
        feishuAppReceiveIdType: notify.feishuAppReceiveIdType,
        feishuAppId: notifyEdit.clearFeishuApp ? '' : notifyEdit.feishuAppId.trim() || undefined,
        feishuAppSecret: notifyEdit.clearFeishuApp ? '' : notifyEdit.feishuAppSecret.trim() || undefined,
        feishuAppReceiveId: notifyEdit.clearFeishuApp ? '' : notifyEdit.feishuAppReceiveId.trim() || undefined,
        wechatEnabled: notify.wechatEnabled,
        wechatWebhook: notifyEdit.clearWechat ? '' : notifyEdit.wechatWebhook.trim() || undefined,
        clawbotEnabled: notify.clawbotEnabled,
        clawbotMode: notify.clawbotMode,
        clawbotBaseUrl: notifyEdit.clearClawbotIlink ? '' : notifyEdit.clawbotBaseUrl.trim() || undefined,
        clawbotToken: notifyEdit.clearClawbotIlink ? '' : notifyEdit.clawbotToken.trim() || undefined,
        clawbotToUserId: notifyEdit.clearClawbotIlink ? '' : notifyEdit.clawbotToUserId.trim() || undefined,
        clawbotContextToken: notifyEdit.clearClawbotIlink ? '' : notifyEdit.clawbotContextToken.trim() || undefined,
        clawbotWebhook: notifyEdit.clearClawbotWebhook ? '' : notifyEdit.clawbotWebhook.trim() || undefined,
        clawbotWebhookToken: notifyEdit.clearClawbotWebhook ? '' : notifyEdit.clawbotWebhookToken.trim() || undefined,
        summaryEnabled: notify.summaryEnabled,
        everyN: notify.everyN,
        onStart: notify.onStart,
        onFinish: notify.onFinish,
        dndEnabled: notify.dndEnabled,
        dndStart: notify.dndStart,
        dndEnd: notify.dndEnd,
        clawbotRemoteEnabled: notify.clawbotRemoteEnabled,
      }
      const response = await fetch(API_BASE + '/api/notify/config', {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
      })
      const result = await response.json()
      if (result.success) {
        setNotify(notifyStatus(result.data))
        setNotifyEdit(EMPTY_NOTIFY_EDIT)
        setNotifyMessage({ ok: true, text: '通知配置已保存' })
      } else {
        setNotifyMessage({ ok: false, text: result.message || '保存失败' })
      }
    } catch (error) {
      setNotifyMessage({ ok: false, text: '保存失败，请检查后端服务连接' })
      console.error('保存通知配置失败:', error)
    } finally {
      setNotifyBusy(false)
    }
  }

  const testNotify = async (channel: 'all' | 'feishu' | 'feishu_app' | 'wechat' | 'clawbot' = 'all') => {
    setNotifyBusy(true)
    setNotifyMessage(null)
    try {
      const response = await fetch(API_BASE + '/api/notify/test', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ channel }),
      })
      const result = await response.json()
      setNotifyMessage({
        ok: !!result.success,
        text: result.message || (result.success ? '测试消息已发送' : '发送失败'),
      })
    } catch (error) {
      setNotifyMessage({ ok: false, text: '发送失败，请检查后端服务连接' })
      console.error('测试通知失败:', error)
    } finally {
      setNotifyBusy(false)
    }
  }

  const startClawbotQr = async () => {
    stopQrPolling()
    setClawbotBusy(true)
    setNotifyMessage(null)
    try {
      const baseUrl = notifyEdit.clawbotBaseUrl.trim()
      const response = await fetch(API_BASE + '/api/notify/clawbot/qrcode', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(baseUrl ? { baseUrl } : {}),
      })
      const result = await response.json()
      if (!result.success || !result.qrcode || !result.qrcodeImgContent) {
        setNotifyMessage({ ok: false, text: result.message || '获取微信 ClawBot 二维码失败' })
        return
      }
      const qrCodeId = String(result.qrcode)
      setQrState({
        qrcode: qrCodeId,
        content: String(result.qrcodeImgContent),
        status: 'wait',
        message: result.message || '请使用微信扫描二维码确认绑定',
        baseUrl,
      })

      const controller = new AbortController()
      qrAbortRef.current = controller
      let consecutiveErrors = 0

      const pollOnce = async () => {
        if (controller.signal.aborted) return
        try {
          const query = new URLSearchParams({ qrcode: qrCodeId })
          if (baseUrl) query.set('baseUrl', baseUrl)
          const pollRes = await fetch(API_BASE + '/api/notify/clawbot/qrcode-status?' + query.toString(), {
            signal: controller.signal,
          })
          if (!pollRes.ok) {
            if (pollRes.status === 401 || pollRes.status === 403) {
              stopQrPolling()
              setQrState(null)
              setNotifyMessage({ ok: false, text: '本机授权已失效，请重新验证访问码后再扫码' })
              return
            }
            throw new Error('HTTP ' + pollRes.status)
          }
          consecutiveErrors = 0
          const poll = await pollRes.json()
          const st = String(poll.status || 'wait')
          if (st === 'confirmed') {
            stopQrPolling()
            if (poll.data) {
              setNotify(notifyStatus(poll.data))
            }
            setQrState(null)
            setNotifyMessage({
              ok: !!poll.saved,
              text: poll.message || '微信 ClawBot 已绑定并自动保存凭证',
            })
            return
          }
          if (st === 'expired') {
            stopQrPolling()
            setQrState((prev) =>
              prev ? { ...prev, status: 'expired', message: poll.message || '二维码已过期，请重新获取' } : null
            )
            return
          }
          setQrState((prev) =>
            prev ? { ...prev, status: st, message: poll.message || prev.message } : null
          )
        } catch (err) {
          if (controller.signal.aborted) return
          consecutiveErrors++
          if (consecutiveErrors >= 5) {
            stopQrPolling()
            setQrState((prev) =>
              prev ? { ...prev, status: 'expired', message: '轮询多次失败，请检查网络后重新获取二维码' } : null
            )
            console.warn('ClawBot 扫码状态轮询中断:', err)
            return
          }
        }
        if (!controller.signal.aborted) {
          qrTimerRef.current = setTimeout(pollOnce, 2200)
        }
      }
      qrTimerRef.current = setTimeout(pollOnce, 2200)
    } catch (error) {
      setNotifyMessage({ ok: false, text: '无法发起微信 ClawBot 扫码绑定' })
      console.error('ClawBot 扫码初始化失败:', error)
    } finally {
      setClawbotBusy(false)
    }
  }

  const syncClawbotSession = async () => {
    setClawbotBusy(true)
    setNotifyMessage(null)
    try {
      const response = await fetch(API_BASE + '/api/notify/clawbot/sync-session', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ timeoutSeconds: 8 }),
      })
      const result = await response.json()
      if (result.data) {
        setNotify(notifyStatus(result.data))
      }
      setNotifyMessage({
        ok: !!result.synced,
        text: result.message || (result.synced ? '已同步最新会话' : '暂未收到微信新消息'),
      })
    } catch (error) {
      setNotifyMessage({ ok: false, text: '同步微信 ClawBot 会话失败，请检查后端连接' })
      console.error('同步 ClawBot 会话失败:', error)
    } finally {
      setClawbotBusy(false)
    }
  }

  const current = providers.find((p) => p.key === selectedProvider)
  const receivePlaceholder =
    notify.feishuAppReceiveIdType === 'chat_id'
      ? '输入群聊 chat_id（例如 oc_xxxxxxxx）'
      : notify.feishuAppReceiveIdType === 'user_id'
        ? '输入租户内 user_id'
        : notify.feishuAppReceiveIdType === 'email'
          ? '输入企业邮箱地址'
          : '输入接收人 open_id（例如 ou_xxxxxxxx）'

  return (
    <div className="space-y-6">
      <PageHeader
        icon={<BiBrain className="text-2xl" />}
        title="AI 与通知"
        subtitle="按需设置模型、生成策略，以及飞书与微信的统一消息提醒。"
        actions={
          <Button
            onClick={handleSaveAiContent}
            size="sm"
            type="button"
            disabled={loading}
          >
            <BiSave className="mr-1" /> 保存生成策略
          </Button>
        }
      />

      <div className="space-y-6">
        {/* AI 服务商 */}
        <Card className="animate-in fade-in slide-in-from-bottom-4 duration-500">
          <CardHeader>
            <CardTitle className="flex items-center gap-2">
              <BiCloudUpload className="text-primary" />
              AI 服务商
            </CardTitle>
            <CardDescription>
              选择服务商后填入自己的 API Key，再保存并启用。已保存的值不显示，留空保留原配置。
            </CardDescription>
          </CardHeader>
          <CardContent className="space-y-5">
            <div className="flex flex-wrap gap-2">
              {providers.map((p) => {
                const isSelected = p.key === selectedProvider
                const isActive = p.key === activeProvider
                return (
                  <button
                    key={p.key}
                    type="button"
                    aria-pressed={isSelected}
                    onClick={() => { setSelectedProvider(p.key); setAiMessage(null) }}
                    className={
                      'min-h-11 rounded-md border px-4 py-2 text-sm transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring ' +
                      (isSelected
                        ? 'border-ring bg-accent text-accent-foreground'
                        : 'border-border bg-card text-foreground hover:bg-muted')
                    }
                  >
                    {p.label}
                    {isActive ? <span className="ml-2 text-xs text-accent-foreground">启用中</span> : null}
                    {p.configured && !isActive ? <span className="ml-2 text-xs text-muted-foreground">已配置</span> : null}
                  </button>
                )
              })}
            </div>

            {current?.note ? (
              <p className="text-xs text-muted-foreground">{current.note}</p>
            ) : null}

            <div className="grid gap-4 md:grid-cols-2">
              <div className="space-y-2">
                <Label htmlFor="ai-base-url">Base URL</Label>
                <Input
                  id="ai-base-url"
                  value={aiForm.baseUrl}
                  onChange={(e) => setAiForm({ ...aiForm, baseUrl: e.target.value })}
                  autoComplete="off"
                  placeholder={current?.baseUrlConfigured ? '已配置，留空保留原值' : current?.defaultBaseUrl || 'https://api.example.com/v1'}
                />
              </div>
              <div className="space-y-2">
                <Label htmlFor="ai-model">模型名称</Label>
                <Input
                  id="ai-model"
                  value={aiForm.model}
                  onChange={(e) => setAiForm({ ...aiForm, model: e.target.value })}
                  placeholder={current?.modelConfigured ? '已配置，留空保留原值' : current?.defaultModel || '例如 deepseek-chat'}
                />
              </div>
            </div>

            <div className="space-y-2">
              <Label htmlFor="ai-key">API Key</Label>
              <Input
                id="ai-key"
                type="password"
                value={aiForm.apiKey}
                onChange={(e) => setAiForm({ ...aiForm, apiKey: e.target.value })}
                placeholder={current?.apiKeyConfigured ? '已配置，留空保留原值' : '粘贴你的 API Key'}
                autoComplete="new-password"
              />
            </div>

            <div className="flex flex-wrap items-center gap-3">
              <Button type="button" onClick={() => saveProvider(true)} disabled={!current || aiBusy}>
                <BiSave className="mr-1" /> 保存并启用
              </Button>
              <Button type="button" variant="outline" onClick={testAi} disabled={aiBusy}>
                <BiTestTube className="mr-1" /> 测试连通
              </Button>
              {aiMessage ? (
                <span className={'flex items-center gap-1 text-sm ' + (aiMessage.ok ? 'text-emerald-600 dark:text-emerald-400' : 'text-rose-600 dark:text-rose-400')}>
                  {aiMessage.ok ? <BiCheckCircle /> : <BiErrorCircle />}
                  {aiMessage.text}
                </span>
              ) : null}
            </div>
          </CardContent>
        </Card>

        {/* AI 省费缓存统计与合规防风控护栏（v2.4.0） */}
        <Card className="animate-in fade-in slide-in-from-bottom-5 duration-700">
          <CardHeader>
            <CardTitle className="flex items-center justify-between gap-2">
              <span className="flex items-center gap-2">
                <BiBrain className="text-primary" />
                AI 省费缓存统计与合规防风控护栏
              </span>
              <Button type="button" size="sm" variant="ghost" onClick={() => void fetchRuntimeGuard()}>
                <BiRefresh className="mr-1" /> 刷新指标
              </Button>
            </CardTitle>
            <CardDescription>
              自动对 429/5xx 限流做指数退避重试，同岗位 24h 内 0-Token 缓存复用；配置安全工作时段与 AI 异常保守跳过策略以保护账号安全。
            </CardDescription>
          </CardHeader>
          <CardContent className="space-y-4">
            <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
              <div className="rounded-lg border bg-muted/40 p-3">
                <div className="text-xs text-muted-foreground">本轮运行 AI 请求</div>
                <div className="mt-1 text-lg font-bold">{aiStats?.totalRequests ?? 0}</div>
              </div>
              <div className="rounded-lg border bg-muted/40 p-3">
                <div className="text-xs text-muted-foreground">429/5xx 自动重试</div>
                <div className="mt-1 text-lg font-bold text-amber-600">{aiStats?.totalRetries ?? 0}</div>
              </div>
              <div className="rounded-lg border bg-muted/40 p-3">
                <div className="text-xs text-muted-foreground">24h 评分缓存命中</div>
                <div className="mt-1 text-lg font-bold text-emerald-600">{aiStats?.scoreCacheHits ?? 0}</div>
              </div>
              <div className="rounded-lg border bg-muted/40 p-3">
                <div className="text-xs text-muted-foreground">评分缓存命中率</div>
                <div className="mt-1 text-lg font-bold text-primary">{aiStats?.scoreCacheHitRate ?? 0}%</div>
              </div>
            </div>

            <div className="grid gap-4 md:grid-cols-2">
              <div className="flex items-start justify-between gap-4 rounded-xl border border-border bg-muted/40 p-4">
                <div>
                  <p className="text-sm font-medium">AI 异常时保守跳过（推荐开启）</p>
                  <p className="mt-1 text-xs text-muted-foreground">
                    开启后，若 AI 接口超时或限流失败，系统会跳过该岗位而绝不盲目投递，避免把外包或不匹配岗位误投出去。
                  </p>
                </div>
                <Toggle
                  label="AI异常保守跳过"
                  value={riskCfg.aiFailClosed}
                  onToggle={() => setRiskCfg({ ...riskCfg, aiFailClosed: !riskCfg.aiFailClosed })}
                />
              </div>

              <div className="space-y-3 rounded-xl border border-border bg-muted/40 p-4">
                <div className="flex items-start justify-between gap-3">
                  <div>
                    <p className="text-sm font-medium">安全工作时段护栏</p>
                    <p className="text-xs text-muted-foreground">定时巡航与微信远程抓岗仅在安全时段执行，深夜自动避让</p>
                  </div>
                  <Toggle
                    label="安全工作时段护栏"
                    value={riskCfg.activeHoursEnabled}
                    onToggle={() => setRiskCfg({ ...riskCfg, activeHoursEnabled: !riskCfg.activeHoursEnabled })}
                  />
                </div>
                <div className="flex items-center gap-2 text-xs">
                  <Input
                    aria-label="安全时段开始"
                    type="time"
                    value={riskCfg.activeStart}
                    onChange={(e) => setRiskCfg({ ...riskCfg, activeStart: e.target.value })}
                    className="h-8 w-28"
                  />
                  <span className="text-muted-foreground">至</span>
                  <Input
                    aria-label="安全时段结束"
                    type="time"
                    value={riskCfg.activeEnd}
                    onChange={(e) => setRiskCfg({ ...riskCfg, activeEnd: e.target.value })}
                    className="h-8 w-28"
                  />
                  <StatusPill ok={riskCfg.withinActiveHours} text={riskCfg.withinActiveHours ? '当前在安全时段内' : '当前为非活跃时段'} />
                </div>
              </div>
            </div>

            <div className="flex flex-wrap items-center gap-3">
              <Button type="button" onClick={() => void saveRiskGuard()} disabled={riskBusy}>
                <BiSave className="mr-1" /> 保存风控护号策略
              </Button>
              {riskMessage ? (
                <span className={'flex items-center gap-1 text-sm ' + (riskMessage.ok ? 'text-emerald-600 dark:text-emerald-400' : 'text-rose-600 dark:text-rose-400')}>
                  {riskMessage.ok ? <BiCheckCircle className="shrink-0" /> : <BiErrorCircle className="shrink-0" />}
                  <span>{riskMessage.text}</span>
                </span>
              ) : null}
            </div>
          </CardContent>
        </Card>

        {/* 统一通知推送 */}
        <Card className="animate-in fade-in slide-in-from-bottom-5 duration-700">
          <CardHeader>
            <CardTitle className="flex items-center gap-2">
              <BiBell className="text-primary" />
              统一通知
            </CardTitle>
            <CardDescription>
              支持同时推送到飞书群机器人、飞书应用机器人（私信/群聊）、微信 ClawBot（个人微信）与企业微信。已保存凭证不回显，留空保留原值。
            </CardDescription>
          </CardHeader>
          <CardContent className="space-y-5">
            {/* 1. 微信 ClawBot */}
            <div className="space-y-4 rounded-xl border border-border bg-muted/40 p-4">
              <div className="flex flex-wrap items-start justify-between gap-3">
                <div className="space-y-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <p className="text-sm font-semibold">微信 ClawBot（个人微信）</p>
                    <StatusPill ok={notify.clawbotConfigured} text={notify.clawbotConfigured ? '已配置' : '未配置'} />
                    {notify.clawbotMode === 'ilink' && (
                      <StatusPill
                        ok={notify.clawbotContextConfigured}
                        text={notify.clawbotContextConfigured ? '会话有效' : '待同步会话'}
                      />
                    )}
                  </div>
                  <p className="text-xs text-muted-foreground">
                    通过微信官方 iLink Bot 协议直连扫码推送，或接入本地 / 自建 ClawBot 网关 Webhook。
                  </p>
                </div>
                <div className="flex items-center gap-2">
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    disabled={!notifyLoaded || notifyBusy || !notify.clawbotConfigured}
                    onClick={() => testNotify('clawbot')}
                  >
                    <BiSend className="mr-1" /> 测试
                  </Button>
                  <Toggle
                    label="微信 ClawBot 通知开关"
                    value={notify.clawbotEnabled}
                    onToggle={() => setNotify({ ...notify, clawbotEnabled: !notify.clawbotEnabled })}
                  />
                </div>
              </div>

              <div className="inline-flex rounded-lg border border-border bg-background p-1 text-xs">
                <button
                  type="button"
                  aria-pressed={notify.clawbotMode === 'ilink'}
                  onClick={() => setNotify({ ...notify, clawbotMode: 'ilink' })}
                  className={
                    'rounded-md px-3 py-1.5 font-medium transition-colors ' +
                    (notify.clawbotMode === 'ilink'
                      ? 'bg-primary text-primary-foreground shadow-sm'
                      : 'text-muted-foreground hover:text-foreground')
                  }
                >
                  iLink 直连（扫码 / Token）
                </button>
                <button
                  type="button"
                  aria-pressed={notify.clawbotMode === 'webhook'}
                  onClick={() => {
                    stopQrPolling()
                    setQrState(null)
                    setNotify({ ...notify, clawbotMode: 'webhook' })
                  }}
                  className={
                    'rounded-md px-3 py-1.5 font-medium transition-colors ' +
                    (notify.clawbotMode === 'webhook'
                      ? 'bg-primary text-primary-foreground shadow-sm'
                      : 'text-muted-foreground hover:text-foreground')
                  }
                >
                  ClawBot 网关 Webhook
                </button>
              </div>

              {notify.clawbotMode === 'ilink' ? (
                <div className="space-y-4">
                  <div className="flex flex-wrap items-center gap-2">
                    <Button
                      type="button"
                      size="sm"
                      variant="outline"
                      disabled={!notifyLoaded || clawbotBusy || notifyBusy}
                      onClick={startClawbotQr}
                    >
                      <BiQr className="mr-1 text-base" /> 扫码绑定微信 ClawBot
                    </Button>
                    <Button
                      type="button"
                      size="sm"
                      variant="outline"
                      disabled={!notifyLoaded || clawbotBusy || notifyBusy || !notify.clawbotTokenConfigured}
                      onClick={syncClawbotSession}
                    >
                      <BiRefresh className="mr-1 text-base" /> 同步最新会话
                    </Button>
                    <span className="text-xs text-muted-foreground">
                      Token：{notify.clawbotTokenConfigured ? '已保存' : '未配置'} · 接收人：
                      {notify.clawbotUserConfigured ? '已保存' : '未配置'}
                    </span>
                  </div>

                  {qrState ? (
                    <div className="flex flex-col gap-4 rounded-lg border border-primary/25 bg-card p-4 sm:flex-row sm:items-center">
                      <QrPreview content={qrState.content} />
                      <div className="min-w-0 flex-1 space-y-2">
                        <div className="flex items-center justify-between gap-2">
                          <p className="text-sm font-medium text-foreground">微信扫码绑定 ClawBot</p>
                          <Button
                            type="button"
                            size="sm"
                            variant="ghost"
                            onClick={() => {
                              stopQrPolling()
                              setQrState(null)
                            }}
                          >
                            <BiX className="text-base" /> 关闭
                          </Button>
                        </div>
                        <p className="text-xs text-muted-foreground">{qrState.message}</p>
                        {qrState.status === 'expired' ? (
                          <Button type="button" size="sm" variant="outline" onClick={startClawbotQr}>
                            重新获取二维码
                          </Button>
                        ) : null}
                        {qrState.content.startsWith('http') ? (
                          <p className="break-all text-[11px] text-muted-foreground">
                            授权链接：{qrState.content}
                          </p>
                        ) : null}
                      </div>
                    </div>
                  ) : null}

                  <div className="grid gap-3 md:grid-cols-2">
                    <div className="space-y-1.5">
                      <Label htmlFor="clawbot-token">Bot Token</Label>
                      <Input
                        id="clawbot-token"
                        type="password"
                        autoComplete="new-password"
                        value={notifyEdit.clawbotToken}
                        disabled={!notifyLoaded || notifyBusy || notifyEdit.clearClawbotIlink}
                        onChange={(e) => setNotifyEdit({ ...notifyEdit, clawbotToken: e.target.value })}
                        placeholder={notify.clawbotTokenConfigured ? '已配置，留空保留原值' : '扫码自动写入，或手动粘贴 bot_token'}
                      />
                    </div>
                    <div className="space-y-1.5">
                      <Label htmlFor="clawbot-user">接收人 ID（to_user_id）</Label>
                      <Input
                        id="clawbot-user"
                        type="password"
                        autoComplete="new-password"
                        value={notifyEdit.clawbotToUserId}
                        disabled={!notifyLoaded || notifyBusy || notifyEdit.clearClawbotIlink}
                        onChange={(e) => setNotifyEdit({ ...notifyEdit, clawbotToUserId: e.target.value })}
                        placeholder={notify.clawbotUserConfigured ? '已配置，留空保留原值' : '扫码或同步会话可自动填充，也可手动输入用户 ID'}
                      />
                    </div>
                    <div className="space-y-1.5">
                      <Label htmlFor="clawbot-context">会话 Context Token（可选手动覆盖）</Label>
                      <Input
                        id="clawbot-context"
                        type="password"
                        autoComplete="new-password"
                        value={notifyEdit.clawbotContextToken}
                        disabled={!notifyLoaded || notifyBusy || notifyEdit.clearClawbotIlink}
                        onChange={(e) => setNotifyEdit({ ...notifyEdit, clawbotContextToken: e.target.value })}
                        placeholder={notify.clawbotContextConfigured ? '已配置，留空保留原值' : '推荐微信给 Bot 发消息后点「同步最新会话」'}
                      />
                    </div>
                    <div className="space-y-1.5">
                      <Label htmlFor="clawbot-base-url">iLink Base URL（可选）</Label>
                      <Input
                        id="clawbot-base-url"
                        autoComplete="off"
                        value={notifyEdit.clawbotBaseUrl}
                        disabled={!notifyLoaded || notifyBusy || notifyEdit.clearClawbotIlink}
                        onChange={(e) => setNotifyEdit({ ...notifyEdit, clawbotBaseUrl: e.target.value })}
                        placeholder={
                          notify.clawbotBaseUrlConfigured
                            ? '已自定义，留空保留原值'
                            : `默认 ${notify.defaultClawbotBaseUrl}`
                        }
                      />
                    </div>
                  </div>
                  <p className="text-xs text-muted-foreground">
                    提示：微信 iLink 协议主动推送依赖近期会话的 Context Token；若超过 24 小时未互动，在微信给 Bot 发一句「在吗」再点「同步最新会话」即可刷新。
                  </p>
                  {(notify.clawbotTokenConfigured || notify.clawbotUserConfigured || notify.clawbotContextConfigured) && (
                    <Checkbox
                      checked={notifyEdit.clearClawbotIlink}
                      disabled={notifyBusy}
                      onChange={(e) => setNotifyEdit({ ...notifyEdit, clearClawbotIlink: e.target.checked })}
                    >
                      保存时清除微信 ClawBot (iLink) 凭证与会话
                    </Checkbox>
                  )}
                </div>
              ) : (
                <div className="space-y-3">
                  <div className="grid gap-3 md:grid-cols-2">
                    <div className="space-y-1.5">
                      <Label htmlFor="clawbot-webhook">ClawBot 网关 Webhook 地址</Label>
                      <Input
                        id="clawbot-webhook"
                        type="password"
                        autoComplete="new-password"
                        value={notifyEdit.clawbotWebhook}
                        disabled={!notifyLoaded || notifyBusy || notifyEdit.clearClawbotWebhook}
                        onChange={(e) => setNotifyEdit({ ...notifyEdit, clawbotWebhook: e.target.value })}
                        placeholder={
                          notify.clawbotWebhookConfigured
                            ? '已配置，留空保留原值'
                            : '例如 http://127.0.0.1:9100/endpoints/custom'
                        }
                      />
                    </div>
                    <div className="space-y-1.5">
                      <Label htmlFor="clawbot-webhook-token">鉴权 Token（可选，Bearer 头）</Label>
                      <Input
                        id="clawbot-webhook-token"
                        type="password"
                        autoComplete="new-password"
                        value={notifyEdit.clawbotWebhookToken}
                        disabled={!notifyLoaded || notifyBusy || notifyEdit.clearClawbotWebhook}
                        onChange={(e) => setNotifyEdit({ ...notifyEdit, clawbotWebhookToken: e.target.value })}
                        placeholder={
                          notify.clawbotWebhookTokenConfigured
                            ? '已配置，留空保留原值'
                            : '留空表示不携带 Authorization 头'
                        }
                      />
                    </div>
                  </div>
                  {(notify.clawbotWebhookConfigured || notify.clawbotWebhookTokenConfigured) && (
                    <Checkbox
                      checked={notifyEdit.clearClawbotWebhook}
                      disabled={notifyBusy}
                      onChange={(e) => setNotifyEdit({ ...notifyEdit, clearClawbotWebhook: e.target.checked })}
                    >
                      保存时清除 ClawBot 网关 Webhook 与 Token
                    </Checkbox>
                  )}
                </div>
              )}
            </div>

            {/* 2. 飞书应用机器人 */}
            <div className="space-y-4 rounded-xl border border-border bg-muted/40 p-4">
              <div className="flex flex-wrap items-start justify-between gap-3">
                <div className="space-y-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <p className="text-sm font-semibold">飞书应用机器人（自建应用 · 私信 / 群聊）</p>
                    <StatusPill ok={notify.feishuAppConfigured} text={notify.feishuAppConfigured ? '已配置' : '未配置'} />
                  </div>
                  <p className="text-xs text-muted-foreground">
                    飞书开放平台 → 自建应用 → 开启机器人能力并授予 im:message 权限，可直推个人私信或指定群聊。
                  </p>
                </div>
                <div className="flex items-center gap-2">
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    disabled={!notifyLoaded || notifyBusy || !notify.feishuAppConfigured}
                    onClick={() => testNotify('feishu_app')}
                  >
                    <BiSend className="mr-1" /> 测试
                  </Button>
                  <Toggle
                    label="飞书应用机器人通知开关"
                    value={notify.feishuAppEnabled}
                    onToggle={() => setNotify({ ...notify, feishuAppEnabled: !notify.feishuAppEnabled })}
                  />
                </div>
              </div>

              <div className="grid gap-3 md:grid-cols-2">
                <SelectField
                  label="开放平台区域"
                  value={notify.feishuAppDomain}
                  onChange={(e) => setNotify({ ...notify, feishuAppDomain: e.target.value })}
                  options={FEISHU_DOMAIN_OPTIONS}
                />
                <SelectField
                  label="接收对象类型"
                  value={notify.feishuAppReceiveIdType}
                  onChange={(e) =>
                    setNotify({ ...notify, feishuAppReceiveIdType: e.target.value as FeishuReceiveType })
                  }
                  options={FEISHU_RECEIVE_OPTIONS}
                />
                <div className="space-y-1.5">
                  <Label htmlFor="feishu-app-id">App ID</Label>
                  <Input
                    id="feishu-app-id"
                    type="password"
                    autoComplete="new-password"
                    value={notifyEdit.feishuAppId}
                    disabled={!notifyLoaded || notifyBusy || notifyEdit.clearFeishuApp}
                    onChange={(e) => setNotifyEdit({ ...notifyEdit, feishuAppId: e.target.value })}
                    placeholder={notify.feishuAppIdConfigured ? '已配置，留空保留原值' : '例如 cli_xxxxxxxxxxxx'}
                  />
                </div>
                <div className="space-y-1.5">
                  <Label htmlFor="feishu-app-secret">App Secret</Label>
                  <Input
                    id="feishu-app-secret"
                    type="password"
                    autoComplete="new-password"
                    value={notifyEdit.feishuAppSecret}
                    disabled={!notifyLoaded || notifyBusy || notifyEdit.clearFeishuApp}
                    onChange={(e) => setNotifyEdit({ ...notifyEdit, feishuAppSecret: e.target.value })}
                    placeholder={notify.feishuAppSecretConfigured ? '已配置，留空保留原值' : '粘贴应用 App Secret'}
                  />
                </div>
              </div>
              <div className="space-y-1.5">
                <Label htmlFor="feishu-app-receive-id">接收对象 ID</Label>
                <Input
                  id="feishu-app-receive-id"
                  type="password"
                  autoComplete="new-password"
                  value={notifyEdit.feishuAppReceiveId}
                  disabled={!notifyLoaded || notifyBusy || notifyEdit.clearFeishuApp}
                  onChange={(e) => setNotifyEdit({ ...notifyEdit, feishuAppReceiveId: e.target.value })}
                  placeholder={notify.feishuAppReceiveIdConfigured ? '已配置，留空保留原值' : receivePlaceholder}
                />
              </div>
              {(notify.feishuAppIdConfigured || notify.feishuAppSecretConfigured || notify.feishuAppReceiveIdConfigured) && (
                <Checkbox
                  checked={notifyEdit.clearFeishuApp}
                  disabled={notifyBusy}
                  onChange={(e) => setNotifyEdit({ ...notifyEdit, clearFeishuApp: e.target.checked })}
                >
                  保存时清除飞书应用机器人凭证
                </Checkbox>
              )}
            </div>

            {/* 3. 飞书群自定义机器人 */}
            <div className="space-y-3 rounded-xl border border-border bg-muted/40 p-4">
              <div className="flex flex-wrap items-start justify-between gap-3">
                <div className="space-y-1">
                  <div className="flex items-center gap-2">
                    <p className="text-sm font-semibold">飞书群机器人（自定义 Webhook）</p>
                    <StatusPill ok={notify.feishuConfigured} text={notify.feishuConfigured ? '已配置' : '未配置'} />
                  </div>
                  <p className="text-xs text-muted-foreground">群设置 → 群机器人 → 自定义机器人，复制 Webhook 地址</p>
                </div>
                <div className="flex items-center gap-2">
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    disabled={!notifyLoaded || notifyBusy || !notify.feishuConfigured}
                    onClick={() => testNotify('feishu')}
                  >
                    <BiSend className="mr-1" /> 测试
                  </Button>
                  <Toggle
                    label="飞书通知开关"
                    value={notify.feishuEnabled}
                    onToggle={() => setNotify({ ...notify, feishuEnabled: !notify.feishuEnabled })}
                  />
                </div>
              </div>
              <Input
                aria-label="飞书 Webhook"
                type="password"
                autoComplete="new-password"
                value={notifyEdit.feishuWebhook}
                disabled={!notifyLoaded || notifyBusy || notifyEdit.clearFeishu}
                onChange={(e) => setNotifyEdit({ ...notifyEdit, feishuWebhook: e.target.value })}
                placeholder={notify.feishuConfigured ? '已配置，留空保留原值' : '输入飞书群机器人 Webhook'}
              />
              {notify.feishuConfigured && (
                <Checkbox
                  checked={notifyEdit.clearFeishu}
                  disabled={notifyBusy}
                  onChange={(e) => setNotifyEdit({ ...notifyEdit, clearFeishu: e.target.checked })}
                >
                  保存时清除飞书 Webhook
                </Checkbox>
              )}
            </div>

            {/* 4. 企业微信 / 微信群机器人 */}
            <div className="space-y-3 rounded-xl border border-border bg-muted/40 p-4">
              <div className="flex flex-wrap items-start justify-between gap-3">
                <div className="space-y-1">
                  <div className="flex items-center gap-2">
                    <p className="text-sm font-semibold">企业微信 / 微信群机器人</p>
                    <StatusPill ok={notify.wechatConfigured} text={notify.wechatConfigured ? '已配置' : '未配置'} />
                  </div>
                  <p className="text-xs text-muted-foreground">群机器人 Webhook，支持企业微信和微信互通群</p>
                </div>
                <div className="flex items-center gap-2">
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    disabled={!notifyLoaded || notifyBusy || !notify.wechatConfigured}
                    onClick={() => testNotify('wechat')}
                  >
                    <BiSend className="mr-1" /> 测试
                  </Button>
                  <Toggle
                    label="企业微信通知开关"
                    value={notify.wechatEnabled}
                    onToggle={() => setNotify({ ...notify, wechatEnabled: !notify.wechatEnabled })}
                  />
                </div>
              </div>
              <Input
                aria-label="企业微信 Webhook"
                type="password"
                autoComplete="new-password"
                value={notifyEdit.wechatWebhook}
                disabled={!notifyLoaded || notifyBusy || notifyEdit.clearWechat}
                onChange={(e) => setNotifyEdit({ ...notifyEdit, wechatWebhook: e.target.value })}
                placeholder={notify.wechatConfigured ? '已配置，留空保留原值' : '输入企业微信群机器人 Webhook'}
              />
              {notify.wechatConfigured && (
                <Checkbox
                  checked={notifyEdit.clearWechat}
                  disabled={notifyBusy}
                  onChange={(e) => setNotifyEdit({ ...notifyEdit, clearWechat: e.target.checked })}
                >
                  保存时清除企业微信 Webhook
                </Checkbox>
              )}
            </div>

            {/* 推送策略 */}
            <div className="grid gap-4 md:grid-cols-2">
              <div className="flex items-start justify-between gap-4 rounded-xl border border-border bg-muted/40 p-4">
                <div>
                  <p className="text-sm font-medium">AI 汇总改写</p>
                  <p className="text-xs text-muted-foreground">推送前先让 AI 把统计改写成一段通知；AI 不可用时自动发原文</p>
                </div>
                <Toggle
                  label="AI汇总开关"
                  value={notify.summaryEnabled}
                  onToggle={() => setNotify({ ...notify, summaryEnabled: !notify.summaryEnabled })}
                />
              </div>
              <div className="space-y-2 rounded-xl border border-border bg-muted/40 p-4">
                <Label htmlFor="notify-every">每 N 条推一次进度</Label>
                <Input
                  id="notify-every"
                  type="number"
                  min={0}
                  value={notify.everyN}
                  onChange={(e) => setNotify({ ...notify, everyN: Number(e.target.value || 0) })}
                />
                <p className="text-xs text-muted-foreground">0 表示只在开始和结束时通知</p>
              </div>
            </div>

            {/* 勿扰时段 + 微信双向远程遥控（v2.4.0） */}
            <div className="grid gap-4 md:grid-cols-2">
              <div className="space-y-3 rounded-xl border border-border bg-muted/40 p-4">
                <div className="flex items-start justify-between gap-3">
                  <div>
                    <p className="text-sm font-medium">夜间勿扰时段（DND）</p>
                    <p className="text-xs text-muted-foreground">
                      勿扰时段内静默跳过普通进度通知；但滑块/验证人工接管告警会穿透勿扰强制送达。
                    </p>
                  </div>
                  <Toggle
                    label="勿扰时段开关"
                    value={notify.dndEnabled}
                    onToggle={() => setNotify({ ...notify, dndEnabled: !notify.dndEnabled })}
                  />
                </div>
                <div className="flex items-center gap-2 text-xs">
                  <Input
                    aria-label="勿扰开始时间"
                    type="time"
                    value={notify.dndStart}
                    onChange={(e) => setNotify({ ...notify, dndStart: e.target.value })}
                    className="h-8 w-28"
                  />
                  <span className="text-muted-foreground">至</span>
                  <Input
                    aria-label="勿扰结束时间"
                    type="time"
                    value={notify.dndEnd}
                    onChange={(e) => setNotify({ ...notify, dndEnd: e.target.value })}
                    className="h-8 w-28"
                  />
                  {notify.dndActiveNow && <StatusPill ok={false} text="勿扰生效中" />}
                </div>
              </div>

              <div className="space-y-2 rounded-xl border border-border bg-muted/40 p-4">
                <div className="flex items-start justify-between gap-3">
                  <div>
                    <p className="text-sm font-medium">微信 ClawBot 双向远程遥控</p>
                    <p className="text-xs text-muted-foreground">
                      严格仅响应已绑定本人的微信指令，支持发送：<strong>状态</strong> / <strong>抓岗</strong> / <strong>停止</strong> / <strong>日报</strong> / <strong>帮助</strong>。
                    </p>
                  </div>
                  <Toggle
                    label="微信双向遥控开关"
                    value={notify.clawbotRemoteEnabled}
                    onToggle={() => setNotify({ ...notify, clawbotRemoteEnabled: !notify.clawbotRemoteEnabled })}
                  />
                </div>
                <p className="text-[11px] text-muted-foreground">
                  {notify.clawbotEnabled && notify.clawbotMode === 'ilink' && notify.clawbotConfigured
                    ? '前提已满足（iLink 已绑定），保存后约 12 秒内开始监听本人微信指令。'
                    : '需先开启上方微信 ClawBot（iLink 直连模式）并完成扫码绑定。'}
                </p>
              </div>
            </div>

            <div className="flex flex-wrap items-center gap-6">
              <Checkbox
                checked={notify.onStart}
                onChange={(e) => setNotify({ ...notify, onStart: e.target.checked })}
              >
                任务开始通知
              </Checkbox>
              <Checkbox
                checked={notify.onFinish}
                onChange={(e) => setNotify({ ...notify, onFinish: e.target.checked })}
              >
                任务结束通知
              </Checkbox>
            </div>

            <div className="flex flex-wrap items-center gap-3">
              <Button type="button" onClick={saveNotify} disabled={!notifyLoaded || notifyBusy}>
                <BiSave className="mr-1" /> 保存通知配置
              </Button>
              <Button type="button" variant="outline" onClick={() => testNotify('all')} disabled={!notifyLoaded || notifyBusy}>
                <BiBell className="mr-1" /> 发送测试消息（全部已启用）
              </Button>
              {notifyMessage ? (
                <span className={'flex items-center gap-1 text-sm ' + (notifyMessage.ok ? 'text-emerald-600 dark:text-emerald-400' : 'text-rose-600 dark:text-rose-400')}>
                  {notifyMessage.ok ? <BiCheckCircle className="shrink-0" /> : <BiErrorCircle className="shrink-0" />}
                  <span>{notifyMessage.text}</span>
                </span>
              ) : null}
            </div>
          </CardContent>
        </Card>

        {/* AI配置（生成策略） */}
        <Card className="animate-in fade-in slide-in-from-bottom-5 duration-700">
          <CardHeader className="flex items-start gap-4">
            <div className="min-w-0 space-y-2">
              <CardTitle className="flex items-center gap-2">
                <BiBrain className="text-primary" />
                生成策略
              </CardTitle>
              <CardDescription>配置AI相关的技能介绍和提示词，用于生成个性化求职内容</CardDescription>
            </div>
            {!DESKTOP_WORKSPACE && (
              <div>
                <Toggle label="AI启用开关" value={enableAi === 1} onToggle={toggleEnableAi} />
              </div>
            )}
          </CardHeader>
          <CardContent>
            <div className="space-y-6">
              <div className="space-y-2">
                <Label htmlFor="introduce">技能介绍</Label>
                <Textarea
                  id="introduce"
                  value={aiConfig.introduce}
                  onChange={(e) => setAiConfig({ ...aiConfig, introduce: e.target.value })}
                  placeholder="请输入您的技能介绍，例如：我熟练使用Java、Python等语言进行开发..."
                  className="min-h-[150px] resize-y"
                />
                <p className="text-xs text-muted-foreground">
                  详细描述您的技能、经验和专业背景，AI将使用这些信息生成个性化的求职文本
                </p>
              </div>

              <div className="space-y-2">
                <Label htmlFor="prompt">AI提示词</Label>
                <Textarea
                  id="prompt"
                  value={aiConfig.prompt}
                  onChange={(e) => setAiConfig({ ...aiConfig, prompt: e.target.value })}
                  placeholder="请输入AI提示词模板，例如：我目前在找工作，%s，我期望的岗位方向是【%s】..."
                  className="min-h-[150px] resize-y"
                />
                <p className="text-xs text-muted-foreground">
                  AI使用的提示词模板，支持使用 %s 作为占位符，用于动态插入内容
                </p>
              </div>

              <div className="flex flex-wrap items-center gap-3">
                <Button type="button" onClick={handleSaveAiContent} disabled={loading}>
                  <BiSave className="mr-1" /> 保存生成策略
                </Button>
                {strategyMessage ? (
                  <span className={'flex items-center gap-1 text-sm ' + (strategyMessage.ok ? 'text-emerald-600 dark:text-emerald-400' : 'text-rose-600 dark:text-rose-400')}>
                    {strategyMessage.ok ? <BiCheckCircle className="shrink-0" /> : <BiErrorCircle className="shrink-0" />}
                    <span>{strategyMessage.text}</span>
                  </span>
                ) : null}
              </div>
            </div>
          </CardContent>
        </Card>

        {/* 可选合规企业工商查询 API */}
        <CompanyRegistryConfigCard />

        {/* 使用说明 */}
        <Card className="border-primary/20 bg-primary/5 animate-in fade-in slide-in-from-bottom-6 duration-700">
          <CardContent className="pt-6">
            <div className="flex gap-3">
              <BiInfoCircle className="h-5 w-5 text-primary flex-shrink-0 mt-0.5" />
              <div>
                <p className="text-sm text-foreground mb-2">
                  <strong className="font-semibold">使用说明：</strong>
                </p>
                <ul className="text-sm text-muted-foreground space-y-2">
                  <li className="flex items-start gap-2">
                    <span className="text-primary mt-0.5">•</span>
                    <span><strong>微信 ClawBot：</strong>直连模式支持「扫码绑定」后给 Bot 发一条消息再点「同步最新会话」；若本机已跑 ClawBot 网关，可直接切到「ClawBot 网关 Webhook」填入地址与 Token</span>
                  </li>
                  <li className="flex items-start gap-2">
                    <span className="text-primary mt-0.5">•</span>
                    <span><strong>飞书应用机器人：</strong>在飞书开放平台创建自建应用并开启机器人与发送消息权限，填入 App ID、App Secret 与你的 open_id（或群 chat_id）即可接收私信或群通知</span>
                  </li>
                  <li className="flex items-start gap-2">
                    <span className="text-primary mt-0.5">•</span>
                    <span><strong>AI 服务商与生成策略：</strong>先在上方配好 API Key 并「测试连通」，再完善技能介绍与提示词</span>
                  </li>
                </ul>
              </div>
            </div>
          </CardContent>
        </Card>
      </div>
    </div>
  )
}
