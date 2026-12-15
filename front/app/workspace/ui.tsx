'use client'

import {
  useCallback, useEffect, useId, useImperativeHandle, useLayoutEffect, useMemo, useRef, useState, useSyncExternalStore,
  type ComponentProps, type KeyboardEvent as ReactKeyboardEvent, type ReactNode,
} from 'react'
import { createPortal, flushSync } from 'react-dom'
import { AnimatePresence, motion } from 'framer-motion'
import { AlertCircle, Calendar, Check, CheckCircle2, ChevronDown, ChevronLeft, ChevronRight, Clipboard, Search, X, type LucideIcon } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Textarea } from '@/components/ui/textarea'
import { localDateKey, safeCopyText, type Workspace } from '@/lib/workspace'

export type Notice = (message: string, error?: boolean) => void
export type Desk = { data: Workspace; demo: boolean; ready: boolean; today: string; change: (fn: (before: Workspace) => Workspace) => void; notify: Notice }
export const errorText = (error: unknown) => error instanceof Error ? error.message : '操作未完成，请重试。'
export const uuid = () => globalThis.crypto.randomUUID()
export const todayName = (date: string, today: string) => date === today ? '今天' : date < today ? '已逾期 · ' + date : date

type FieldBinding = { id: string; 'aria-describedby'?: string }

function portalTarget(anchor: HTMLElement | null): HTMLElement {
  return anchor?.closest('dialog') ?? document.body
}

export function Field({ label, tip, controlId, children }: {
  label: string; tip?: string; controlId?: string; children: (binding: FieldBinding) => ReactNode
}) {
  const generatedId = useId()
  const id = controlId ?? generatedId
  const tipId = `${id}-tip`
  return <div className="ws-field">
    <label htmlFor={id}>{label}</label>
    {children(tip ? { id, 'aria-describedby': tipId } : { id })}
    {tip && <small id={tipId}>{tip}</small>}
  </div>
}

const WEEKDAYS = ['一', '二', '三', '四', '五', '六', '日']

function parseIsoDay(raw: string) {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(raw.trim())
  if (!match) return null
  const y = Number(match[1]), m = Number(match[2]), d = Number(match[3])
  const probe = new Date(y, m - 1, d)
  if (probe.getFullYear() !== y || probe.getMonth() !== m - 1 || probe.getDate() !== d) return null
  return { y, m, d }
}

function formatIsoDay(y: number, m: number, d: number) {
  return `${y}-${String(m).padStart(2, '0')}-${String(d).padStart(2, '0')}`
}

function shiftIsoDay(baseIso: string, deltaDays: number) {
  const parsed = parseIsoDay(baseIso)
  const d = parsed ? new Date(parsed.y, parsed.m - 1, parsed.d) : new Date()
  d.setDate(d.getDate() + deltaDays)
  return formatIsoDay(d.getFullYear(), d.getMonth() + 1, d.getDate())
}

function buildMonthCells(year: number, month: number) {
  const firstDay = new Date(year, month - 1, 1)
  const lead = (firstDay.getDay() + 6) % 7
  const totalDays = new Date(year, month, 0).getDate()
  const prevTotal = new Date(year, month - 1, 0).getDate()
  const cells: { iso: string; day: number; outside: boolean }[] = []
  for (let i = lead - 1; i >= 0; i--) {
    const dt = new Date(year, month - 2, prevTotal - i)
    cells.push({ iso: formatIsoDay(dt.getFullYear(), dt.getMonth() + 1, dt.getDate()), day: dt.getDate(), outside: true })
  }
  for (let d = 1; d <= totalDays; d++) {
    cells.push({ iso: formatIsoDay(year, month, d), day: d, outside: false })
  }
  const remain = (7 - (cells.length % 7)) % 7
  for (let d = 1; d <= remain; d++) {
    const dt = new Date(year, month, d)
    cells.push({ iso: formatIsoDay(dt.getFullYear(), dt.getMonth() + 1, dt.getDate()), day: dt.getDate(), outside: true })
  }
  return cells
}

