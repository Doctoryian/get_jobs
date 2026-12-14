import { isResumeId, reviewedId } from './resume-identity.ts'
import { LIMITS, RESUME_SECTION_LIMITS, resetJobResumePrep, sameResumeMaterial, type Job, type Resume, type Workspace } from './workspace.ts'

export { isResumeId, reviewedSource } from './resume-identity.ts'

export const resumeFields = {
  fullName: { label: '姓名', max: 64, rows: 1 },
  phone: { label: '联系电话', max: 64, rows: 1 },
  email: { label: '邮箱', max: 160, rows: 1 },
  target: { label: '目标方向', max: 120, rows: 1 },
  skills: { label: '可证实的技能', max: 400, rows: 1 },
  summary: { label: '个人简介', max: 1200, rows: 3 },
  experience: { label: '工作经历', max: RESUME_SECTION_LIMITS.experience, rows: 4 },
  education: { label: '教育经历', max: RESUME_SECTION_LIMITS.education, rows: 3 },
  evidence: { label: '项目证据', max: RESUME_SECTION_LIMITS.evidence, rows: 4 },
} as const

export type ResumeField = keyof typeof resumeFields
export type DraftFields = Partial<Record<ResumeField, string>>
export type ResumeMethod = 'pdf-text' | 'ocr' | 'manual'

export type ResumeSource = { id: string; name: string; mediaType: string; size: number; createdAt: number }
export type ResumeVersion = { id: string; label: string; fields: DraftFields; createdAt: number }
export type ResumeImportDetail = {
  source: ResumeSource
  recognition: {
    pages: { number: number; method: ResumeMethod; text: string }[]
    suggestions: Partial<Record<ResumeField, { value: string; page: number; method: ResumeMethod }>>
    warnings: string[]
  }
  draft: DraftFields
  versions: ResumeVersion[]
}

export const RESUME_API = '/api/resume-imports'
export const MAX_RESUME_BYTES = 8 * 1024 * 1024
// 旧工作台曾在合并三段经历后截取前 3600 个字符；只在用户再次同步同一版本时比对原文。
export const LEGACY_SNAPSHOT_LENGTH = 3600

export function adoptReviewedVersion(data: Workspace, sourceId: string, version: ResumeVersion): Workspace {
  if (!isResumeId(sourceId) || !isResumeId(version.id)) throw new Error('简历来源或版本无效。')
  const id = reviewedId(sourceId, version.id)
  const fields = version.fields
  for (const key of ['evidence', 'experience', 'education'] as const) {
    const value = fields[key]
    if (value !== undefined && (typeof value !== 'string' || value.length > resumeFields[key].max)) {
      throw new Error(`${resumeFields[key].label}格式有误或超过上限，未修改工作台。`)
    }
  }
  const brief = [
    fields.evidence ? '项目：' + fields.evidence : '',
    fields.experience ? '工作：' + fields.experience : '',
    fields.education ? '教育：' + fields.education : '',
  ].filter(Boolean).join('\n\n')
  const row: Resume = {
    id, name: version.label, target: fields.target ?? '', summary: fields.summary ?? '', skills: fields.skills ?? '', evidence: brief,
  }
  const current = data.resumes.find(r => r.id === id)
  if (current) {
    if (sameResumeMaterial(current, row)) return data
    if (current.evidence.length !== LEGACY_SNAPSHOT_LENGTH || !brief.startsWith(current.evidence) ||
      !sameResumeMaterial(current, { ...row, evidence: current.evidence })) {
      throw new Error('工作台快照与本机核对版不一致，未覆盖。请先核对来源。')
    }
    return {
      ...data,
      resumes: data.resumes.map(r => r.id === id ? row : r),
      jobs: data.jobs.map(j => j.resumeId === id ? resetJobResumePrep(j) : j),
    }
  }
  if (data.resumes.length >= LIMITS.resumes) throw new Error('工作台简历版本已达上限。请先移除不再使用的快照或手工版本，本机原件仍保留。')
  if (data.resumes.some(r => r.name === version.label)) throw new Error('岗位工作台已有同名简历，请另存一个不同名称的核对版本。')
  return { ...data, resumes: [row, ...data.resumes] }
}

export type AdviceJobSnapshot = Pick<Job, 'id' | 'resumeId' | 'title' | 'company' | 'skills' | 'description'>

export function attachReviewedVersionToJob(data: Workspace, target: AdviceJobSnapshot, sourceId: string, version: ResumeVersion): Workspace {
  const job = data.jobs.find(row => row.id === target.id)
  if (!job || job.stage === 'closed') throw new Error('岗位已移除或归档，新版仍保存在本机简历库，未关联岗位。')
  if (job.resumeId !== target.resumeId || job.title !== target.title || job.company !== target.company ||
    job.skills !== target.skills || job.description !== target.description) {
    throw new Error('岗位要求或简历关联已在别处变更。新版仍在本机简历库，请返回岗位重新核对。')
  }
  const adopted = adoptReviewedVersion(data, sourceId, version)
  const resumeId = reviewedId(sourceId, version.id)
  if (job.resumeId === resumeId) return adopted
  return { ...adopted, jobs: adopted.jobs.map(row => row.id === job.id ? resetJobResumePrep(row, resumeId) : row) }
}

export class ResumeRequestError extends Error {
  readonly status: number

  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

export async function resumeRequest<T>(path = '', init?: RequestInit): Promise<T> {
  const response = await fetch(RESUME_API + path, {
    cache: 'no-store', redirect: 'error', signal: AbortSignal.timeout(45_000), ...init,
  })
  if (response.status === 401) throw new ResumeRequestError(401, '本地授权已失效。请刷新并重新授权后重试。')
  if (!response.ok) {
    const body: unknown = await response.json().catch(() => null)
    const message = body && typeof body === 'object' && 'message' in body ? body.message : null
    throw new ResumeRequestError(response.status, typeof message === 'string' ? message : '操作未完成，请检查本机服务后重试。')
  }
  return response.json() as Promise<T>
}
