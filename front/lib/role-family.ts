export type RoleComparableJob = {
  id: string
  title: string
  company: string
  stage: string
  createdAt: string
  followUp: string
  note: string
  interviews?: readonly { state: string }[]
}

export type RejectedRoleClue<T extends RoleComparableJob = RoleComparableJob> = {
  job: T
  roleFamily: string
}

const unspecified = new Set(['', '-', '--', '未知', '待确认', '未注明', '不限'])
const BRACKETS = /[（(\[【][^）)\]】]{0,40}[）)\]】]/gu
const SALARY_TOKEN = /\d+(?:\.\d+)?\s*[-~～至]\s*\d+(?:\.\d+)?\s*[kKwW万千](?:[·.]\d+薪)?/gu
const NOISE_TAGS = /(急招|急聘|高薪|双休|周末双休|五险一金|包吃住|直招|内推|远程|居家|外包|驻场|全职|兼职|接受应届|可实习)/giu
const SENIORITY_PREFIX = /^(资深|高级|中级|初级|专家级?|首席|核心|实习|应届|校招|社招|senior|junior|sr\.?|jr\.?|lead)\s*/iu
const GENERIC_SUFFIX = /(开发工程师|研发工程师|软件工程师|系统工程师|工程师|开发者|专员|岗位|职位|岗)$/iu
const TRAILING_ELLIPSIS = /(?:\.{2,}|…+)$/u
const WHITESPACE_AND_PUNCT = /[\s\-_/|·•、,，.。!！?？:：;；]+/gu

export function normalizeCompanyName(raw: string): string {
  const cleaned = raw.normalize('NFKC').trim().replace(TRAILING_ELLIPSIS, '').replace(/\s+/g, '').toLowerCase()
  return unspecified.has(cleaned) ? '' : cleaned
}

/**
 * 将岗位名称保守归一化为「岗位类型族」，用于识别同一公司不同 HR 发布的同类岗位。
 * 规则与后端 RoleFamilyNormalizer 保持一致。
 */
export function roleFamily(rawTitle: string): string {
  let s = rawTitle.normalize('NFKC').trim()
  if (!s || unspecified.has(s.toLowerCase())) return ''
  s = s.replace(BRACKETS, ' ').replace(SALARY_TOKEN, ' ').replace(NOISE_TAGS, ' ').trim()
  let prev = ''
  while (s !== prev) {
    prev = s
    s = s.replace(SENIORITY_PREFIX, '').trim()
  }
  const compact = s.replace(WHITESPACE_AND_PUNCT, '').toLowerCase()
  if (!compact || unspecified.has(compact)) return ''

  if (compact.includes('java') && (compact.includes('后端') || compact.includes('后台') || compact.includes('服务') || compact.includes('开发') || compact.includes('研发') || compact === 'java')) {
    return 'java后端'
  }
  if ((compact.includes('golang') || compact.startsWith('go')) && (compact.includes('后端') || compact.includes('后台') || compact.includes('服务') || compact.includes('开发') || compact.includes('研发') || compact === 'golang' || compact === 'go')) {
    return 'go后端'
  }
  if (compact.includes('python') && (compact.includes('后端') || compact.includes('后台') || compact.includes('服务') || compact.includes('开发') || compact.includes('研发') || compact === 'python')) {
    return 'python后端'
  }
  if (compact.includes('前端') || compact.includes('webfront') || compact.includes('frontend')) {
    return '前端开发'
  }
  if (compact.includes('测试开发') || compact.includes('测开')) {
    return '测试开发'
  }
  if (compact.includes('测试') || compact === 'qa') {
    return '软件测试'
  }
  if (compact.includes('运维') || compact.includes('devops') || compact === 'sre') {
    return '运维开发'
  }
  if (compact.includes('业务系统') && (compact.includes('开发') || compact.includes('实施'))) {
    return '业务系统开发'
  }
  if (compact.includes('实施') && (compact.includes('开发') || compact.includes('工程师') || compact.includes('顾问'))) {
    return '实施交付'
  }
  if (compact.includes('后端') || compact.includes('后台') || compact.includes('服务端')) {
    return '后端开发'
  }
  if (compact.includes('全栈')) {
    return '全栈开发'
  }
  if (compact.includes('大数据') || compact.includes('数据平台') || compact.includes('数据开发')) {
    return '数据开发'
  }
  if (compact.includes('数据分析')) {
    return '数据分析'
  }
  if (compact.includes('算法') || compact.includes('大模型') || compact.includes('llm') || compact.includes('nlp') || compact.includes('aigc')) {
    return '算法与ai'
  }
  if (compact.includes('产品经理') || compact.endsWith('产品')) {
    return '产品经理'
  }
  if (compact.includes('android') || compact.includes('安卓')) {
    return 'android开发'
  }
  if (compact.includes('ios')) {
    return 'ios开发'
  }
  const stripped = compact.replace(GENERIC_SUFFIX, '')
  return stripped || compact
}

