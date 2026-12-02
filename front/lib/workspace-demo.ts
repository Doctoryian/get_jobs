import { createJob, emptyWorkspace, localDateKey, type Job, type Workspace } from './workspace.ts'

export function exampleWorkspace(now = new Date()): Workspace {
  const stamp = (offset: number) => new Date(now.getTime() - offset * 3_600_000).toISOString()
  const today = localDateKey(now)
  const dateAfter = (days: number) => {
    const date = new Date(now)
    date.setDate(date.getDate() + days)
    return localDateKey(date)
  }
  const role = (id: string, offset: number, input: Parameters<typeof createJob>[0], source: Job['source'], stage: Job['stage'] = 'inbox') => ({
    ...createJob(input, id, stamp(offset), source),
    stage,
  })
  return {
    ...emptyWorkspace(),
    preferences: { roles: '后端、数据', location: '深圳', minimumK: '20', skills: 'Go、SQL、Redis', workplace: 'any' },
    jobs: [
      { ...role('demo-platform', 0, { title: '平台后端工程师', company: '沧屿科技（示例）', salary: '25-38K·14薪', location: '深圳 · 南山', workplace: 'hybrid', experience: '3–5 年', skills: 'Go、SQL、Redis', description: '负责内部研发平台 API 设计与日常维护，重点优化任务调度和故障定位。需要能用 Go 实现服务，熟悉 SQL 与 Redis。' }, 'boss', 'saved'), followUp: today, resumeId: 'demo-resume', prep: ['confirmed'] },
      role('demo-data', 2, { title: '数据产品工程师', company: '鹿野数据（示例）', salary: '22-30K', location: '深圳 · 福田', workplace: 'onsite', experience: '1–3 年', skills: 'Python、SQL、ETL', description: '梳理数据接入和报表口径，维护 ETL，协助运营定位库存与订单问题。' }, 'liepin'),
      { ...role('demo-devops', 3, { title: '后端 / 基础设施工程师', company: '远鲸云（示例）', salary: '24-36K', location: '广州 · 天河', workplace: 'remote', skills: 'Go、Docker、Prometheus', description: '改进服务可观测性，维护发布流程，参与故障复盘。' }, 'zhilian', 'interview'), appliedOn: dateAfter(-4), followUp: dateAfter(2), note: '准备一次故障定位的复盘案例。' },
      role('demo-flow', 5, { title: '业务系统开发工程师', company: '木禾互联（示例）', salary: '面议', location: '深圳 · 宝安', experience: '经验不限', description: '开发内部业务工具，与实施团队一起交付试点，办公方式和薪资待确认。' }, 'manual'),
      { ...role('demo-erp', 6, { title: 'ERP 系统实施顾问', company: '折光软件（示例）', salary: '15-22K·13薪', location: '深圳 · 龙华', workplace: 'onsite', skills: 'ERP、需求分析、SQL' }, '51job', 'applied'), appliedOn: dateAfter(-5), followUp: dateAfter(-1) },
    ],
    resumes: [
      { id: 'demo-resume', name: '平台研发版（示例）', target: '平台后端工程师', skills: 'Go、SQL、Redis', summary: '参与过内部业务系统开发，负责需求梳理、接口实现与本地测试。', evidence: '在一个内部订单项目中，梳理数据校验规则，补齐了录入失败时的提示与回归用例。' },
    ],
  }
}
