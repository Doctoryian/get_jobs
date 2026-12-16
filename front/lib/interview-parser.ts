export interface ParsedInterviewInvite {
  date: string
  time: string
  label: string
  nextStep: string
  matchedFields: number
}

const WEEKDAY_MAP: Record<string, number> = {
  一: 1,
  二: 2,
  三: 3,
  四: 4,
  五: 5,
  六: 6,
  日: 7,
  天: 7,
}

const CN_NUM: Record<string, number> = {
  零: 0,
  一: 1,
  二: 2,
  两: 2,
  三: 3,
  四: 4,
  五: 5,
  六: 6,
  七: 7,
  八: 8,
  九: 9,
  十: 10,
}

function parseIsoParts(iso: string): { y: number; m: number; d: number } | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(iso.trim())
  if (!m) return null
  const y = Number(m[1])
  const mo = Number(m[2])
  const d = Number(m[3])
  const dt = new Date(y, mo - 1, d)
  if (dt.getFullYear() !== y || dt.getMonth() !== mo - 1 || dt.getDate() !== d) return null
  return { y, m: mo, d }
}

function formatIso(dt: Date): string {
  return `${dt.getFullYear()}-${String(dt.getMonth() + 1).padStart(2, '0')}-${String(dt.getDate()).padStart(2, '0')}`
}

function addDays(base: { y: number; m: number; d: number }, delta: number): string {
  const dt = new Date(base.y, base.m - 1, base.d)
  dt.setDate(dt.getDate() + delta)
  return formatIso(dt)
}

function isoWeekday(base: { y: number; m: number; d: number }): number {
  const day = new Date(base.y, base.m - 1, base.d).getDay()
  return day === 0 ? 7 : day
}

function parseSmallCnHour(raw: string): number | null {
  if (/^\d{1,2}$/.test(raw)) return Number(raw)
  if (raw.length === 1 && raw in CN_NUM) return CN_NUM[raw]
  if (raw === '十一') return 11
  if (raw === '十二') return 12
  return null
}

function extractDate(text: string, today: string): string {
  const base = parseIsoParts(today)
  // 1. Explicit YYYY-MM-DD / YYYY/MM/DD / YYYY年M月D日
  const full = text.match(/(20\d{2})\s*[-/年.]\s*(\d{1,2})\s*[-/月.]\s*(\d{1,2})[日号]?/)
  if (full) {
    const y = Number(full[1])
    const mo = Number(full[2])
    const d = Number(full[3])
    const candidate = `${y}-${String(mo).padStart(2, '0')}-${String(d).padStart(2, '0')}`
    if (parseIsoParts(candidate)) return candidate
  }

  // 2. Explicit M月D日 / M月D号 (prefer this before bare M/D to avoid false hits)
  const cnMd = text.match(/(?<!\d)(\d{1,2})\s*月\s*(\d{1,2})\s*[日号]/)
  if (cnMd && base) {
    const mo = Number(cnMd[1])
    const d = Number(cnMd[2])
    let y = base.y
    const thisYear = new Date(y, mo - 1, d)
    const todayDate = new Date(base.y, base.m - 1, base.d)
    if (thisYear.getMonth() === mo - 1 && thisYear.getDate() === d) {
      const diffDays = (thisYear.getTime() - todayDate.getTime()) / 86400000
      if (diffDays < -60) y += 1
      const candidate = `${y}-${String(mo).padStart(2, '0')}-${String(d).padStart(2, '0')}`
      if (parseIsoParts(candidate)) return candidate
    }
  }

  // 3. Relative day keywords
  if (base) {
    if (/大后天/.test(text)) return addDays(base, 3)
    if (/后天/.test(text)) return addDays(base, 2)
    if (/明[天日]/.test(text)) return addDays(base, 1)
    if (/今[天日]/.test(text)) return addDays(base, 0)

    // 4. 下周X / 本周X / 周X / 星期X
    const wk = text.match(/(下个?|本|这)?(?:周|星期|礼拜)([一二三四五六日天])/)
    if (wk) {
      const prefix = wk[1] || ''
      const targetDow = WEEKDAY_MAP[wk[2]]
      const currentDow = isoWeekday(base)
      let delta = targetDow - currentDow
      if (prefix.startsWith('下')) {
        delta += 7
      } else if (!prefix && delta < 0) {
        delta += 7
      }
      return addDays(base, delta)
    }
  }

  // 5. Bare M/D or M-D
  const slashMd = text.match(/(?<![\d:-])(1[0-2]|0?[1-9])\s*[/.-]\s*([12]\d|3[01]|0?[1-9])(?![\d:])/)
  if (slashMd && base) {
    const mo = Number(slashMd[1])
    const d = Number(slashMd[2])
    let y = base.y
    const thisYear = new Date(y, mo - 1, d)
    const todayDate = new Date(base.y, base.m - 1, base.d)
    if (thisYear.getMonth() === mo - 1 && thisYear.getDate() === d) {
      const diffDays = (thisYear.getTime() - todayDate.getTime()) / 86400000
      if (diffDays < -60) y += 1
      const candidate = `${y}-${String(mo).padStart(2, '0')}-${String(d).padStart(2, '0')}`
      if (parseIsoParts(candidate)) return candidate
    }
  }

  return ''
}

