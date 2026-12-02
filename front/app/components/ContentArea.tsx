import type { ReactNode } from 'react'
import LocalAccessGate from './LocalAccessGate'

export default function ContentArea({ children }: { children: ReactNode }) {
  return (
    <main id="main-content" tabIndex={-1} className="app-main">
      <div className="app-frame"><LocalAccessGate>{children}</LocalAccessGate></div>
    </main>
  )
}