function DateInputControl({
  binding,
  inputRef,
  ...props
}: ComponentProps<typeof Input> & { binding: FieldBinding; inputRef?: ComponentProps<typeof Input>['ref'] }) {
  const localInputRef = useRef<HTMLInputElement>(null)
  const triggerRef = useRef<HTMLButtonElement>(null)
  const popoverRef = useRef<HTMLDivElement>(null)
  const [open, setOpen] = useState(false)
  const [pos, setPos] = useState({ top: 0, left: 0 })
  const [container, setContainer] = useState<HTMLElement | null>(null)
  const todayIso = localDateKey()
  const controlled = props.value !== undefined
  const [uncontrolledValue, setUncontrolledValue] = useState(String(props.defaultValue ?? ''))
  const currentValue = controlled ? String(props.value ?? '') : uncontrolledValue

  const initialParsed = parseIsoDay(currentValue) ?? parseIsoDay(todayIso) ?? { y: 2026, m: 1, d: 1 }
  const [viewYear, setViewYear] = useState(initialParsed.y)
  const [viewMonth, setViewMonth] = useState(initialParsed.m)

  useImperativeHandle(inputRef, () => localInputRef.current as HTMLInputElement, [])

  const updatePos = useCallback(() => {
    const anchor = localInputRef.current
    if (!anchor) return
    const rect = anchor.getBoundingClientRect()
    const panelH = 336
    const panelW = 286
    const spaceBelow = window.innerHeight - rect.bottom - 10
    const top = spaceBelow < panelH && rect.top > panelH ? Math.max(8, rect.top - panelH - 6) : rect.bottom + 6
    const left = Math.max(8, Math.min(rect.left, window.innerWidth - panelW - 8))
    setPos({ top, left })
  }, [])

  useEffect(() => {
    if (!open) return
    const sync = () => updatePos()
    const onOutside = (event: Event) => {
      const t = event.target as Node | null
      if (!t) return
      if (localInputRef.current?.contains(t) || triggerRef.current?.contains(t) || popoverRef.current?.contains(t)) return
      setOpen(false)
    }
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault()
        event.stopPropagation()
        setOpen(false)
        triggerRef.current?.focus()
      }
    }
    window.addEventListener('scroll', sync, true)
    window.addEventListener('resize', sync)
    document.addEventListener('mousedown', onOutside)
    document.addEventListener('keydown', onKey, true)
    return () => {
      window.removeEventListener('scroll', sync, true)
      window.removeEventListener('resize', sync)
      document.removeEventListener('mousedown', onOutside)
      document.removeEventListener('keydown', onKey, true)
    }
  }, [open, updatePos])

  function applyDate(nextIso: string) {
    const el = localInputRef.current
    if (!controlled) setUncontrolledValue(nextIso)
    if (el) {
      const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set
      setter?.call(el, nextIso)
      el.dispatchEvent(new Event('input', { bubbles: true }))
      el.dispatchEvent(new Event('change', { bubbles: true }))
    }
    setOpen(false)
    localInputRef.current?.focus()
  }

  function openCalendar() {
    if (props.disabled) return
    const parsed = parseIsoDay(localInputRef.current?.value || currentValue) ?? parseIsoDay(todayIso)
    if (parsed) {
      setViewYear(parsed.y)
      setViewMonth(parsed.m)
    }
    setContainer(portalTarget(localInputRef.current))
    updatePos()
    setOpen(v => !v)
  }

  function shiftMonth(delta: number) {
    const dt = new Date(viewYear, viewMonth - 1 + delta, 1)
    setViewYear(dt.getFullYear())
    setViewMonth(dt.getMonth() + 1)
  }

  const cells = useMemo(() => buildMonthCells(viewYear, viewMonth), [viewYear, viewMonth])

  return (
    <span className="ws-date-wrap">
      <Input
        {...props}
        {...binding}
        ref={localInputRef}
        type="date"
        className="ws-control ws-date-input"
        onChange={event => {
          if (!controlled) setUncontrolledValue(event.target.value)
          props.onChange?.(event)
        }}
      />
      <button
        ref={triggerRef}
        type="button"
        disabled={props.disabled}
        aria-label="打开日期选择器"
        aria-expanded={open}
        className="ws-date-btn"
        onClick={openCalendar}
      >
        <Calendar size={15} aria-hidden="true" />
      </button>
      {container && createPortal(
        <AnimatePresence>
          {open && (
            <motion.div
              ref={popoverRef}
              role="dialog"
              aria-label="选择日期"
              initial={{ opacity: 0, y: -4, scale: 0.98 }}
              animate={{ opacity: 1, y: 0, scale: 1 }}
              exit={{ opacity: 0, y: -4, scale: 0.98 }}
              transition={{ duration: 0.14, ease: [0.16, 1, 0.3, 1] }}
              className="ws-calendar-popover workspace"
              style={{ top: `${pos.top}px`, left: `${pos.left}px` }}
            >
              <div className="ws-cal-head">
                <button type="button" className="ws-cal-nav" aria-label="上个月" onClick={() => shiftMonth(-1)}>
                  <ChevronLeft size={16} aria-hidden="true" />
                </button>
                <strong>{viewYear} 年 {viewMonth} 月</strong>
                <button type="button" className="ws-cal-nav" aria-label="下个月" onClick={() => shiftMonth(1)}>
                  <ChevronRight size={16} aria-hidden="true" />
                </button>
              </div>
              <div className="ws-cal-weekdays" aria-hidden="true">
                {WEEKDAYS.map(w => <span key={w}>{w}</span>)}
              </div>
              <div className="ws-cal-grid">
                {cells.map(cell => {
                  const selected = cell.iso === currentValue
                  const isToday = cell.iso === todayIso
                  const minIso = typeof props.min === 'string' && parseIsoDay(props.min) ? props.min.trim() : ''
                  const maxIso = typeof props.max === 'string' && parseIsoDay(props.max) ? props.max.trim() : ''
                  const outOfRange = Boolean((minIso && cell.iso < minIso) || (maxIso && cell.iso > maxIso))
                  return (
                    <button
                      key={cell.iso}
                      type="button"
                      disabled={outOfRange}
                      className={`ws-cal-day${cell.outside ? ' is-outside' : ''}${isToday ? ' is-today' : ''}${selected ? ' is-selected' : ''}`}
                      onClick={() => applyDate(cell.iso)}
                    >
                      {cell.day}
                    </button>
                  )
                })}
              </div>
              <div className="ws-cal-presets">
                {(() => {
                  const minIso = typeof props.min === 'string' && parseIsoDay(props.min) ? props.min.trim() : ''
                  const maxIso = typeof props.max === 'string' && parseIsoDay(props.max) ? props.max.trim() : ''
                  const isAllowed = (iso: string) => (!minIso || iso >= minIso) && (!maxIso || iso <= maxIso)
                  const presets = [
                    { label: '今天', iso: todayIso },
                    { label: '明天', iso: shiftIsoDay(todayIso, 1) },
                    { label: '3 天后', iso: shiftIsoDay(todayIso, 3) },
                    { label: '下周', iso: shiftIsoDay(todayIso, 7) },
                  ]
                  return (
                    <>
                      {presets.map(p => (
                        <button key={p.label} type="button" disabled={!isAllowed(p.iso)} onClick={() => applyDate(p.iso)}>
                          {p.label}
                        </button>
                      ))}
                      {currentValue && <button type="button" className="is-clear" onClick={() => applyDate('')}>清除</button>}
                    </>
                  )
                })()}
              </div>
            </motion.div>
          )}
        </AnimatePresence>,
        container,
      )}
    </span>
  )
}

