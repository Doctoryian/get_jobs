import { resumeFields, type DraftFields, type ResumeImportDetail } from './resume-import.ts'

export const attachmentContactFields = ['fullName', 'phone', 'email'] as const
export type AttachmentContactField = typeof attachmentContactFields[number]

const sections = [
  ['target', '求职方向'], ['summary', '个人简介'], ['skills', '技能'],
  ['experience', '工作经历'], ['evidence', '项目经历'], ['education', '教育经历'],
] as const

// This reads only the immutable version's whitelisted fields, never its source file, JD, or draft.
export function applicationResume(fields: DraftFields, included: readonly AttachmentContactField[] = []) {
  const name = included.includes('fullName') ? fields.fullName?.trim() : ''
  const contacts = (['phone', 'email'] as const).flatMap(field => {
    const value = fields[field]?.trim()
    return value && included.includes(field) ? [{ field, label: resumeFields[field].label, value }] : []
  })
  return {
    heading: name || '个人简历', contacts,
    sections: sections.flatMap(([field, label]) => {
      const value = fields[field]?.trim()
      return value ? [{ field, label, value }] : []
    }),
  }
}

export type ApplicationResume = ReturnType<typeof applicationResume>

type OriginalPage = ResumeImportDetail['recognition']['pages'][number]
const sentences = (value: string) => value.split(/(?<=[。！？；!?;])|\n+|(?<=\.)\s+(?=[A-Z])/u)
  .map(row => row.trim()).filter(Boolean)
const fieldPrefix = /^(?:求职方向|求职意向|目标方向|项目经历|项目经验|项目证据|工作经历|工作经验|教育经历|教育背景|个人简介|专业技能|技能)\s*[:：]\s*/u

/** No substring or fuzzy matches: a modified number, unit or negation must not inherit a page reference. */
export function resumeOrigins(fields: DraftFields, pages: readonly OriginalPage[]) {
  const bySentence = new Map<string, Pick<OriginalPage, 'number' | 'method'>[]>()
  for (const { number, method, text } of pages) {
    if (method === 'manual') continue
    const keys = new Set(sentences(text).flatMap(line => [line, line.replace(fieldPrefix, '')]))
    for (const line of keys) {
      if (!bySentence.has(line)) bySentence.set(line, [])
      bySentence.get(line)!.push({ number, method })
    }
  }
  return applicationResume(fields).sections.flatMap(({ label, value }) => sentences(value).map((text, index) =>
    ({ label, index: index + 1, text, sources: bySentence.get(text) ?? [] })))
}

export function movementDetails(field: 'skills' | 'evidence', before: string, after: string) {
  const boundary = field === 'skills' ? /[ \t]*[、，,；;\n]+[ \t]*/u : /\n(?:[ \t]*\n)+/u
  const originals = before.split(boundary)
  const remaining = new Set(originals.map((_, index) => index))
  const result: { from: number; to: number; text: string }[] = []
  for (const text of after.split(boundary)) {
    const index = originals.findIndex((part, i) => remaining.has(i) && part === text)
    if (index === -1 || !text.trim()) return []
    remaining.delete(index)
    result.push({ from: index + 1, to: result.length + 1, text })
  }
  return remaining.size === 0 ? result : []
}

export function applicationResumeText(resume: ApplicationResume) {
  const lines = [
    resume.heading,
    ...resume.contacts.map(row => `${row.label}：${row.value}`),
    ...resume.sections.map(row => `\n${row.label}\n${row.value}`),
  ]
  return `${lines.join('\n')}\n`
}
