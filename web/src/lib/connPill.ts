/**
 * What the pill at the top of every page says while Krewd is away (ui/ConnPill.tsx; the app's data/ConnPill.kt has the
 * same words and test cases: change both). The server says "restarting" just before it stops; a crash or a lost network
 * says nothing, so that is only "Reconnecting".
 */
export interface ConnFacts {
  kind: 'online' | 'connecting' | 'reconnecting' | 'offline' | 'nonetwork'
  /** When the server said it restarts (0: it did not). */
  restartingSince: number
  /** When the connection was lost (0: it is there). */
  downSince: number
}
export interface PillWords { tone: 'wait' | 'lost'; text: string; why: boolean }

/** A restart takes about 15 s; after this it is a slow one. */
const SLOW_MS = 30_000
/** The server did not come back: it was stopped, or it cannot start. */
export const RESTART_LOST_MS = 90_000
/** A drop shorter than this is not worth a word. */
const DROP_MS = 2_000

export function pillWords(f: ConnFacts, now: number): PillWords | null {
  const restart = f.restartingSince ? now - f.restartingSince : -1
  if (restart >= 0 && restart < RESTART_LOST_MS) {
    const s = Math.floor(restart / 1000)
    return { tone: 'wait', text: `${restart < SLOW_MS ? 'Restarting Krewd…' : 'Still restarting…'} ${s} s`, why: false }
  }
  if (!f.downSince || now - f.downSince < DROP_MS) return null
  switch (f.kind) {
    case 'reconnecting': return { tone: 'wait', text: 'Reconnecting…', why: false }
    case 'nonetwork': return { tone: 'lost', text: 'No network', why: false }
    case 'offline': return { tone: 'lost', text: 'Can’t reach Krewd', why: true }
    default: return null
  }
}

/** Whether to say "Krewd is back": after a restart it announced, or when another version answers. */
export const isBack = (restartingSince: number, before: string, now: string) => restartingSince > 0 || (!!before && !!now && before !== now)
