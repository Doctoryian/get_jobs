import { reviewedSource } from './resume-import.ts'
import { isWorkspaceId } from './workspace.ts'

const ADVICE = '#job-advice'
const ATTACHMENT = '#resume-attachment'
const JOB = '#radar?'
const HASH_LIMIT = 512
export const OFFER_DECISION_SECTION = 'offer-decision'
const OFFER = `#${OFFER_DECISION_SECTION}`
const OFFER_QUERY = `${OFFER}?`

export type JobAdviceRoute = { kind: 'job'; jobId: string; resumeId: string } | { kind: 'invalid' }
export type OfferDecisionRoute = { kind: 'job'; jobId: string } | { kind: 'invalid' }

export function jobAdviceHash(jobId: string, resumeId = '') {
  return jobResumeHash(ADVICE, jobId, resumeId)
}

export function jobAttachmentHash(jobId: string, resumeId: string) {
  return reviewedSource(resumeId) ? jobResumeHash(ATTACHMENT, jobId, resumeId) : ''
}

function jobResumeHash(marker: string, jobId: string, resumeId: string) {
  if (!isWorkspaceId(jobId)) return ''
  const details = new URLSearchParams({ job: jobId })
  if (reviewedSource(resumeId)) details.set('resume', resumeId)
  return `${marker}?${details}`
}

export function readJobAdviceHash(hash: string): JobAdviceRoute | null {
  return readJobResumeHash(hash, ADVICE, false)
}

export function readJobAttachmentHash(hash: string): JobAdviceRoute | null {
  return readJobResumeHash(hash, ATTACHMENT, true)
}

function readJobResumeHash(hash: string, marker: string, requireResume: boolean): JobAdviceRoute | null {
  const query = `${marker}?`
  if (hash === marker || (hash.startsWith(query) && hash.length > HASH_LIMIT)) return { kind: 'invalid' }
  if (!hash.startsWith(query)) return null
  const details = new URLSearchParams(hash.slice(query.length))
  const jobId = details.get('job')
  const resumeId = details.get('resume')
  if (!isWorkspaceId(jobId) || (resumeId === null ? requireResume : !reviewedSource(resumeId)) ||
    details.getAll('job').length !== 1 || details.getAll('resume').length > 1 ||
    [...details.keys()].some(name => name !== 'job' && name !== 'resume')) return { kind: 'invalid' }
  return { kind: 'job', jobId, resumeId: resumeId ?? '' }
}

export function workspaceJobHash(jobId: string) {
  if (!isWorkspaceId(jobId)) return '#radar'
  return JOB + new URLSearchParams({ job: jobId }).toString()
}

export function readWorkspaceJobHash(hash: string) {
  return readSingleJobHash(hash, JOB)
}

export function offerDecisionHash(jobId: string) {
  return isWorkspaceId(jobId) ? `${OFFER_QUERY}${new URLSearchParams({ job: jobId })}` : OFFER
}

export function readOfferDecisionHash(hash: string): OfferDecisionRoute | null {
  if (!hash.startsWith(OFFER_QUERY)) return null
  const jobId = readSingleJobHash(hash, OFFER_QUERY)
  return jobId ? { kind: 'job', jobId } : { kind: 'invalid' }
}

function readSingleJobHash(hash: string, prefix: string) {
  if (!hash.startsWith(prefix) || hash.length > HASH_LIMIT) return ''
  const details = new URLSearchParams(hash.slice(prefix.length))
  const jobId = details.get('job')
  return [...details.keys()].length === 1 && isWorkspaceId(jobId) ? jobId : ''
}
