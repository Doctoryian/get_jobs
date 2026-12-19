'use client'

import Link from 'next/link'
import { useEffect, useRef, type ReactNode } from 'react'

/** 在新标签页配置，回来时只重读服务开关，不重载用户正在填写的岗位或企业档案。 */
export default function ServiceSettingsLink({ section, onReturn, className, children }: {
  section: 'jev' | 'registry'
  onReturn: () => void
  className: string
  children: ReactNode
}) {
  const pending = useRef(false)
  useEffect(() => {
    function refresh() {
      if (document.hidden || !pending.current) return
      pending.current = false
      onReturn()
    }
    window.addEventListener('focus', refresh)
    document.addEventListener('visibilitychange', refresh)
    return () => {
      window.removeEventListener('focus', refresh)
      document.removeEventListener('visibilitychange', refresh)
    }
  }, [onReturn])

  return <Link href={'/ai-config?section=' + section} prefetch={false} target="_blank" rel="noopener noreferrer"
    className={className} onClick={() => { pending.current = true }}>
    {children}
  </Link>
}
