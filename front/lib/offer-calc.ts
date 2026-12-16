export type OfferRiskLevel = 'LOW' | 'MEDIUM' | 'HIGH' | 'UNKNOWN'

export interface OfferItem {
  id: string
  company: string
  role: string
  monthlyK: number
  months: number
  annualBonusW: number
  equityAnnualW: number
  housingFundPct: number
  commuteMinutesOneWay: number
  workHoursPerDay: number
  workDaysPerYear: number
  riskLevel: OfferRiskLevel
  note: string
}

export interface OfferMetrics {
  annualBaseW: number
  annualCashW: number
  annualPreFundW: number
  annualHousingFundW: number
  annualComprehensiveW: number
  monthlyAvgCashK: number
  dailyTotalHours: number
  effectiveHourlyYuan: number
}

function round1(value: number): number {
  return Math.round(value * 10) / 10
}

function clampNonNegative(value: number): number {
  return Number.isFinite(value) && value > 0 ? value : 0
}

/**
 * 计算 Offer 年现金、双边公积金、含公积金与股票的综合总包，以及折算通勤时间后的等效时薪。
 */
export function evaluateOffer(item: OfferItem): OfferMetrics {
  const monthlyK = clampNonNegative(item.monthlyK)
  const months = clampNonNegative(item.months)
  const annualBonusW = clampNonNegative(item.annualBonusW)
  const equityAnnualW = clampNonNegative(item.equityAnnualW)
  const fundPct = Math.min(24, clampNonNegative(item.housingFundPct))
  const commute = clampNonNegative(item.commuteMinutesOneWay)
  const workHours = clampNonNegative(item.workHoursPerDay) || 8
  const workDays = clampNonNegative(item.workDaysPerYear) || 250

  const annualBaseW = (monthlyK * months) / 10
  const annualCashW = annualBaseW + annualBonusW
  const annualPreFundW = annualCashW + equityAnnualW
  // 双边公积金（个人 + 公司）按 12 个月标准基数估算
  const annualHousingFundW = (monthlyK * 12 * (fundPct / 100) * 2) / 10
  const annualComprehensiveW = annualPreFundW + annualHousingFundW
  const monthlyAvgCashK = (annualCashW * 10) / 12
  const dailyTotalHours = workHours + (commute * 2) / 60
  const effectiveHourlyYuan = dailyTotalHours > 0 ? (annualComprehensiveW * 10000) / (workDays * dailyTotalHours) : 0

  return {
    annualBaseW: round1(annualBaseW),
    annualCashW: round1(annualCashW),
    annualPreFundW: round1(annualPreFundW),
    annualHousingFundW: round1(annualHousingFundW),
    annualComprehensiveW: round1(annualComprehensiveW),
    monthlyAvgCashK: round1(monthlyAvgCashK),
    dailyTotalHours: round1(dailyTotalHours),
    effectiveHourlyYuan: Math.round(effectiveHourlyYuan),
  }
}

/**
 * 从岗位薪资原文（如 "20-30K·14薪"、"22-28k"、"25000-35000元"）解析月薪中位数与发薪月数，用于导入预填。
 */
export function parseOfferSalaryHint(salaryText: string): { monthlyK: number; months: number } {
  const raw = (salaryText || '').trim()
  if (!raw) return { monthlyK: 20, months: 12 }

  const monthMatch = raw.match(/(\d{2})\s*薪/)
  const months = monthMatch ? Math.min(24, Math.max(12, Number(monthMatch[1]))) : 12

  const kMatch = raw.match(/(\d+(?:\.\d+)?)\s*[-~至]\s*(\d+(?:\.\d+)?)\s*[kK千]/)
  if (kMatch) {
    const low = Number(kMatch[1])
    const high = Number(kMatch[2])
    return { monthlyK: round1((low + high) / 2), months }
  }

  const singleK = raw.match(/(\d+(?:\.\d+)?)\s*[kK千]/)
  if (singleK) {
    return { monthlyK: round1(Number(singleK[1])), months }
  }

  const yuanMatch = raw.match(/(\d{4,6})\s*[-~至]\s*(\d{4,6})/)
  if (yuanMatch) {
    const low = Number(yuanMatch[1]) / 1000
    const high = Number(yuanMatch[2]) / 1000
    return { monthlyK: round1((low + high) / 2), months }
  }

  return { monthlyK: 20, months }
}
