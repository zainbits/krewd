/** The small line under each message, the owner's and the agent's: a copy button and when it was sent (the app's MessageFoot.kt). */
import { useSyncExternalStore, type ReactNode } from 'react'
import { Check, Copy } from '@phosphor-icons/react'
import { messageTime } from '../lib/message'
import { cx, IconButton } from './kit'
import { useCopy } from './useCopy'

// One clock for every message on screen: "just now" ends after a minute, "14:32" becomes "Yesterday 14:32" at midnight.
const watching = new Set<() => void>()
let clock = 0
function watch(changed: () => void) {
  if (!watching.size) clock = window.setInterval(() => watching.forEach((f) => f()), 10_000)
  watching.add(changed)
  return () => { watching.delete(changed); if (!watching.size) clearInterval(clock) }
}

const whole = (iso: string) => new Date(iso).toLocaleString('en-GB', { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric', hour: '2-digit', minute: '2-digit' })

/**
 * `text`: what the button copies ("" shows no button). `at`: when it was sent; left out while it is not. `quiet`: a
 * reply still being written; the line keeps its place but shows nothing, so nothing moves when the reply is done.
 */
export function MessageFoot({ text, at, quiet, children }: { text: string; at?: string; quiet?: boolean; children?: ReactNode }) {
  const [copied, copy] = useCopy()
  const time = useSyncExternalStore(watch, () => messageTime(at)) // draws again only when the words change
  if (!text && !time && !children) return null
  return (
    <div className={cx('message-foot', quiet && 'quiet')}>
      {text && <IconButton size="xs" label={copied ? 'Copied' : 'Copy message'} className={cx(copied && 'copied')} onClick={(e) => { e.stopPropagation(); copy(text) }}>{copied ? <Check /> : <Copy />}</IconButton>}
      {/* "Copied" stands in the time's place; both keep their room, so nothing moves. */}
      {(time || copied) && <span className={cx('foot-words', copied && 'copied')}>
        {time && <time dateTime={at} title={whole(at!)}>{time}</time>}
        {text && <span className="foot-said">Copied</span>}
      </span>}
      {children}
    </div>
  )
}
