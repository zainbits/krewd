/** What needs the owner, as cards (the app's NeedsCards.kt and TasksScreen.kt): approvals, Needs you items, proposals, sign-ins. */
import { useState } from 'react'
import { Alarm, ArrowSquareOut, Check, Clock, Key, X } from '@phosphor-icons/react'
import type { Approval, EngineInfo, NeedItem, Proposal, SecretAsk, Session } from '../lib/models'
import { approvalAllows } from '../lib/models'
import { store } from '../lib/store'
import { dueText, shortAge, shortTime } from '../lib/format'
import { CrewFace, lookFor } from './CrewFace'
import { navigate } from './nav'
import { Button, Menu, MenuItem, Popover } from './kit'

export function ApprovalCard({ approval, session, engines, compact }: { approval: Approval; session?: Session; engines: EngineInfo[]; compact?: boolean }) {
  const engine = engines.find((e) => e.id === session?.engine)
  const title = approval.tool?.title ?? 'Tool'
  const input = approval.tool?.input
  const options = [...approval.options].sort((a, b) => Number(approvalAllows(a)) - Number(approvalAllows(b)))
  const pending = approval.status === 'pending'
  return (
    <div className={`card needs-card${compact ? ' compact' : ''}`} onClick={() => !compact && navigate(`/chat/${approval.session_id}`)}>
      {!compact && (
        <div className="card-head">
          <CrewFace look={lookFor(session?.engine, engines)} state="needs" size={22} />
          <span className="ellipsis grow">{[engine?.name ?? session?.engine ?? 'Agent', session?.title].filter(Boolean).join(' · ')}</span>
          {session && <span className="muted small">{shortAge(session.updated_at)}</span>}
        </div>
      )}
      <div className="approval-body">
        <div className="body-l">{title}</div>
        {input && input !== title && <pre className="approval-input">{input}</pre>}
      </div>
      {pending ? (
        <div className="actions" onClick={(e) => e.stopPropagation()}>
          {options.map((o) => (
            <Button key={o.optionId} variant={approvalAllows(o) ? 'needs' : 'tonal'} onClick={() => store.decide(approval, o.optionId)}>{o.name}</Button>
          ))}
        </div>
      ) : (
        <div className="muted small">{approval.status === 'cancelled' ? 'Cancelled' : `Answered${approval.decided_by ? ` (${approval.decided_by})` : ''}`}</div>
      )}
    </div>
  )
}

const SNOOZES: [string, () => Date][] = [
  ['15 minutes', () => new Date(Date.now() + 15 * 60_000)],
  ['1 hour', () => new Date(Date.now() + 60 * 60_000)],
  ['3 hours', () => new Date(Date.now() + 3 * 60 * 60_000)],
  ['Tomorrow 9:00', () => { const d = new Date(); d.setDate(d.getDate() + 1); d.setHours(9, 0, 0, 0); return d }],
]

export function NeedCard({ item, now, snoozed }: { item: NeedItem; now: number; snoozed?: boolean }) {
  const [menu, setMenu] = useState(false)
  const open = () => {
    if (item.link?.startsWith('krewd://chat/')) navigate(`/chat/${item.link.slice('krewd://chat/'.length)}`)
    else if (item.link) window.open(item.link, '_blank', 'noopener,noreferrer')
    else if (item.session_id) navigate(`/chat/${item.session_id}`)
  }
  const due = item.due_at ? dueText(item.due_at, now) : ''
  const late = item.due_at ? Date.parse(item.due_at) < now : false
  return (
    <div className={`card need-card level-${item.level}${snoozed ? ' snoozed' : ''}`} onClick={open}>
      <div className="card-head">
        <Alarm weight="fill" className="need-icon" />
        <span className="ellipsis grow">{item.source || (item.created_by === 'krewd' ? 'Krewd' : 'Agent')}</span>
        {snoozed && item.snoozed_until ? <span className="muted small">until {shortTime(item.snoozed_until)}</span>
          : due && <span className={`small ${late ? 'late' : 'muted'}`}>{due}</span>}
      </div>
      <div className="body-l need-title">{item.title}</div>
      <div className="actions" onClick={(e) => e.stopPropagation()}>
        {(item.link || item.session_id) && <Button variant="text" onClick={open}><ArrowSquareOut /> Open</Button>}
        <span className="grow" />
        {snoozed ? <Button onClick={() => store.needAction(item, 'open')}>Wake</Button> : (
          <Popover open={menu} onClose={() => setMenu(false)} placement="down-end" trigger={<Button icon={<Clock />} onClick={() => setMenu(!menu)}>Snooze</Button>}>
            <Menu label="Snooze until">
              {SNOOZES.map(([label, at]) => <MenuItem key={label} onClick={() => { setMenu(false); store.needAction(item, 'snooze', at().toISOString()) }}>{label}</MenuItem>)}
            </Menu>
          </Popover>
        )}
        <Button title="Dismiss" onClick={() => store.needAction(item, 'dismissed')}><X /> Dismiss</Button>
        <Button variant="needs" onClick={() => store.needAction(item, 'done')}><Check weight="bold" /> Done</Button>
      </div>
    </div>
  )
}

export function ProposalCard({ proposal, engines, sessions, onReview }: { proposal: Proposal; engines: EngineInfo[]; sessions: Session[]; onReview: () => void }) {
  const from = sessions.find((s) => s.id === proposal.session_id)
  const what = proposal.kind === 'prompt' ? `a message to ${proposal.target_title ?? 'another chat'}` : proposal.returns ? 'a sub-agent' : 'a side session'
  return (
    <div className="card proposal-card" onClick={onReview}>
      <div className="card-head">
        <CrewFace look={lookFor(from?.engine, engines)} state="needs" size={22} />
        <span className="ellipsis grow">{from?.title ?? proposal.session_title ?? 'A chat'} proposes {what}</span>
      </div>
      <div className="body-l">{proposal.title || proposal.text.split('\n')[0]}</div>
      <div className="muted clamp-3">{proposal.text}</div>
      <div className="actions" onClick={(e) => e.stopPropagation()}>
        <span className="grow" />
        <Button onClick={() => store.dismissProposal(proposal)}>Dismiss</Button>
        <Button variant="needs" onClick={onReview}>Review</Button>
      </div>
    </div>
  )
}

export function SecretCard({ ask, session, engines }: { ask: SecretAsk; session?: Session; engines: EngineInfo[] }) {
  return (
    <div className="card secret-card" onClick={() => navigate(`/chat/${ask.session_id}`)}>
      <div className="card-head">
        <Key weight="fill" className="need-icon" />
        <span className="ellipsis grow">{engines.find((e) => e.id === session?.engine)?.name ?? 'Agent'} asks you to sign in</span>
      </div>
      <div className="body-l">{ask.site ?? 'A site'}</div>
      {ask.reason && <div className="muted">{ask.reason}</div>}
      <div className="muted small">Fill it on your phone for now: filling sign-ins from the browser (with Touch ID) comes in the next version.</div>
      <div className="actions" onClick={(e) => e.stopPropagation()}>
        <span className="grow" />
        <Button onClick={() => store.cancelSecret(ask)}>Decline</Button>
      </div>
    </div>
  )
}
