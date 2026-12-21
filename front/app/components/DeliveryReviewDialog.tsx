'use client'

import { Button } from '@/components/ui/button'
import { API_BASE } from '@/lib/api'
import { candidateLink, jdLabel, type CandidateItem } from '@/lib/candidate-pool'
import { SOURCES } from '@/lib/workspace'
import { actionPreview } from '@/lib/delivery-status'
import { Dialog } from '../workspace/ui'

export default function DeliveryReviewDialog({ items, disabled, onCancel, onConfirm }: {
  items: CandidateItem[]
  disabled: boolean
  onCancel: () => void
  onConfirm: () => void
}) {
  return (
    <Dialog title="核对定向操作" onClose={onCancel}
      subtitle={`共 ${items.length} 个岗位。评分参考简历不等于实际发送的附件，点击也不代表平台已收件。`}>
      <p className="mb-3 rounded-xl bg-primary/[.07] px-3 py-2 text-sm font-medium text-primary">
        {actionPreview(items.map(item => item.platform))} · 最多占用 {items.length} 次共享额度
      </p>
      <ol className="space-y-3 text-sm">
        {items.map(item => {
          const review = item.deliveryReview
          return (
            <li key={item.id} className="space-y-2 rounded-xl border p-3 [overflow-wrap:anywhere]">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <strong>{item.companyName} · {item.jobName}</strong>
                <a className="text-xs text-primary underline" href={candidateLink(item)} target="_blank" rel="noopener noreferrer">
                  {SOURCES[item.platform]} · 核对原岗
                </a>
              </div>
              <p className="text-xs text-muted-foreground">
                {[item.location, item.salary, `${item.score} 分`].filter(Boolean).join(' · ')} · 评分参考：{item.resumeLabel || '未记录版本'}
              </p>
              <details className="text-xs text-muted-foreground">
                <summary className="cursor-pointer">查看岗位依据 · {jdLabel(item)}</summary>
                {item.resumeVersionId && <p className="mt-2">评分版本：{item.resumeVersionId}</p>}
                <p className="mt-2 whitespace-pre-wrap">{item.jdSummary || '未保留岗位正文，请核对原岗。'}</p>
              </details>
              {item.platform === 'boss' ? (
                <div className="space-y-1.5 rounded-lg bg-muted/60 p-3 text-sm">
                  <p className="whitespace-pre-wrap"><strong>首次沟通：</strong>{review?.message}</p>
                  <p className="whitespace-pre-wrap"><strong>已沟通过：</strong>{review?.repeatMessage || '跳过，不再发送'}</p>
                  {review?.imageName ? (
                    <p>按当前设置尝试附图：
                      <a className="text-primary underline" href={`${API_BASE}/api/match/candidates/${item.id}/review-image?revision=${review.revision}`}
                        target="_blank" rel="noopener noreferrer">查看 {review.imageName}（{review.imageSize} 字节）</a>
                      。若节奏限制发图则只发送文字。
                    </p>
                  ) : <p>不发送图片</p>}
                </div>
              ) : (
                <p className="rounded-lg bg-muted/60 p-3">
                  仅点击原站的「{item.platform === 'liepin' ? '发起沟通' : '申请职位'}」。不发送本机简历或开场白，原站使用的材料请在平台核实。
                </p>
              )}
            </li>
          )
        })}
      </ol>
      {disabled && <p role="status" className="mt-3 text-sm">正在更新或所选内容已变化，请返回列表核对后再启动。</p>}
      <div className="mt-4 flex flex-wrap justify-end gap-2">
        <Button type="button" variant="outline" onClick={onCancel}>返回列表</Button>
        <Button type="button" disabled={disabled} onClick={onConfirm}>确认启动（{items.length}）</Button>
      </div>
    </Dialog>
  )
}
