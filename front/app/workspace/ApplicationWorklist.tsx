'use client'

import { useImperativeHandle, useRef, useState, type Ref } from 'react'
import { ListChecks } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { nextApplicationWorklistGroup, type ApplicationWorklistEntry, type ApplicationWorklistGroups, type ApplicationWorklistState } from '@/lib/application-worklist'
import { ACTION_CHANNELS, SOURCES } from '@/lib/workspace'

const labels = {
  ready: '待本人投递',
  prepare: '待准备',
  verify: '先核实',
  confirmed: '本人确认已投',
} satisfies Record<ApplicationWorklistState, string>
const groups = Object.keys(labels) as ApplicationWorklistState[]
const PAGE_SIZE = 8

function reason(entry: ApplicationWorklistEntry) {
  switch (entry.state) {
    case 'ready': return `材料已核对：${entry.resumeName}。确认没重复后，自行到原渠道操作。`
    case 'confirmed': return `本人登记：${entry.record.day} · ${ACTION_CHANNELS[entry.record.channel]}`
    case 'prepare':
      if (entry.reason === 'resume') return '先选用一份简历，再核对要提交的材料。'
      if (entry.reason === 'channel') return '材料已核对。原渠道链接尚未填写，可补录链接或自行找到原渠道。'
      return `还有 ${entry.remaining} 项准备未核对。`
    case 'verify':
      return {
        review: '有待核实的投递结果。先查原渠道，不要重复发送。',
        imported: '历史来源标记曾投递，不等于本人确认。',
        progress: '本机进度已有投递记录，尚没有本人确认留痕。',
        similar: '其他来源有同名岗位的投递线索，并不代表本岗位已投。',
        date: '本机有日期晚于今天的投递记录，请先核对原记录。',
      }[entry.reason]
  }
}

export type WorklistNavigation = { showAndFocus: (state: ApplicationWorklistState) => void }

export function ApplicationWorklist({ board, demo, open, navigation }: {
  board: ApplicationWorklistGroups; demo: boolean; open: (id: string) => void; navigation: Ref<WorklistNavigation>
}) {
  const [picked, setPicked] = useState<ApplicationWorklistState>()
  const [limit, setLimit] = useState(PAGE_SIZE)
  const heading = useRef<HTMLHeadingElement>(null)
  useImperativeHandle(navigation, () => ({
    showAndFocus(state) {
      setPicked(state)
      setLimit(PAGE_SIZE)
      heading.current?.focus()
    },
  }), [])
  const first = nextApplicationWorklistGroup(board) ?? (board.confirmed.length ? 'confirmed' : undefined)
  if (!first) return null
  const active = picked ?? first
  const items = board[active]
  const title = demo ? '示例投递待办' : '投递待办'

  return <section className="ws-panel ws-stack" id="today-application-worklist" aria-label={title}>
    <div className="ws-heading">
      <div><h2 ref={heading} tabIndex={-1}><ListChecks size={19} aria-hidden="true" />{title}</h2>
        <p>用于投递前准备、核实与留痕登记（非跟进清单）。已投只看本人登记，工作台不会代发。</p></div>
    </div>
    <fieldset className="ws-actions min-w-0 border-0 p-0" aria-label="筛选投递待办">
      {groups.map(key => <Button type="button" size="sm" key={key} aria-pressed={key === active}
        variant={key === active ? 'default' : 'outline'} onClick={() => { setPicked(key); setLimit(PAGE_SIZE) }}>
        {labels[key]} · {board[key].length}
      </Button>)}
    </fieldset>
    {items.length > 0 ? <ul className="ws-lines" aria-label={labels[active]}>
      {items.slice(0, limit).map(entry => {
        const { job } = entry
        return <li key={job.id}>
          <div className="ws-row-main ws-break">
            <strong>{job.title} · {job.company}</strong>
            <p className="ws-muted">{[SOURCES[job.source], job.location].filter(Boolean).join(' · ')}</p>
            <p className="ws-muted">{reason(entry)}</p>
          </div>
          <Button type="button" size="sm" variant="outline" aria-label={`查看岗位：${job.title} · ${job.company} · ${SOURCES[job.source]}`}
            onClick={() => open(job.id)}>查看岗位</Button>
        </li>
      })}
    </ul> : <p className="ws-muted" role="status">「{labels[active]}」暂无岗位。</p>}
    {items.length > limit && <div><Button type="button" size="sm" variant="outline" onClick={() => setLimit(value => value + PAGE_SIZE)}>
      显示更多岗位
    </Button></div>}
  </section>
}
