import { resumeFields, type DraftFields } from './resume-import.ts'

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

export function applicationResumeText(resume: ApplicationResume) {
  const lines = [
    resume.heading,
    ...resume.contacts.map(row => `${row.label}：${row.value}`),
    ...resume.sections.map(row => `\n${row.label}\n${row.value}`),
  ]
  return `${lines.join('\n')}\n`
}