export function TextField({ label, tip, id, type, ref, ...props }: ComponentProps<typeof Input> & { label: string; tip?: string }) {
  if (type === 'date') {
    return (
      <Field label={label} tip={tip} controlId={id}>
        {binding => <DateInputControl {...props} binding={binding} inputRef={ref} />}
      </Field>
    )
  }
  if (type === 'search') {
    const val = typeof props.value === 'string' ? props.value : ''
    return (
      <Field label={label} tip={tip} controlId={id}>
        {binding => (
          <span className="ws-search-input">
            <Search size={16} aria-hidden="true" />
            <Input {...props} {...binding} ref={ref} type="search" className="ws-control ws-search-control" />
            {val && props.onChange && (
              <button
                type="button"
                className="ws-input-clear"
                aria-label="清空搜索"
                onClick={() => props.onChange?.({ target: { value: '' } } as React.ChangeEvent<HTMLInputElement>)}
              >
                <X size={14} aria-hidden="true" />
              </button>
            )}
          </span>
        )}
      </Field>
    )
  }
  return <Field label={label} tip={tip} controlId={id}>{binding => <Input {...props} {...binding} ref={ref} type={type} className="ws-control" />}</Field>
}

export function AreaField({ label, tip, id, ...props }: ComponentProps<typeof Textarea> & { label: string; tip?: string }) {
  return <Field label={label} tip={tip} controlId={id}>{binding => <Textarea {...props} {...binding} className="ws-control ws-area" />}</Field>
}

