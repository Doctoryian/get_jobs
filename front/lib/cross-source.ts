import { jobApplicationSignal, type ApplicationSignal, type Job } from './workspace.ts'
export {
  archiveSameCompanyRoleSiblings,
  findActiveSameCompanyRoleSiblings,
  indexRejectedCompanyRoles,
  normalizeCompanyName,
  roleFamily,
  type RejectedRoleClue,
} from './role-family.ts'

type Attempts = ReadonlyMap<string, Parameters<typeof jobApplicationSignal>[1]>
type Candidate = { job: Job; signal: ApplicationSignal; location: string }
export type CrossSourceClue = { job: Job; signal: ApplicationSignal; locationMatched: boolean }

const strength: Record<ApplicationSignal, number> = { confirmed: 0, review: 1, imported: 2, progress: 3 }
const unspecified = new Set(['', '-', '--', '未知', '待确认', '未注明', '不限'])
const vagueLocation = new Set(['地点待确认', '地点未知', '地点未注明', '工作地点待确认', '地点不限'])
const comparable = (value: string) => value.normalize('NFKC').toLowerCase().replace(/\s+/g, '')

function identity(job: Job) {
  const title = comparable(job.title)
  const company = comparable(job.company)
  return unspecified.has(title) || unspecified.has(company) ? '' : JSON.stringify([company, title])
}

function knownLocation(value: string) {
  const location = comparable(value)
  if (unspecified.has(location) || vagueLocation.has(location)) return ''
  // Platforms may append 市 to the same place name. Keep other differences conservative.
  return location.replace(/(.)市$/u, '$1')
}

// Similar records are clues, never evidence that the current job was applied to.
export function indexCrossSourceApplications(jobs: readonly Job[], attempts: Attempts) {
  const groups = new Map<string, Candidate[]>()
  for (const job of jobs) {
    const signal = jobApplicationSignal(job, attempts.get(job.id))
    if (!signal) continue
    const key = identity(job)
    if (!key) continue
    const entry = { job, signal, location: knownLocation(job.location) }
    const group = groups.get(key)
    if (group) group.push(entry)
    else groups.set(key, [entry])
  }
  for (const group of groups.values()) {
    group.sort((first, second) => strength[first.signal] - strength[second.signal] ||
      second.job.createdAt.localeCompare(first.job.createdAt) || first.job.id.localeCompare(second.job.id))
  }
  return (current: Job): CrossSourceClue[] => {
    const group = groups.get(identity(current))
    if (!group) return []
    const location = knownLocation(current.location)
    return group.flatMap(candidate => {
      const { job, signal, location: other } = candidate
      if (current.id === job.id || current.source === job.source || (location && other && location !== other) ||
        (current.workplace !== 'unknown' && job.workplace !== 'unknown' && current.workplace !== job.workplace)) return []
      return [{ job, signal, locationMatched: location !== '' && location === other }]
    })
  }
}
