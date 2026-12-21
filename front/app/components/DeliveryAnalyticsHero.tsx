import { type LucideIcon } from 'lucide-react'
import { Card } from '@/components/ui/card'
import styles from './analysis/analysis.module.css'

type Metric = { title: string; value: string; hint: string; icon: LucideIcon }

export default function DeliveryAnalyticsHero({ metrics, label }: { metrics: Metric[]; label: string }) {
  return <section className={styles.metrics} aria-label={label}>
    {metrics.map(({ title, value, hint, icon: Icon }, index) =>
      <Card key={title} className={styles.metric + (index === 0 ? ' ' + styles.featured : '')}>
        <div className={styles.metricLabel}>{title}<span><Icon aria-hidden="true" size={17} /></span></div>
        <strong>{value}</strong><small>{hint}</small>
      </Card>)}
  </section>
}