export type SelectFieldChangeEvent = { target: { value: string; name?: string } }

export function SelectField({
  label,
  tip,
  options,
  id,
  name,
  value,
  defaultValue,
  onChange,
  disabled,
  required,
}: {
  label: string
  tip?: string
  options: Readonly<Record<string, string>>
  id?: string
  name?: string
  value?: string
  defaultValue?: string
  onChange?: (event: SelectFieldChangeEvent) => void
  disabled?: boolean
  required?: boolean
}) {
  const entries = useMemo(() => Object.entries(options), [options])
  const controlled = value !== undefined
  const [internal, setInternal] = useState(() => String(defaultValue ?? entries[0]?.[0] ?? ''))
  const currentValue = controlled ? String(value) : internal
  const selectedEntry = entries.find(([k]) => k === currentValue)
  const displayLabel = selectedEntry ? selectedEntry[1] : (entries[0]?.[1] ?? '')

  const [open, setOpen] = useState(false)
  const [activeIndex, setActiveIndex] = useState(0)
  const [pos, setPos] = useState({ top: 0, left: 0, width: 220 })
  const [container, setContainer] = useState<HTMLElement | null>(null)
  const triggerRef = useRef<HTMLButtonElement>(null)
  const listRef = useRef<HTMLDivElement>(null)
  const listId = useId()

  const updatePos = useCallback(() => {
    const btn = triggerRef.current
    if (!btn) return
    const rect = btn.getBoundingClientRect()
    const estimatedH = Math.min(260, entries.length * 38 + 12)
    const spaceBelow = window.innerHeight - rect.bottom - 12
    const placeAbove = spaceBelow < estimatedH && rect.top > spaceBelow
    setPos({
      top: placeAbove ? Math.max(8, rect.top - estimatedH - 6) : rect.bottom + 6,
      left: rect.left,
      width: rect.width,
    })
  }, [entries.length])

  useEffect(() => {
    if (!open) return
    const sync = () => updatePos()
    window.addEventListener('scroll', sync, true)
    window.addEventListener('resize', sync)
    return () => {
      window.removeEventListener('scroll', sync, true)
      window.removeEventListener('resize', sync)
    }
  }, [open, updatePos])

  useLayoutEffect(() => {
    if (!open) return
    const onOutside = (event: Event) => {
      const target = event.target as Node | null
      if (!target) return
      if (triggerRef.current?.contains(target) || listRef.current?.contains(target)) return
      setOpen(false)
    }
    const onEsc = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault()
        event.stopPropagation()
        setOpen(false)
        triggerRef.current?.focus()
      }
    }
    document.addEventListener('mousedown', onOutside)
    document.addEventListener('keydown', onEsc, true)
    const selectedBtn = listRef.current?.querySelector<HTMLButtonElement>('[aria-selected="true"]')
    selectedBtn?.scrollIntoView({ block: 'nearest' })
    return () => {
      document.removeEventListener('mousedown', onOutside)
      document.removeEventListener('keydown', onEsc, true)
    }
  }, [open])

  function choose(nextValue: string) {
    if (!controlled) setInternal(nextValue)
    onChange?.({ target: { value: nextValue, name } })
    setOpen(false)
    triggerRef.current?.focus()
  }

  function openMenu() {
    if (disabled) return
    const idx = Math.max(0, entries.findIndex(([k]) => k === currentValue))
    setActiveIndex(idx)
    setContainer(portalTarget(triggerRef.current))
    updatePos()
    setOpen(v => !v)
  }

  function onTriggerKeyDown(event: ReactKeyboardEvent<HTMLButtonElement>) {
    if (disabled) return
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp' || event.key === 'Enter' || event.key === ' ') {
      if (!open) {
        event.preventDefault()
        openMenu()
      } else if (event.key === 'ArrowDown') {
        event.preventDefault()
        setActiveIndex(i => (entries.length ? (i + 1) % entries.length : 0))
      } else if (event.key === 'ArrowUp') {
        event.preventDefault()
        setActiveIndex(i => (entries.length ? (i - 1 + entries.length) % entries.length : 0))
      } else if (event.key === 'Enter' || event.key === ' ') {
        event.preventDefault()
        const picked = entries[activeIndex]
        if (picked) choose(picked[0])
      }
    }
  }

  return (
    <Field label={label} tip={tip} controlId={id}>
      {binding => (
        <span className="ws-select-wrap">
          {name && <input type="hidden" name={name} value={currentValue} />}
          <button
            {...binding}
            ref={triggerRef}
            type="button"
            role="combobox"
            disabled={disabled}
            aria-expanded={open}
            aria-haspopup="listbox"
            aria-required={required || undefined}
            aria-controls={open ? listId : undefined}
            data-name={name || undefined}
            data-value={currentValue}
            data-state={open ? 'open' : 'closed'}
            className={`ws-control ws-select-trigger${open ? ' is-open' : ''}${currentValue === '' ? ' is-placeholder' : ''}`}
            onClick={openMenu}
            onKeyDown={onTriggerKeyDown}
          >
            <span className="ws-select-label">{displayLabel}</span>
            <ChevronDown size={16} className={`ws-select-chevron${open ? ' is-open' : ''}`} aria-hidden="true" />
          </button>
          {container && createPortal(
            <AnimatePresence>
              {open && (
                <motion.div
                  ref={listRef}
                  id={listId}
                  role="listbox"
                  aria-label="下拉选项"
                  initial={{ opacity: 0, y: -4, scale: 0.985 }}
                  animate={{ opacity: 1, y: 0, scale: 1 }}
                  exit={{ opacity: 0, y: -4, scale: 0.985 }}
                  transition={{ duration: 0.14, ease: [0.16, 1, 0.3, 1] }}
                  className="ws-select-popover workspace"
                  style={{ top: `${pos.top}px`, left: `${pos.left}px`, width: `${pos.width}px` }}
                >
                  <ul className="ws-select-list">
                    {entries.map(([optKey, optLabel], idx) => {
                      const active = optKey === currentValue
                      const focused = idx === activeIndex
                      return (
                        <li key={optKey}>
                          <button
                            type="button"
                            role="option"
                            aria-selected={active}
                            data-value={optKey}
                            className={`ws-select-option${active ? ' is-selected' : ''}${focused ? ' is-focused' : ''}`}
                            onMouseEnter={() => setActiveIndex(idx)}
                            onClick={() => choose(optKey)}
                          >
                            <span className="ws-select-option-text">{optLabel}</span>
                            {active && <Check size={15} className="ws-select-check" aria-hidden="true" />}
                          </button>
                        </li>
                      )
                    })}
                  </ul>
                </motion.div>
              )}
            </AnimatePresence>,
            container,
          )}
        </span>
      )}
    </Field>
  )
}

