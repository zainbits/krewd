/**
 * What chats wait for (the app's Waits.kt): a job that runs for long, a file, a time. Krewd wakes the chat when it is
 * over. On Home as cards, and over the composer in the chat itself; both can wake it now or call the wait off. A wait
 * the agent keeps itself is only shown: Krewd has no hand in it.
 */
import { BellSimpleRinging, Hourglass, Warning, X } from '@phosphor-icons/react'
import type { Wait } from '../lib/models'
import { store, useStore } from '../lib/store'
import { waitNote, waitTime, waitTitle } from '../lib/waits'
import { useNow } from './Home'
import { navigate } from './nav'
import { Button } from './kit'

function Actions({ wait }: { wait: Wait }) {
  const online = useStore((s) => s.connection.kind === 'online')
  if (wait.own || wait.waking) return null
  const failed = wait.status === 'failed'
  const cancel = async () => {
    if (await store.request('Cancelling the wait', 'DELETE', `/api/waits/${wait.id}`) && !failed) store.toast('Krewd no longer waits for it. The job itself goes on.')
  }
  return (
    <div className="actions" onClick={(e) => e.stopPropagation()}>
      <Button variant="text" size="s" icon={<X />} disabled={!online} onClick={() => void cancel()}>{failed ? 'Dismiss' : 'Cancel'}</Button>
      {failed && (!wait.recovery || wait.recovery === 'quota') &&
        <Button variant="text" size="s" disabled={!online} onClick={() => void store.request('Scheduling retry', 'POST', `/api/waits/${wait.id}/reset`)}>Wake at reset</Button>}
      <Button size="s" icon={<BellSimpleRinging />} disabled={!online} onClick={() => void store.request('Waking the chat', 'POST', `/api/waits/${wait.id}/wake`)}>Wake now</Button>
    </div>
  )
}

function Words({ wait, chat }: { wait: Wait; chat?: string }) {
  const now = useNow(30_000)
  const note = waitNote(wait)
  return (
    <div className="grow col min0">
      <div className="wait-what two-lines">{waitTitle(wait)}</div>
      <div className="small muted">{waitTime(wait, now)}</div>
      {chat && <div className="small muted ellipsis">{chat}</div>}
      {note && <div className={`small ${wait.status === 'failed' ? 'needs-ink' : 'muted'}`}>{note}</div>}
    </div>
  )
}

const icon = (w: Wait) => (w.status === 'failed' ? <Warning className="wait-icon needs-ink" /> : <Hourglass className="wait-icon" />)

/** On Home: a click opens the chat. */
export function WaitCard({ wait, open }: { wait: Wait; open: boolean }) {
  const title = useStore((s) => s.sessions.find((x) => x.id === wait.session_id)?.title) ?? wait.title ?? 'Untitled'
  const go = () => navigate(`/chat/${wait.session_id}`)
  return (
    <div className={`card wait-card${open ? ' open' : ''}`} role="button" tabIndex={0} onClick={go}
      onKeyDown={(e) => { if (e.key === 'Enter' && e.target === e.currentTarget) go() }}>
      <div className="wait-head">{icon(wait)}<Words wait={wait} chat={title} /></div>
      <Actions wait={wait} />
    </div>
  )
}

/** Over the composer of the chat that waits. */
export function ChatWaits({ chatId }: { chatId: string }) {
  const all = useStore((s) => s.waits)
  const waits = all.filter((w) => w.session_id === chatId)
  if (!waits.length) return null
  return (
    <div className="chat-waits">
      {waits.map((w) => <div key={w.id} className="chat-wait">{icon(w)}<Words wait={w} /><Actions wait={w} /></div>)}
    </div>
  )
}
