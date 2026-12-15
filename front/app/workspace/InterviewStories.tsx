'use client'

import { useState, type FormEvent } from 'react'
import { Button } from '@/components/ui/button'
import {
  interviewStories, setInterviewStory, storyText, STORY_FIELDS, STORY_LIMITS, type InterviewRound, type InterviewStory,
} from '@/lib/workspace'
import { AreaField, CopyButton, errorText, Message, TextField, type Desk } from './ui'

const keys = Object.keys(STORY_FIELDS) as (keyof InterviewStory)[]

export function StoryEditor({ desk, jobId, round }: { desk: Desk; jobId: string; round: InterviewRound }) {
  const [edit, setEdit] = useState<{ original?: InterviewStory }>()
  const [removing, setRemoving] = useState<InterviewStory>()
  const [error, setError] = useState('')

  function commit(next: InterviewStory | null, original?: InterviewStory) {
    try {
      desk.change(data => setInterviewStory(data, jobId, round.id, next, original))
      setEdit(undefined)
      setRemoving(undefined)
      setError('')
      desk.notify(next ? '已保存复盘故事，可在求职进度按关键词查找。' : '已移除这条故事，保留面试记录。')
    } catch (cause) { setError(errorText(cause)) }
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    const story = Object.fromEntries(keys.map(key => [key, String(form.get(key) ?? '').trim()])) as InterviewStory
    commit(story, edit?.original)
  }

  if (edit) return <form className="ws-stack" aria-label="编辑面试故事" onSubmit={submit}>
    <p className="ws-muted">只记录你本人做过的事，去掉客户和同事的敏感信息。选择保存才会写入本浏览器及之后导出的工作台备份，不传给 AI 或写入简历。</p>
    {keys.map(key => <AreaField label={STORY_FIELDS[key]} key={key} name={key} rows={key === 'action' ? 3 : 2}
      defaultValue={edit.original?.[key] ?? ''} maxLength={STORY_LIMITS[key]} required={key !== 'learning'}
      tip={key === 'learning' ? '选填' : undefined} />)}
    {error && <Message error>{error}</Message>}
    <div className="ws-actions">
      <Button type="submit" size="sm">保存这条故事</Button>
      <Button type="button" size="sm" variant="outline" onClick={() => { setEdit(undefined); setError('') }}>放弃草稿</Button>
    </div>
  </form>

  return <div className="ws-stack">
    {round.story && <details className="ws-disclosure">
      <summary>已保存故事 · {round.story.question}</summary>
      <p className="ws-pre ws-break">{storyText(round.story)}</p>
    </details>}
    {error && <Message error>{error}</Message>}
    {removing ? <div className="ws-actions">
      <span>只移除这条复盘故事？</span>
      <Button size="sm" variant="destructive" type="button" onClick={() => commit(null, removing)}>确认移除故事</Button>
      <Button size="sm" variant="outline" type="button" onClick={() => { setRemoving(undefined); setError('') }}>保留故事</Button>
    </div> : <div className="ws-actions">
      <Button type="button" variant="outline" size="sm" onClick={() => setEdit({ original: round.story })}>
        {round.story ? '编辑复盘故事' : '记录复盘故事'}
      </Button>
      {round.story && <Button type="button" variant="ghost" size="sm" onClick={() => setRemoving(round.story)}>移除故事</Button>}
    </div>}
  </div>
}

export function StoryLibrary({ desk, open }: { desk: Desk; open: (id: string) => void }) {
  const [query, setQuery] = useState('')
  const [limit, setLimit] = useState(5)
  const matches = interviewStories(desk.data.jobs, query)
  if (!query && !matches.length) return null
  return <details className="ws-panel ws-disclosure">
    <summary>面试故事库 · 准备下一场面试</summary>
    <div className="ws-stack pt-3">
      <TextField label="搜索面试故事" type="search" value={query} maxLength={100} placeholder="问题、行动、岗位或公司"
        onChange={event => { setQuery(event.target.value); setLimit(5) }} />
      <p className="ws-muted" role="status">{matches.length} 条匹配 · 包括仍保留的历史岗位。复制只包含本人填写的故事内容。</p>
      <ul className="ws-stack" aria-label="可复用的面试故事">
        {matches.slice(0, limit).map(({ job, round, text }) => <li className="ws-job ws-stack min-w-0" key={job.id + '/' + round.id}>
          <button type="button" className="ws-title-button ws-break" onClick={() => open(job.id)}>
            {job.company} · {job.title} · {round.label} · {round.date}
          </button>
          <p className="ws-pre ws-break">{text}</p>
          <CopyButton text={text} label="复制故事" notify={desk.notify} />
        </li>)}
      </ul>
      {matches.length > limit && <Button type="button" variant="outline" onClick={() => setLimit(n => n + 5)}>更多面试故事</Button>}
    </div>
  </details>
}