export function Checkbox({ children, ...props }: ComponentProps<'input'>) {
  return (
    <label className="ws-check">
      <input {...props} type="checkbox" className="ws-check-native" />
      <span className="ws-check-box" aria-hidden="true">
        <svg aria-hidden="true" viewBox="0 0 16 16" width="12" height="12" fill="none">
          <path d="M3.2 8.4L6.5 11.7L12.8 4.8" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      </span>
      <span className="ws-check-text">{children}</span>
    </label>
  )
}

export function Message({ children, error = false }: { children: ReactNode; error?: boolean }) {
  const Icon = error ? AlertCircle : CheckCircle2
  return <div className={'ws-message ' + (error ? 'ws-error' : '')} role={error ? 'alert' : 'status'}>
    <Icon size={17} aria-hidden="true" /><span>{children}</span>
  </div>
}

export function Empty({ icon: Icon, title, text, children }: { icon: LucideIcon; title: string; text: string; children?: ReactNode }) {
  return <div className="ws-empty">
    <div className="ws-empty-visual" aria-hidden="true">
      <svg aria-hidden="true" viewBox="0 0 88 88" width="76" height="76" fill="none" className="ws-empty-rings">
        <circle cx="44" cy="44" r="41" stroke="currentColor" strokeOpacity="0.12" strokeWidth="1.2" strokeDasharray="4 4" />
        <circle cx="44" cy="44" r="30" fill="var(--ws-green-soft)" fillOpacity="0.65" />
      </svg>
      <div className="ws-empty-icon"><Icon size={24} aria-hidden="true" /></div>
    </div>
    <h3>{title}</h3><p>{text}</p>{children && <div className="ws-actions">{children}</div>}
  </div>
}

