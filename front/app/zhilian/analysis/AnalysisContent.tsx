'use client'

import PlatformAnalytics from '@/app/components/analysis/PlatformAnalytics'

export default function AnalysisContent({ showHeader = false }: { showHeader?: boolean }) {
  return <PlatformAnalytics platform="zhilian" showHeader={showHeader} />
}