function sameCompany(a: string, b: string): boolean {
  if (!a || !b) return false
  if (a === b) return true
  if (a.length >= 4 && b.startsWith(a)) return true
  return b.length >= 4 && a.startsWith(b)
}

/**
 * 索引已被标记为「已拒绝」的岗位，按「公司 + 岗位类型族」匹配同一公司其他 HR / 渠道发布的同类岗位。
 */
export function indexRejectedCompanyRoles<T extends RoleComparableJob>(jobs: readonly T[]) {
  const rejected = jobs
    .filter(job => job.stage === 'rejected')
    .map(job => ({ job, company: normalizeCompanyName(job.company), family: roleFamily(job.title) }))
    .filter(item => item.company !== '' && item.family !== '')
    .sort((a, b) => b.job.createdAt.localeCompare(a.job.createdAt) || a.job.id.localeCompare(b.job.id))

  return (current: T): RejectedRoleClue<T>[] => {
    if (!rejected.length) return []
    const company = normalizeCompanyName(current.company)
    const family = roleFamily(current.title)
    if (!company || !family) return []
    return rejected.flatMap(entry => {
      if (entry.job.id === current.id) return []
      if (entry.family !== family || !sameCompany(entry.company, company)) return []
      return [{ job: entry.job, roleFamily: family }]
    })
  }
}

/** 同类拒绝不能覆盖已安排的后续动作。 */
export function canSkipRejectedRole(job: RoleComparableJob): boolean {
  return job.stage !== 'closed' && job.stage !== 'rejected' && job.stage !== 'interview' && job.stage !== 'offer' &&
    !job.followUp && !job.interviews?.some(round => round.state === 'scheduled' || round.state === 'awaiting')
}

export function findActiveSameCompanyRoleSiblings<T extends RoleComparableJob>(jobs: readonly T[], sourceJob: T): T[] {
  const company = normalizeCompanyName(sourceJob.company)
  const family = roleFamily(sourceJob.title)
  if (!company || !family) return []
  return jobs.filter(other => {
    if (other.id === sourceJob.id || !canSkipRejectedRole(other)) return false
    return roleFamily(other.title) === family && sameCompany(normalizeCompanyName(other.company), company)
  })
}

export function archiveSameCompanyRoleSiblings<T extends RoleComparableJob>(jobs: readonly T[], sourceJobId: string,
  onlyJobId?: string): { jobs: T[]; archivedCount: number } {
  const sourceJob = jobs.find(job => job.id === sourceJobId)
  if (sourceJob?.stage !== 'rejected') return { jobs: [...jobs], archivedCount: 0 }
  const siblings = new Set(findActiveSameCompanyRoleSiblings(jobs, sourceJob)
    .filter(job => onlyJobId === undefined || job.id === onlyJobId).map(job => job.id))
  if (!siblings.size) return { jobs: [...jobs], archivedCount: 0 }
  const tag = `同公司同类岗位已被拒（原岗位：${sourceJob.title}），自动跳过。`
  const next = jobs.map(job => {
    if (!siblings.has(job.id)) return job
    const note = job.note.includes(tag) ? job.note : [job.note.trim(), tag].filter(Boolean).join('\n').slice(0, 1600)
    return { ...job, stage: 'closed' as T['stage'], note }
  })
  return { jobs: next, archivedCount: siblings.size }
}
