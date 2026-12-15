import type { CandidateItem } from './candidate-pool.ts'
import type { Workspace } from './workspace.ts'

export const VOTES = { yes: '值得联系', no: '不合适', abstain: '资料不足' } as const
export const BASIS = { duties: '职责方向', skills: '任职条件', employment: '用工与风险', conditions: '地点或薪酬', unknown: '依据不足' } as const
export type Vote = keyof typeof VOTES
export type Basis = keyof typeof BASIS
export type SecondOpinion = { score: number | null; employment: 'direct' | 'risk' | 'unknown' }
export type Comparison = {
  schema: 1; id: number; platform: CandidateItem['platform']; revision: string; minimum: number
  vote: Vote; basis: Basis; corrected: Vote; original: Vote; score: number | null; blocked: boolean
  second: SecondOpinion | null; elapsed: number
}

export function offlineOnly(item: CandidateItem) {
  return !['MATCH', 'SKIP_AI', 'SKIP_AI_REJECT', 'SCORE_FAILED', 'NO_AI', 'NEEDS_REVIEW', 'MISSING_INFO'].includes(item.decision)
    || !!(item.bossFacts?.blacklistReason || item.bossFacts?.outsourcingReason || item.bossFacts?.closed)
}

function scoreValue(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0 && value <= 100
}

export function makeComparison(item: CandidateItem, minimum: number, vote: Vote, basis: Basis, corrected: Vote,
  opinion: SecondOpinion | null, elapsed: number): Comparison {
  const blocked = offlineOnly(item)
  const score = ['MATCH', 'SKIP_AI'].includes(item.decision) && scoreValue(item.score) ? item.score : null
  const original = score === null ? 'abstain' : item.decision === 'MATCH' && score >= minimum ? 'yes' : 'no'
  const second = !blocked && opinion ? { score: opinion.score, employment: opinion.employment } : null
  return { schema: 1, id: item.id, platform: item.platform, revision: item.updatedAt || '', minimum, vote, basis,
    corrected, original, score, blocked, second, elapsed: Math.max(0, Math.round(elapsed)) }
}

export function validComparisons(value: unknown): value is Comparison[] {
  if (!Array.isArray(value) || value.length > 500) return false
  const seen = new Set<string>()
  return value.every((r: Comparison) => {
    if (!r || typeof r !== 'object' || Object.keys(r).length !== 13 || r.schema !== 1 ||
      !Number.isSafeInteger(r.id) || r.id < 1 || !['boss', 'liepin', 'zhilian', '51job'].includes(r.platform) ||
      typeof r.revision !== 'string' || (r.revision && !/^\d{4}-\d\d-\d\d[T ]\d\d:\d\d(?::\d\d(?:\.\d{1,9})?)?Z?$/.test(r.revision)) ||
      !Number.isInteger(r.minimum) || r.minimum < 40 || r.minimum > 95 || typeof r.blocked !== 'boolean' ||
      !['yes', 'no', 'abstain'].includes(r.vote) || !['yes', 'no', 'abstain'].includes(r.corrected) ||
      !['yes', 'no', 'abstain'].includes(r.original) || typeof r.basis !== 'string' || !Object.hasOwn(BASIS, r.basis) ||
      !(r.score === null || scoreValue(r.score)) || !Number.isSafeInteger(r.elapsed) || r.elapsed < 0 ||
      (r.second !== null && (r.blocked || !r.second || typeof r.second !== 'object' || Object.keys(r.second).length !== 2 ||
        !(r.second.score === null || scoreValue(r.second.score)) || !['direct', 'risk', 'unknown'].includes(r.second.employment)))) return false
    const key = r.platform + ':' + r.id
    if (seen.has(key)) return false
    seen.add(key)
    return true
  })
}

export function comparisonFor(data: Workspace, item: Pick<Comparison, 'platform' | 'id'>) {
  return data.comparisons?.find(row => row.platform === item.platform && row.id === item.id)
}

function assertCurrent(current: Comparison | undefined, expected: Comparison | undefined) {
  if (JSON.stringify(current) !== JSON.stringify(expected)) throw new Error('本机对照已变化，请刷新后重新判断。')
}

export function removeComparison(data: Workspace, expected: Comparison): Workspace {
  const current = comparisonFor(data, expected)
  assertCurrent(current, expected)
  return { ...data, comparisons: (data.comparisons ?? []).filter(row => row !== current) }
}

export function saveComparison(data: Workspace, entry: Comparison, expected?: Comparison): Workspace {
  const current = comparisonFor(data, entry)
  if (JSON.stringify(current) === JSON.stringify(entry)) return data
  assertCurrent(current, expected)
  const comparisons = [entry, ...(data.comparisons ?? []).filter(row => row !== current)]
  if (!validComparisons(comparisons)) throw new Error('盲评记录无效或超过 500 条，请先整理本机对照。')
  return { ...data, comparisons }
}

export function ratio(numerator: number, denominator: number) {
  return denominator === 0 ? '暂无样本' : numerator + '/' + denominator + ' · ' + Math.round(numerator * 1000 / denominator) / 10 + '%'
}

export function comparisonStats(rows: readonly Comparison[]) {
  const paired = rows.filter(row => row.second && !row.blocked && row.vote !== 'abstain')
  const positives = paired.filter(row => row.vote === 'yes')
  function metrics(column: 'original' | 'corrected') {
    const recommended = paired.filter(row => row[column] === 'yes')
    return {
      falsePositive: ratio(recommended.filter(row => row.vote === 'no').length, recommended.length),
      missed: ratio(positives.filter(row => row[column] !== 'yes').length, positives.length),
      abstain: paired.filter(row => row[column] === 'abstain').length,
    }
  }
  return {
    count: rows.length, paired: paired.length, blocked: rows.filter(row => row.blocked).length,
    unknown: rows.filter(row => row.vote === 'abstain').length, noOpinion: rows.filter(row => !row.blocked && !row.second).length,
    insufficient: paired.filter(row => row.second?.score === null).length,
    averageSeconds: paired.length ? Math.round(paired.reduce((sum, row) => sum + row.elapsed, 0) / paired.length / 100) / 10 : null,
    original: metrics('original'), reviewed: metrics('corrected'),
  }
}
