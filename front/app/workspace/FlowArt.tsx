import { useId } from 'react'
import { Check, CloudUpload, Crown, MousePointer2, Send, UserRound } from 'lucide-react'

function Star({ className = '' }: { className?: string }) {
  return <svg className={'flow-star ' + className} aria-hidden="true" viewBox="0 0 64 64" fill="currentColor">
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
      <Star className="flow-star-mini" />
    </> : kind === 'core' || kind === 'scan' ? <>
      {kind === 'scan' && <>
        <span className="scan-card scan-card-left"><span className="scan-dot" /><i /><i /><i /></span>
        <span className="scan-card scan-card-right"><span className="scan-dot" /><i /><i /><i /></span>
        <span className="scan-pedestal" />
      </>}
      <span className="flow-orb">
        <span className="orb-halo" />
        <span className="orb-core"><Star />{kind === 'core' ? <b>AI</b> : <span className="scan-lines"><i /><i /><i /></span>}</span>
        <span className="orb-orbit orb-orbit-a"><span className="orb-sat" /></span>
        <span className="orb-orbit orb-orbit-b"><span className="orb-sat" /></span>
      </span>
      <Star className="flow-star-a" />
      <Star className="flow-star-b" />
    </> : <>
      <span className="flow-resume-halo" />
      <span className="flow-resume">
        <span className="flow-avatar"><UserRound /></span>
        {kind === 'result' && <span className="flow-crown"><Crown /></span>}
        <i /><i /><i /><i /><i /><i />
        <b>{kind === 'saved' ? <Check /> : <Send />}</b>
      </span>
      <Star className="flow-star-a" />
      <Star className="flow-star-b" />
    </>}
  </span>
}

export function LightTrail() {
  const id = useId()
  const pulseId = id + '-pulse'
  return <svg className="flow-trail" aria-hidden="true" viewBox="0 0 1100 300" preserveAspectRatio="none" fill="none">
    <defs>
      <linearGradient id={id}>
        <stop offset="0" stopColor="#b185ff" stopOpacity="0" />
        <stop offset=".22" stopColor="#b18cff" /><stop offset=".39" stopColor="#fff" />
        <stop offset=".59" stopColor="#bf94ff" /><stop offset=".76" stopColor="#fff" />
        <stop offset="1" stopColor="#da9aff" stopOpacity="0" />
      </linearGradient>
      <linearGradient id={pulseId}>
        <stop offset="0" stopColor="#e5c8ff" stopOpacity="0" />
        <stop offset=".45" stopColor="#ffffff" stopOpacity="1" />
        <stop offset=".75" stopColor="#c996ff" stopOpacity=".95" />
        <stop offset="1" stopColor="#b185ff" stopOpacity="0" />
      </linearGradient>
    </defs>
    <g stroke={'url(#' + id + ')'}>
      {Array.from({ length: 22 }, (_, i) => {
        const d = `M80 ${135 + i} C285 ${-5 + i * 2}, 380 ${258 - i * 4}, 540 156 S795 ${40 + i * 6}, 1030 ${140 - i}`
        return <path key={d} d={d} strokeWidth={i === 9 ? 2.4 : .85} opacity={i === 9 ? .95 : .3} />
      })}
      <path d="M155 140 C388 47 382 276 565 145 S821 80 928 125" strokeWidth="2" opacity=".88" />
    </g>
    <g stroke={'url(#' + pulseId + ')'} strokeLinecap="round">
      <path className="trail-pulse trail-pulse-1" d="M80 144 C285 13, 380 222, 540 156 S795 94, 1030 131" strokeWidth="2.8" />
      <path className="trail-pulse trail-pulse-2" d="M120 150 C340 42, 390 250, 560 148 S810 68, 990 128" strokeWidth="2.1" />
      <path className="trail-pulse trail-pulse-3" d="M95 138 C295 2, 375 245, 545 154 S800 54, 1015 137" strokeWidth="1.6" />
    </g>
    {Array.from({ length: 48 }, (_, i) => {
      const cx = 220 + (i * 197) % 645
      const cy = 62 + (i * 67) % 170
      const bucket = i % 3
      return <circle
        key={`${cx}:${cy}`}
        className={`trail-spark trail-spark-${bucket}`}
        cx={cx}
        cy={cy}
        r={i % 7 === 0 ? 2.7 : 1.3}
        fill="white"
        opacity={.38 + i % 4 * .18}
      />
    })}
  </svg>
}