function normalizeHour(hour: number, period: string): number {
  if ((period === '下午' || period === '傍晚' || period === '晚上' || period === '晚') && hour >= 1 && hour <= 11) {
    return hour + 12
  }
  if (period === '中午' && hour >= 1 && hour <= 3) {
    return hour + 12
  }
  return hour
}

function extractTime(text: string): string {
  // 1. (上午/下午/晚上/中午)? HH:MM or HH：MM
  const colon = text.match(/(上午|早上|早|中午|下午|傍晚|晚上|晚)?\s*(\d{1,2})\s*[:：]\s*(\d{2})/)
  if (colon) {
    const period = colon[1] || ''
    const h = normalizeHour(Number(colon[2]), period)
    const m = Number(colon[3])
    if (h >= 0 && h <= 23 && m >= 0 && m <= 59) {
      return `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}`
    }
  }

  // 2. (上午/下午/晚上/中午)? X点(半|30分|15分|整)?
  const cnTime = text.match(/(上午|早上|早|中午|下午|傍晚|晚上|晚)?\s*(\d{1,2}|十[一二]?|[一二两三四五六七八九])\s*[点时]\s*(半|(\d{1,2})\s*分?)?/)
  if (cnTime) {
    const period = cnTime[1] || ''
    const rawHour = parseSmallCnHour(cnTime[2])
    if (rawHour !== null) {
      const h = normalizeHour(rawHour, period)
      const m = cnTime[3] === '半' ? 30 : cnTime[4] ? Number(cnTime[4]) : 0
      if (h >= 0 && h <= 23 && m >= 0 && m <= 59) {
        return `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}`
      }
    }
  }

  return ''
}

function extractRoundLabel(text: string): string {
  const patterns: Array<[RegExp, string]> = [
    [/HRBP\s*面|HR\s*面|人事面/i, 'HR 面'],
    [/CTO\s*面|VP\s*面|总监面|老板面|高管面/i, '终面 / 负责人面'],
    [/终面|最终面/i, '终面'],
    [/技术\s*一面|专业\s*一面/, '技术一面'],
    [/技术\s*二面|专业\s*二面/, '技术二面'],
    [/技术\s*三面/, '技术三面'],
    [/业务\s*一面/, '业务一面'],
    [/业务\s*二面/, '业务二面'],
    [/三面|第\s*[3三]\s*轮/, '三面'],
    [/二面|复试|复面|第\s*[2二]\s*轮/, '二面'],
    [/一面|初试|初面|第\s*[1一]\s*轮/, '一面'],
    [/技术面/, '技术面'],
    [/业务面/, '业务面'],
  ]
  for (const [re, label] of patterns) {
    if (re.test(text)) return label
  }
  return ''
}

function extractNextStep(text: string): string {
  const parts: string[] = []
  if (/腾讯会议/.test(text)) parts.push('腾讯会议')
  else if (/飞书会议|飞书视频/.test(text)) parts.push('飞书会议')
  else if (/钉钉会议|钉钉视频/.test(text)) parts.push('钉钉会议')
  else if (/zoom/i.test(text)) parts.push('Zoom 视频')
  else if (/视频|线上|远程/.test(text)) parts.push('线上视频面试')
  else if (/现场|线下|到司|公司地址|大厦|园区/.test(text)) parts.push('现场面试')
  else if (/电话/.test(text)) parts.push('电话面试')

  const roomMatch = text.match(/(?:会议号|房间号|腾讯会议)[：:\s#]*(\d[\d\s-]{6,16}\d)/)
  if (roomMatch) {
    parts.push(`会议号 ${roomMatch[1].replace(/\s+/g, '')}`)
  }

  const addrMatch = text.match(/(?:面试地址|公司地址|地址)[：:]\s*([^\n，。；]{4,60})/)
  if (addrMatch) {
    parts.push(`地址：${addrMatch[1].trim()}`)
  }

  return parts.join(' · ').slice(0, 240)
}

/**
 * 0-Token 本地解析中文 HR 约面消息，提取日期、时间、轮次与形式，预填面试表单供用户核对。
 */
export function parseInterviewInvite(text: string, today: string): ParsedInterviewInvite {
  const cleaned = text.trim()
  if (!cleaned) {
    return { date: '', time: '', label: '', nextStep: '', matchedFields: 0 }
  }
  const date = extractDate(cleaned, today)
  const time = extractTime(cleaned)
  const label = extractRoundLabel(cleaned)
  const nextStep = extractNextStep(cleaned)
  const matchedFields = [date, time, label, nextStep].filter(Boolean).length
  return { date, time, label, nextStep, matchedFields }
}
