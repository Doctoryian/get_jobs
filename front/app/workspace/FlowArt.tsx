import { useId } from 'react'
import { Check, CloudUpload, MousePointer2, Send, UserRound } from 'lucide-react'

function Star() {
  return <svg className="flow-star" aria-hidden="true" viewBox="0 0 64 64" fill="currentColor">
    <path d="M30 4Q32-1 34 4C38 21 43 26 60 30Q65 32 60 34C43 38 38 43 34 60Q32 65 30 60C26 43 21 38 4 34Q-1 32 4 30C21 26 26 21 30 4Z" />
  </svg>
}

/** Decorative only. The surrounding link or step owns the label and action. */
export function FlowArt({ kind }: { kind: 'file' | 'core' | 'result' | 'scan' | 'saved' }) {
  return <span aria-hidden="true" className={'flow-art art-' + kind}>
    {kind === 'file' ? <>
      <span className="flow-drop"><CloudUpload /></span>
      <span className="flow-file">
        <span className="flow-paper"><i /><i /><i /><b>PDF</b></span>
        <MousePointer2 className="flow-pointer" />
      </span>
    </> : kind === 'core' || kind === 'scan' ? <>
      <span className="flow-orb">
        <span className="orb-core"><Star />{kind === 'core' ? <b>AI</b> : <span className="scan-lines"><i /><i /><i /></span>}</span>
        <span className="orb-orbit" /><span className="orb-orbit" />
      </span>
      <Star />
    </> : <>
      <span className="flow-resume">
        <span className="flow-avatar"><UserRound /></span>
        <i /><i /><i /><i /><i /><i />
        <b>{kind === 'saved' ? <Check /> : <Send />}</b>
      </span>
      <Star />
    </>}
  </span>
}

export function LightTrail() {
  const id = useId()
  return <svg className="flow-trail" aria-hidden="true" viewBox="0 0 1100 300" preserveAspectRatio="none" fill="none">
    <defs>
      <linearGradient id={id}>
        <stop offset="0" stopColor="#b185ff" stopOpacity="0" />
        <stop offset=".22" stopColor="#b18cff" /><stop offset=".39" stopColor="#fff" />
        <stop offset=".59" stopColor="#bf94ff" /><stop offset=".76" stopColor="#fff" />
        <stop offset="1" stopColor="#da9aff" stopOpacity="0" />
      </linearGradient>
    </defs>
    <g stroke={'url(#' + id + ')'}>
      {Array.from({ length: 22 }, (_, i) => {
        const d = `M80 ${135 + i} C285 ${-5 + i * 2}, 380 ${258 - i * 4}, 540 156 S795 ${40 + i * 6}, 1030 ${140 - i}`
        return <path key={d} d={d} strokeWidth={i === 9 ? 2.4 : .85} opacity={i === 9 ? 1 : .32} />
      })}
      <path d="M155 140 C388 47 382 276 565 145 S821 80 928 125" strokeWidth="2" opacity=".9" />
    </g>
    {Array.from({ length: 48 }, (_, i) => {
      const cx = 220 + (i * 197) % 645
      const cy = 62 + (i * 67) % 170
      return <circle key={`${cx}:${cy}`} cx={cx} cy={cy} r={i % 7 === 0 ? 2.7 : 1.25} fill="white" opacity={.38 + i % 4 * .18} />
    })}
  </svg>
}
