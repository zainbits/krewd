/** What needs the owner, as cards (the app's NeedsCards.kt and TasksScreen.kt): approvals, Needs you items, proposals, sign-ins, questions. */
import { useEffect, useRef, useState, type KeyboardEvent } from 'react'
import { Alarm, ArrowSquareOut, ChatCircleDots, Check, Clock, DeviceMobile, Key, MapPin, PaperPlaneRight, X } from '@phosphor-icons/react'
import type { Approval, Ask, EngineInfo, NeedItem, Proposal, SecretAsk, Session, SharedLocation } from '../lib/models'
import { approvalAllows } from '../lib/models'
import { DiffBlock } from './Diff'
import { presenceName } from '../lib/device'
import { store } from '../lib/store'
import { dueText, shortAge, shortTime } from '../lib/format'
import { CrewFace, lookFor } from './CrewFace'
import { navigate } from './nav'
import { Button, Dialog, Menu, MenuItem, Popover } from './kit'

export function ApprovalCard({ approval, session, engines, compact }: { approval: Approval; session?: Session; engines: EngineInfo[]; compact?: boolean }) {
  const engine = engines.find((e) => e.id === session?.engine)
  const title = approval.tool?.title ?? 'Tool'
  const input = approval.tool?.input
  const options = [...approval.options].sort((a, b) => Number(approvalAllows(a)) - Number(approvalAllows(b)))
  const pending = approval.status === 'pending'
  return (
    <div className={`card needs-card${compact ? ' compact' : ''}`} data-chat={compact ? undefined : approval.session_id} onClick={() => !compact && navigate(`/chat/${approval.session_id}`)}>
      {!compact && (
        <div className="card-head">
          <CrewFace look={lookFor(session?.engine, engines)} state="needs" size={22} />
          <span className="ellipsis grow">{[engine?.name ?? session?.engine ?? 'Agent', session?.title].filter(Boolean).join(' · ')}</span>
          {session && <span className="muted small">{shortAge(session.updated_at)}</span>}
        </div>
      )}
      <div className="approval-body">
        <div className="body-l">{title}</div>
        {/* An edit shows what it would change; its raw input would only repeat that as JSON. */}
        {approval.tool?.diffs?.length
          ? <div className="col" style={{ gap: 6 }} onClick={(e) => e.stopPropagation()}>{approval.tool.diffs.map((d, i) => <DiffBlock key={`${i}-${d.path}`} diff={d} head />)}</div>
          : input && input !== title && <pre className="approval-input">{input}</pre>}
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
  const [filling, setFilling] = useState(false)
  return (
    <div className="card secret-card" onClick={() => navigate(`/chat/${ask.session_id}`)}>
      <div className="card-head">
        <Key weight="fill" className="need-icon" />
        <span className="ellipsis grow">{engines.find((e) => e.id === session?.engine)?.name ?? 'Agent'} {ask.sudo ? 'asks to run an admin command' : ask.command ? 'asks for a secret for a command' : 'asks you to sign in'}</span>
      </div>
      {ask.command ? <pre className="approval-input">{ask.sudo ? `sudo ${ask.command}` : ask.command}</pre> : <div className="body-l">{ask.site ?? 'A site'}</div>}
      {ask.reason && <div className="muted">{ask.reason}</div>}
      <SudoWarnings ask={ask} />
      <div className="actions" onClick={(e) => e.stopPropagation()}>
        <span className="grow" />
        <Button onClick={() => store.cancelSecret(ask)}>Decline</Button>
        <Button variant="needs" icon={<Key />} onClick={() => setFilling(true)}>{ask.sudo ? 'Review' : 'Fill in'}</Button>
        {/* Inside the actions, so clicks in the dialog do not reach the card (React events bubble through portals). */}
        {filling && <SecretDialog ask={ask} onClose={() => setFilling(false)} />}
      </div>
    </div>
  )
}

/** What to read twice before approving an admin command. Only a warning: the owner decides. */
function SudoWarnings({ ask }: { ask: SecretAsk }) {
  if (!ask.warnings?.length) return null
  return <>{ask.warnings.map((w) => <div key={w} className="notice error">⚠ {w}</div>)}</>
}

const FIELD_TYPES: Record<string, { type: string; autoComplete: string; inputMode?: 'numeric' | 'email' }> = {
  username: { type: 'text', autoComplete: 'off' },
  email: { type: 'email', autoComplete: 'off', inputMode: 'email' },
  password: { type: 'password', autoComplete: 'new-password' },
  otp: { type: 'text', autoComplete: 'one-time-code', inputMode: 'numeric' },
  text: { type: 'text', autoComplete: 'off' },
}

/**
 * A sign-in request, filled from this browser (the app's SecretSheet.kt): the fields the agent asked for, then Send
 * asks for Touch ID (Face ID, a fingerprint) and Krewd types the values into the page and submits it. The agent only hears whether it worked;
 * the values live in this dialog until it closes and are never saved.
 */
function SecretDialog({ ask, onClose }: { ask: SecretAsk; onClose: () => void }) {
  const fields = ask.fields?.length ? ask.fields : [{ name: 'username', label: 'Username', kind: 'username' }, { name: 'password', label: 'Password', kind: 'password' }]
  const [values, setValues] = useState<Record<string, string>>({})
  const [shown, setShown] = useState(false)
  const [sending, setSending] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const first = useRef<HTMLInputElement>(null)
  useEffect(() => { first.current?.focus(); return () => setValues({}) }, [])
  const ready = fields.every((f) => !!values[f.name]) && !sending
  const send = async () => {
    if (!ready) return
    setSending(true)
    setError(null)
    const problem = await store.fillSecret(ask, Object.fromEntries(fields.map((f) => [f.name, values[f.name]])))
    setSending(false)
    if (problem) return setError(problem)
    setValues({})
    store.toast(ask.sudo ? 'Approved; Krewd runs it and the agent carries on' : ask.command ? 'Sent to the command; the agent carries on' : `Signed in on ${ask.site ?? 'the site'}; the agent carries on`)
    onClose()
  }
  return (
    <Dialog title={ask.sudo ? 'Run as admin (sudo)?' : ask.command ? 'Secret for a command' : `Sign in on ${ask.site ?? 'the site'}`} className="secret-dialog" onClose={() => { setValues({}); onClose() }}>
      <form className="col secret-form" autoComplete="off" onSubmit={(e) => { e.preventDefault(); void send() }}>
        {ask.reason && <p>{ask.reason}</p>}
        {ask.command && <pre className="approval-input">{ask.sudo ? `sudo ${ask.command}` : ask.command}</pre>}
        {ask.sudo && ask.cwd && <p className="muted small">In {ask.cwd}</p>}
        <SudoWarnings ask={ask} />
        <p className="muted small">{ask.sudo
          ? "Approving runs exactly this command as root, once. Type this computer's password: it goes only to sudo, never to the agent, the chat or a file. Every admin command asks again."
          : ask.command
          ? `Only this browser sees what you type. After ${presenceName}, Krewd hands it to this one command, once; it is never shown to the agent, put in the chat or kept.`
          : `Only this browser sees what you type. Krewd types it into the page and submits it after ${presenceName}; the agent never sees it.`}</p>
        {fields.map((f, i) => {
          const t = FIELD_TYPES[f.kind] ?? FIELD_TYPES.text
          return (
            <label key={f.name} className="field">
              <span className="small muted">{f.label || f.name}</span>
              <input
                ref={i === 0 ? first : undefined}
                type={f.kind === 'password' && shown ? 'text' : t.type} autoComplete={t.autoComplete} inputMode={t.inputMode}
                spellCheck={false} autoCapitalize="off" autoCorrect="off" disabled={sending}
                value={values[f.name] ?? ''} onChange={(e) => setValues((v) => ({ ...v, [f.name]: e.target.value }))}
              />
            </label>
          )
        })}
        {fields.some((f) => f.kind === 'password') && (
          <label className="small row-check"><input type="checkbox" checked={shown} onChange={(e) => setShown(e.target.checked)} /> Show the password</label>
        )}
        {error && <div className="notice error">{error}</div>}
        <div className="actions">
          <span className="grow" />
          <Button disabled={sending} onClick={() => { store.cancelSecret(ask); onClose() }}>Decline</Button>
          <Button submit variant="primary" icon={<Key />} disabled={!ready}>{sending ? 'Sending…' : ask.sudo ? `Approve with ${presenceName}` : `Send with ${presenceName}`}</Button>
        </div>
      </form>
    </Dialog>
  )
}

/**
 * A question from an agent (`krewd ask`, the app's AskCard): a reply box, Send and Decline. The answer is normal
 * text: it goes back to the agent and stays in the chat. In a chat ([inChat]) it has no header.
 */
export function AskCard({ ask, session, engines, inChat }: { ask: Ask; session?: Session; engines: EngineInfo[]; inChat?: boolean }) {
  if (ask.kind === 'location') return <LocationAskCard ask={ask} session={session} engines={engines} inChat={inChat} />
  if (ask.kind === 'phone') return <PhoneAskCard ask={ask} session={session} engines={engines} inChat={inChat} />
  return <TextAskCard ask={ask} session={session} engines={engines} inChat={inChat} />
}

function TextAskCard({ ask, session, engines, inChat }: { ask: Ask; session?: Session; engines: EngineInfo[]; inChat?: boolean }) {
  const [text, setText] = useState('')
  const [sending, setSending] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const send = async () => {
    if (!text.trim() || sending) return
    setSending(true)
    setError(null)
    const problem = await store.answerAsk(ask, text)
    setSending(false)
    if (problem) setError(problem)
    else setText('')
  }
  const field = {
    value: text, disabled: sending, placeholder: ask.placeholder || 'Your answer', 'aria-label': 'Your answer',
    onChange: (e: { target: { value: string } }) => setText(e.target.value),
    onKeyDown: (e: KeyboardEvent) => {
      if (e.key === 'Enter' && (!ask.multiline || e.metaKey || e.ctrlKey)) { e.preventDefault(); void send() }
    },
  }
  return (
    <div className={`card ask-card${inChat ? ' compact' : ''}`} onClick={() => !inChat && navigate(`/chat/${ask.session_id}`)}>
      <div className="card-head">
        <ChatCircleDots weight="fill" className="need-icon" />
        <span className="ellipsis grow">{inChat ? 'Asks you' : [engines.find((e) => e.id === session?.engine)?.name ?? 'Agent', session?.title].filter(Boolean).join(' · ')}</span>
      </div>
      <div className="body-l ask-question">{ask.question}</div>
      <div className="col" onClick={(e) => e.stopPropagation()}>
        {ask.multiline ? <textarea className="ask-input" rows={3} {...field} /> : <input className="ask-input" {...field} />}
        {error && <div className="notice error">{error}</div>}
        <div className="actions">
          <span className="muted small grow">The answer goes to the agent and stays in this chat. Not for passwords.</span>
          <Button disabled={sending} onClick={() => store.cancelAsk(ask)}>Decline</Button>
          <Button variant="needs" icon={<PaperPlaneRight />} disabled={!text.trim() || sending} onClick={send}>{sending ? 'Sending…' : 'Send'}</Button>
        </div>
      </div>
    </div>
  )
}

/** One reading of this browser's position (asks the browser's own permission the first time); no tracking. */
function readBrowserLocation(): Promise<SharedLocation> {
  return new Promise((resolve, reject) => {
    if (!('geolocation' in navigator)) return reject(new Error('This browser cannot share a location'))
    navigator.geolocation.getCurrentPosition(
      (p) => resolve({ latitude: p.coords.latitude, longitude: p.coords.longitude, accuracy: p.coords.accuracy, time: p.timestamp / 1000, source: 'browser' }),
      (e) => reject(new Error(e.code === e.PERMISSION_DENIED ? 'Location is blocked for this site: allow it for this site in the browser settings, then try again'
        : e.code === e.TIMEOUT ? 'Could not get a position in 30 s. Try again.' : 'Could not read the location')),
      { enableHighAccuracy: true, timeout: 30_000, maximumAge: 0 },
    )
  })
}

/**
 * A location request from an agent (`krewd location`, the app's AskCard): the reason, Share and Decline. Share reads
 * this browser's position once and sends it; nothing is shared without a tap, each time.
 */
function LocationAskCard({ ask, session, engines, inChat }: { ask: Ask; session?: Session; engines: EngineInfo[]; inChat?: boolean }) {
  const [busy, setBusy] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const share = async () => {
    if (busy) return
    setError(null)
    try {
      setBusy('Finding…')
      const location = await readBrowserLocation()
      setBusy('Sending…')
      const problem = await store.answerAsk(ask, { location })
      if (problem) setError(problem)
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(null)
    }
  }
  return (
    <div className={`card ask-card${inChat ? ' compact' : ''}`} onClick={() => !inChat && navigate(`/chat/${ask.session_id}`)}>
      <div className="card-head">
        <MapPin weight="fill" className="need-icon" />
        <span className="ellipsis grow">{inChat ? 'Asks for your location' : [engines.find((e) => e.id === session?.engine)?.name ?? 'Agent', session?.title].filter(Boolean).join(' · ')}</span>
      </div>
      {!inChat && <div className="muted small">Asks for your current location</div>}
      <div className="body-l ask-question">{ask.question}</div>
      <div className="col" onClick={(e) => e.stopPropagation()}>
        {error && <div className="notice error">{error}</div>}
        <div className="actions">
          <span className="muted small grow">Shared once, for this task. The agent gets the coordinates and a map link.</span>
          <Button disabled={!!busy} onClick={() => store.cancelAsk(ask)}>Decline</Button>
          <Button variant="needs" icon={<MapPin />} disabled={!!busy} onClick={share}>{busy ?? 'Share location'}</Button>
        </div>
      </div>
    </div>
  )
}

/**
 * A phone question (`krewd phone start`, the app's PhoneAskCard): the agent's reason, Decline, and Allow on each of
 * the owner's phones whose Krewd phone control is on. With none on, it says how to turn it on (on the phone).
 */
function PhoneAskCard({ ask, session, engines, inChat }: { ask: Ask; session?: Session; engines: EngineInfo[]; inChat?: boolean }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const phones = ask.phones ?? []
  const allow = async (id: string) => {
    if (busy) return
    setBusy(true)
    setError(null)
    const problem = await store.answerAsk(ask, { phone: id })
    setBusy(false)
    if (problem) setError(problem)
  }
  return (
    <div className={`card ask-card${inChat ? ' compact' : ''}`} onClick={() => !inChat && navigate(`/chat/${ask.session_id}`)}>
      <div className="card-head">
        <DeviceMobile weight="fill" className="need-icon" />
        <span className="ellipsis grow">{inChat ? 'Wants to use your phone' : [engines.find((e) => e.id === session?.engine)?.name ?? 'Agent', session?.title].filter(Boolean).join(' · ')}</span>
      </div>
      {!inChat && <div className="muted small">Wants to use your phone</div>}
      <div className="body-l ask-question">{ask.question}</div>
      <div className="col" onClick={(e) => e.stopPropagation()}>
        {error && <div className="notice error">{error}</div>}
        {phones.length === 0 && <div className="muted small">Allow it in the Krewd app on the phone: phone control is off until a chat uses it, then turns on there.</div>}
        <div className="actions">
          <span className="muted small grow">For this chat only: it reads the screen, takes screenshots when needed, taps and types. Stop is in the phone's status bar.</span>
          <Button disabled={busy} onClick={() => store.cancelAsk(ask)}>Decline</Button>
          {phones.map((p) => (
            <Button key={p.id} variant="needs" icon={<DeviceMobile />} disabled={busy || !!p.busy} onClick={() => allow(p.id)}>
              {p.busy ? `${p.name}: in use` : `Allow on ${p.name}`}
            </Button>
          ))}
        </div>
      </div>
    </div>
  )
}

/** A shared location in the chat: the address when the phone named it, else the coordinates, and a map link. */
export function SharedPlace({ location }: { location: SharedLocation }) {
  const at = `${location.latitude.toFixed(5)}, ${location.longitude.toFixed(5)}`
  const map = `https://www.google.com/maps/search/?api=1&query=${location.latitude},${location.longitude}`
  return (
    <span className="ask-place">
      <b className="ask-answer">{location.address || at}</b>
      <span className="muted small">
        {location.address ? `${at} · ` : ''}{location.accuracy != null ? `±${Math.round(location.accuracy)} m · ` : ''}
        <a href={map} target="_blank" rel="noreferrer">Map</a>
      </span>
    </span>
  )
}
