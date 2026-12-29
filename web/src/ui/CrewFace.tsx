/**
 * A crew member (the app's CrewFace.kt): a soft body and two capsule eyes that act out what the agent is doing.
 * Drawn in a 100-unit SVG box; the motion is CSS (styles.css, .face-*), with a random offset per face so a row of
 * faces never blinks in step. Animations stop for people who ask for reduced motion.
 */
import { useMemo } from 'react'
import type { EngineInfo, Session } from '../lib/models'
import type { LiveInfo } from '../lib/store'

export type FaceState = 'idle' | 'thinking' | 'reading' | 'writing' | 'needs' | 'done' | 'error' | 'asleep'
export const FACE_LABEL: Record<FaceState, string> = {
  idle: 'Idle', thinking: 'Thinking', reading: 'Reading', writing: 'Writing', needs: 'Needs you', done: 'Done', error: 'Error', asleep: 'Asleep',
}
type Body = 'round' | 'square' | 'egg'
export interface Look { body: Body; color: string }

const EXTRA = ['#a8c8ff', '#f2d27a', '#f5b0c8', '#9ee0e8']
const BODIES: Body[] = ['round', 'square', 'egg']

/** From the agent's name for the agents we know, otherwise in turn from a palette. */
export function lookFor(engineId: string | null | undefined, engines: EngineInfo[]): Look {
  const e = engines.find((x) => x.id === engineId)
  const name = [engineId, e?.name, e?.agent?.name, e?.agent?.title].filter(Boolean).join(' ').toLowerCase()
  if (name.includes('claude')) return { body: 'round', color: '#ffb4a1' }
  if (name.includes('codex') || name.includes('openai')) return { body: 'square', color: '#8fd9c0' }
  const i = Math.max(0, engines.findIndex((x) => x.id === engineId))
  return { body: BODIES[i % 3], color: EXTRA[i % EXTRA.length] }
}

export function faceOf(s: Session, live?: LiveInfo): FaceState {
  if (s.actions?.length || (s.pending_approvals ?? 0) > 0 || s.status === 'waiting') return 'needs'
  if (s.status === 'running') return live?.kind === 'read' ? 'reading' : live?.kind === 'write' ? 'writing' : live?.kind === 'needs' ? 'needs' : 'thinking'
  if (s.status === 'error') return 'error'
  return 'done'
}

/** An agent's face across its chats: needs you beats working, working beats idle. */
export function faceOfEngine(engineId: string, sessions: Session[], live: Record<string, LiveInfo>): FaceState {
  const mine = sessions.filter((s) => s.engine === engineId && !s.archived)
  if (mine.some((s) => s.actions?.length || (s.pending_approvals ?? 0) > 0 || s.status === 'waiting')) return 'needs'
  const run = mine.find((s) => s.status === 'running')
  return run ? faceOf(run, live[run.id]) : 'idle'
}

const EYES: Record<Body, { l: number; r: number; y: number }> = {
  round: { l: 36, r: 64, y: 50 }, square: { l: 36, r: 64, y: 51 }, egg: { l: 37, r: 63, y: 48 },
}

function BodyShape({ look }: { look: Look }) {
  if (look.body === 'round') return <circle cx={50} cy={53} r={45} fill={look.color} />
  if (look.body === 'square') return <rect x={6} y={9} width={88} height={84} rx={31} fill={look.color} />
  return <path d="M50 3C77 3 93 31 93 59C93 83 75 98 50 98C25 98 7 83 7 59C7 31 23 3 50 3Z" fill={look.color} />
}

export function CrewFace({ look, state, size, label, animate = true }: { look: Look; state: FaceState; size: number; label?: string; animate?: boolean }) {
  const seed = useMemo(() => Math.random(), [])
  const e = EYES[look.body]
  const ink = '#16181d'
  const small = size < 28
  const style = { '--seed': seed.toFixed(3) } as React.CSSProperties
  const eyes = () => {
    if (state === 'done')
      return [e.l, e.r].map((x) => <path key={x} d={`M${x - 7} ${e.y + 3}Q${x} ${e.y - 7} ${x + 7} ${e.y + 3}`} stroke={ink} strokeWidth={5} strokeLinecap="round" fill="none" />)
    if (state === 'asleep') return [e.l, e.r].map((x) => <rect key={x} x={x - 7} y={e.y} width={14} height={4.5} rx={2.25} fill={ink} />)
    if (state === 'error')
      return [e.l, e.r].map((x) => (
        <g key={x} stroke={ink} strokeWidth={4.8} strokeLinecap="round">
          <line x1={x - 6} y1={e.y - 6} x2={x + 6} y2={e.y + 6} />
          <line x1={x + 6} y1={e.y - 6} x2={x - 6} y2={e.y + 6} />
        </g>
      ))
    const h = state === 'thinking' ? 12.4 : 20
    return [e.l, e.r].map((x) => <rect key={x} className="face-eye" x={x - 5.5} y={e.y - h / 2} width={11} height={h} rx={5.5} fill={ink} />)
  }
  return (
    <svg
      className={`face face-${state}${animate ? ' face-on' : ''}`}
      style={style}
      width={size}
      height={size}
      viewBox="0 0 100 100"
      role="img"
      aria-label={label ?? FACE_LABEL[state]}
      overflow="visible"
    >
      <g className="face-whole">
        <g className="face-breathe">
          <BodyShape look={look} />
          <g className="face-look">
            <g className="face-eyes">{eyes()}</g>
          </g>
        </g>
      </g>
      {!small && state === 'thinking' && (
        <g className="face-dots" fill={look.color}>
          <circle cx={80} cy={16} r={3.6} />
          <circle cx={90} cy={7} r={2.6} />
        </g>
      )}
      {!small && state === 'asleep' && <path className="face-z" d="M76 6H86L76 16H86" stroke={look.color} strokeWidth={3} fill="none" strokeLinecap="round" strokeLinejoin="round" />}
    </svg>
  )
}