export function Dialog({ title, subtitle, onClose, children, wide = false }: { title: string; subtitle?: string; onClose: () => void; children: ReactNode; wide?: boolean }) {
  const id = useId()
  const dialog = useRef<HTMLDialogElement>(null)
  useEffect(() => {
    if (dialog.current && !dialog.current.open) dialog.current.showModal()
  }, [])
  function dismiss() {
    // Restore focus now and unmount before a queued native close can dismiss a reopened job.
    dialog.current?.close()
    flushSync(onClose)
  }
  return <dialog ref={dialog} aria-labelledby={id} aria-describedby={subtitle ? id + '-brief' : undefined}
    className={'ws-dialog workspace' + (wide ? ' ws-dialog-wide' : '')} onCancel={event => { event.preventDefault(); dismiss() }}>
    <div className="ws-dialog-body">
      <header className="ws-dialog-header">
        <div><h2 id={id}>{title}</h2>{subtitle && <p id={id + '-brief'}>{subtitle}</p>}</div>
        <Button type="button" variant="ghost" size="icon" onClick={dismiss} aria-label="关闭窗口"><X aria-hidden="true" /></Button>
      </header>
      <div className="ws-dialog-content">{children}</div>
    </div>
  </dialog>
}

export function CopyButton({ text, label, notify }: { text: string; label: string; notify: Notice }) {
  const [result, setResult] = useState<'ready' | 'copied' | 'failed'>('ready')
  async function copy() {
    try {
      if (!navigator.clipboard) throw new Error('当前环境不支持复制。请选择文案后手动复制。')
      await navigator.clipboard.writeText(safeCopyText(text))
      setResult('copied')
      notify('已复制到剪贴板。')
    } catch {
      setResult('failed')
      notify('无法写入剪贴板，请选择文案后手动复制。', true)
    }
  }
  return <div className="ws-actions">
    <Button type="button" variant="outline" disabled={!safeCopyText(text)} onClick={copy}><Clipboard aria-hidden="true" />{label}</Button>
    <span className="ws-muted" aria-live="polite">{result === 'copied' ? '已复制' : result === 'failed' ? '复制失败，请手动选择文字。' : ''}</span>
  </div>
}

export function downloadLocal(content: string | Blob, filename: string, mime = 'text/plain;charset=utf-8') {
  const url = URL.createObjectURL(typeof content === 'string' ? new Blob([content], { type: mime }) : content)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  link.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

export function useCurrentDay() {
  return useSyncExternalStore(subscribeDay, localDateKey, () => '')
}

function subscribeDay(callback: () => void) {
  const interval = setInterval(callback, 60_000)
  window.addEventListener('focus', callback)
  return () => { clearInterval(interval); window.removeEventListener('focus', callback) }
}
