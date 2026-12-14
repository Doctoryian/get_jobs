import { indexCrossSourceApplications, indexRejectedCompanyRoles } from './cross-source.ts'
import {
  PREP_STEPS, isConfirmedManualApplication, isUnreviewedOpportunity, jobApplicationSignal, manualApplicationSignals, normalizeLink,
  type Job, type ManualAction, type PrepStep, type Workspace,
} from './workspace.ts'

const steps = Object.keys(PREP_STEPS) as PrepStep[]
type PreparationReason = 'resume' | 'checklist' | 'channel'
type VerificationReason = 'review' | 'imported' | 'progress' | 'similar' | 'date'

export type ApplicationWorklistEntry =
  | { state: 'ready'; job: Job; resumeName: string }
  | { state: 'prepare'; job: Job; reason: PreparationReason; remaining: number }
  | { state: 'verify'; job: Job; reason: VerificationReason }
  | { state: 'confirmed'; job: Job; record: ManualAction }

export type ApplicationWorklistState = ApplicationWorklistEntry['state']
export type ApplicationWorklistGroups = { [State in ApplicationWorklistState]: Extract<ApplicationWorklistEntry, { state: State }>[] }

export function nextApplicationWorklistGroup(board: ApplicationWorklistGroups) {
  return (['ready', 'verify', 'prepare'] as const).find(state => board[state].length > 0)
}

// Derived only from existing workbench records; this is not a send queue.
export function applicationWorklist(data: Pick<Workspace, 'jobs' | 'resumes' | 'manualActions'>, today: string): ApplicationWorklistGroups {
  const board: ApplicationWorklistGroups = { ready: [], prepare: [], verify: [], confirmed: [] }
  if (!today) return board
  const records = (data.manualActions ?? []).filter(row => row.day <= today)
  const futureApplications = new Set((data.manualActions ?? [])
    .filter(row => row.day > today && row.kind === 'application' && row.result !== 'failed').map(row => row.jobId))
  const signals = manualApplicationSignals(records)
  const clues = indexCrossSourceApplications(data.jobs, signals)
  const rejectedRoles = indexRejectedCompanyRoles(data.jobs)
  const resumes = new Map(data.resumes.map(resume => [resume.id, resume]))
  const confirmed = new Map<string, ManualAction>()
  for (const row of records) {
    if (isConfirmedManualApplication(row) && row.day > (confirmed.get(row.jobId)?.day ?? '')) confirmed.set(row.jobId, row)
  }

  const jobs = [...data.jobs].sort((a, b) => b.createdAt.localeCompare(a.createdAt) || a.id.localeCompare(b.id))
  for (const job of jobs) {
    if (job.stage === 'closed' || job.stage === 'rejected') continue
    const record = confirmed.get(job.id)
    if (record) { board.confirmed.push({ state: 'confirmed', job, record }); continue }
    if (job.stage !== 'saved' || !isUnreviewedOpportunity(job, undefined)) continue
    const signal = jobApplicationSignal(job, signals.get(job.id))
    // A rejection elsewhere blocks a new application, not verification of this job's own record.
    if (!signal && !futureApplications.has(job.id) && rejectedRoles(job).length > 0) continue
    const reason: VerificationReason | undefined = signal && signal !== 'confirmed' ? signal
      : futureApplications.has(job.id) ? 'date' : clues(job).length ? 'similar' : undefined
    if (reason) { board.verify.push({ state: 'verify', job, reason }); continue }
    const resume = resumes.get(job.resumeId)
    const remaining = steps.filter(step => !job.prep.includes(step)).length
    const missing: PreparationReason | undefined = !resume ? 'resume' : remaining ? 'checklist' : !normalizeLink(job.url) ? 'channel' : undefined
    if (missing) board.prepare.push({ state: 'prepare', job, reason: missing, remaining })
    else if (resume) board.ready.push({ state: 'ready', job, resumeName: resume.name })
  }
  board.confirmed.sort((a, b) => b.record.day.localeCompare(a.record.day))
  return board
}
