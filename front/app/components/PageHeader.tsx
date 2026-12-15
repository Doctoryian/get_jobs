'use client'

import Link from 'next/link'
import { useSearchParams } from 'next/navigation'
import { Suspense, type ReactNode } from 'react'
import { ArrowLeft } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { isWorkspaceView, workspaceHref, workspaceViews } from '@/app/workspace/navigation'

function ReturnToWorkspace() {
  const from = useSearchParams().get('from')
  const view = isWorkspaceView(from) ? from : 'channels'

  return <Button asChild variant="outline">
    <Link href={workspaceHref(view)} prefetch={false}>
      <ArrowLeft aria-hidden="true" />返回{workspaceViews[view].label}
    </Link>
  </Button>
}

export default function PageHeader({
  icon,
  title,
  subtitle,
  workspaceSection,
  iconClass = '',
  accentBgClass = '',
  actions,
}: {
  icon: ReactNode
  title: string
  subtitle?: ReactNode
  workspaceSection?: string
  iconClass?: string
  accentBgClass?: string
  actions?: ReactNode
}) {
  return (
    <header className="app-page-header">
      <div className="app-page-heading">
        <span className={`app-page-icon ${accentBgClass} ${iconClass}`} aria-hidden="true">{icon}</span>
        <div className="min-w-0">
          <p className="app-page-section">{workspaceSection ?? '渠道与通知'}</p>
          <h1>{title}</h1>
          {subtitle && <p className="app-page-description">{subtitle}</p>}
        </div>
      </div>
      {(!workspaceSection || actions) && <div className="app-page-actions">
        {!workspaceSection && <Suspense fallback={null}><ReturnToWorkspace /></Suspense>}
        {actions}
      </div>}
    </header>
  )
}
