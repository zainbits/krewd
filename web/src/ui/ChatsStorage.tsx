/**
 * Settings > Chats & storage (`/settings/chats`, the app's ChatsStorageScreen.kt): one page for keeping chats tidy.
 * Storage: what each chat takes on the server, free what no chat needs, trim or delete big chats. Archived: chats out
 * of the lists but kept whole, with Unarchive and Delete, or all of them at once. Delete old chats: every chat not
 * used for a while, previewed by the server first; pinned and working chats always stay.
 */
import { useEffect, useState } from 'react'
import { ArrowLeft, Broom, Trash, ArrowCounterClockwise } from '@phosphor-icons/react'
import type { Session } from '../lib/models'
import { shortAge } from '../lib/format'
import { store, useStore } from '../lib/store'
import { navigate } from './nav'
import { SectionTitle } from './Home'
import { Button, IconButton, Segments, TextField } from './kit'

/** The page's storage report, shared by its sections (sizes in Archived too) and measured again after a change. */
interface Measured { report: StorageReport | null; measuring: boolean; load: () => Promise<void> }

function useStorageReport(): Measured {
  const [report, setReport] = useState<StorageReport | null>(null)
  const [measuring, setMeasuring] = useState(false)
  const load = async () => {
    setMeasuring(true)
    try {
      setReport(await store.api.call<StorageReport>('GET', '/api/storage', { timeoutMs: 120_000 }))
    } catch (e) {
      store.toast(`Measuring: ${(e as Error).message}`, { error: true })
    }
    setMeasuring(false)
  }
  useEffect(() => { void load() }, [])
  return { report, measuring, load }
}

export function ChatsStorage() {
  useEffect(() => { void store.loadArchived() }, [])
  const storage = useStorageReport()
  return (
    <div className="page">
      <div className="page-inner">
        <div className="routine-head">
          <IconButton label="Back to Settings" onClick={() => navigate('/settings')}><ArrowLeft /></IconButton>
          <h1 className="grow">Chats & storage</h1>
        </div>
        <Storage storage={storage} />
        <Archived storage={storage} />
        <OldChats storage={storage} />
      </div>
    </div>
  )
}

export function formatBytes(n: number): string {
  if (n >= 1e9) return `${(n / 1e9).toFixed(1)} GB`
  if (n >= 1e6) return `${(n / 1e6).toFixed(1)} MB`
  if (n >= 1e3) return `${Math.round(n / 1e3)} KB`
  return `${n} B`
}

const chatCount = (n: number) => (n === 1 ? '1 chat' : `${n} chats`)

// ---- storage

interface ChatStorage {
  id: string; title: string; status: string; pinned: boolean; archived: boolean; routine_id: string | null; bytes: number
  history: { bytes: number; events: number; repeats_bytes: number; repeats: number }
  attachments: { bytes: number; count: number }
  tool_images: { bytes: number; count: number }
  transcript: { bytes: number; count: number }
}
interface StorageReport {
  database_bytes: number; total_bytes: number; chats: ChatStorage[]
  reclaimable: { repeats_bytes: number; loose_files: { bytes: number; count: number }; loose_transcripts: { bytes: number; count: number } }
}

const SHOWN = 15

function Storage({ storage }: { storage: Measured }) {
  const [acting, setBusy] = useState(false)
  const busy = acting || storage.measuring
  const [note, setNote] = useState<string | null>(null)
  const [all, setAll] = useState(false)
  const load = async () => { setBusy(false); await storage.load() }
  const freed = async (what: string, method: string, path: string) => {
    setBusy(true)
    setNote(null)
    const r = await store.request(what, method, path)
    if (r) setNote(`${what}: ${formatBytes(r.bytes ?? 0)} freed`)
    await load()
  }
  const remove = async (c: ChatStorage) => {
    if (!confirm(`Delete “${c.title}” for good? It frees ${formatBytes(c.bytes)}: the chat, its attachments and images, and the agent's record of it.${c.routine_id ? ' The routine stays; its next run starts a new chat.' : ''}`)) return
    setBusy(true)
    const ok = await store.request('Deleting the chat', 'DELETE', `/api/sessions/${c.id}`)
    if (ok) { store.chatsDeleted([c.id]); setNote(`Deleted “${c.title}”: ${formatBytes(c.bytes)} freed`) }
    await load()
  }

  const r = storage.report
  const reclaim = r ? r.reclaimable.repeats_bytes + r.reclaimable.loose_files.bytes + r.reclaimable.loose_transcripts.bytes : 0
  return (
    <>
      <SectionTitle text="Storage" />
      {note && <p className="small accent">{note}</p>}
      {!r ? <div className="card muted">{busy ? 'Measuring…' : 'Not loaded'}</div> : (
        <>
          <div className="card">
            <div className="title-m">Chats take {formatBytes(r.total_bytes)}</div>
            <p className="small muted">History in the database ({formatBytes(r.database_bytes)} in all), attachments, tool images and each agent's own record of the chat, all on the server.</p>
            <div className="small">
              <div>{formatBytes(r.reclaimable.repeats_bytes)} repeated history rows</div>
              <div>{formatBytes(r.reclaimable.loose_files.bytes)} in {r.reclaimable.loose_files.count} files of deleted chats</div>
              <div>{formatBytes(r.reclaimable.loose_transcripts.bytes)} in {r.reclaimable.loose_transcripts.count} old agent sessions no chat uses</div>
            </div>
            <p className="small muted">Freeing it keeps every chat as it is, and its agent picks up where it left off.</p>
            <Button icon={<Broom />} disabled={busy || reclaim <= 0} onClick={() => freed('Cleaned up', 'POST', '/api/storage/clean')}>
              {reclaim > 0 ? `Free ${formatBytes(reclaim)}` : 'Nothing to free'}
            </Button>
          </div>
          <p className="small muted storage-hint">Largest chats. Trim keeps the messages, replies, attachments and the agent's session, and shortens tool details and removes tool images. Delete removes the chat for good.</p>
          <div className="card list">
            {(all ? r.chats : r.chats.slice(0, SHOWN)).map((c) => {
              const working = c.status === 'running' || c.status === 'waiting'
              const parts = [
                `history ${formatBytes(c.history.bytes)}`,
                c.transcript.bytes > 0 && `agent ${formatBytes(c.transcript.bytes)}`,
                c.tool_images.count > 0 && `${c.tool_images.count} images ${formatBytes(c.tool_images.bytes)}`,
                c.attachments.count > 0 && `${c.attachments.count} attached ${formatBytes(c.attachments.bytes)}`,
                working && 'working', c.routine_id && 'routine', c.pinned && 'pinned', c.archived && 'archived',
              ].filter(Boolean)
              return (
                <div key={c.id} className="device">
                  <div className="grow col min0">
                    <span className="title-s ellipsis" title={c.title}>{c.title}</span>
                    <span className="small muted ellipsis">{parts.join(' · ')}</span>
                  </div>
                  <span className="title-s nowrap">{formatBytes(c.bytes)}</span>
                  <Button size="s" disabled={busy || working || (c.history.repeats_bytes <= 0 && c.tool_images.count === 0)}
                    onClick={() => freed(`Trimmed “${c.title}”`, 'POST', `/api/sessions/${c.id}/trim`)}>Trim</Button>
                  <IconButton size="s" label="Delete the chat" disabled={busy} onClick={() => remove(c)}><Trash /></IconButton>
                </div>
              )
            })}
            {r.chats.length === 0 && <div className="muted">No chats</div>}
          </div>
          {!all && r.chats.length > SHOWN && <Button variant="text" className="center" onClick={() => setAll(true)}>Show all {r.chats.length} chats</Button>}
        </>
      )}
    </>
  )
}

// ---- archived

function Archived({ storage }: { storage: Measured }) {
  const list = useStore((s) => s.archived)
  // What each archived chat takes, from the page's storage report (null until measured).
  const sizes = storage.report ? new Map(storage.report.chats.map((c) => [c.id, c.bytes])) : null
  const bytesOf = (chats: { id: string }[]) => (sizes ? chats.reduce((n, c) => n + (sizes.get(c.id) ?? 0), 0) : null)
  const engines = useStore((s) => s.engines)
  const [busy, setBusy] = useState<string | null>(null)
  const [note, setNote] = useState<string | null>(null)

  const unarchive = async (s: Session) => {
    setBusy(s.id)
    setNote(null)
    if (await store.unarchive(s.id)) setNote(`“${s.title}” is back in your chats`)
    setBusy(null)
    void storage.load()
  }
  const remove = async (chats: Session[]) => {
    const one = chats.length === 1 ? chats[0] : null
    const total = bytesOf(chats)
    const frees = total !== null ? ` It frees ${formatBytes(total)}.` : ''
    const ask = one
      ? `Delete “${one.title}” for good?${frees} Its history, attachments, images and the agent's record of it go. This cannot be undone.`
      : `Delete all ${chatCount(chats.length)} archived for good?${frees.replace('It frees', 'They free')} Their history, attachments, images and the agent's record of them go. Working chats stay. This cannot be undone.`
    if (!confirm(ask)) return
    setBusy(one?.id ?? 'all')
    setNote(null)
    const deleted = await store.deleteArchived(chats.map((c) => c.id))
    if (deleted) {
      const left = chats.length - deleted.length
      const freed = sizes ? deleted.reduce((n, id) => n + (sizes.get(id) ?? 0), 0) : null
      setNote(`Deleted ${chatCount(deleted.length)}${freed !== null ? `, ${formatBytes(freed)} freed` : ''}${left > 0 ? `. ${chatCount(left)} working or unarchived meanwhile stayed.` : '.'}`)
    }
    setBusy(null)
    void store.loadArchived()
    void storage.load()
  }
  const total = list && list.length ? bytesOf(list) : null

  return (
    <>
      <SectionTitle text={total !== null ? `Archived · ${formatBytes(total)}` : 'Archived'} count={list?.length || undefined} />
      <p className="small muted storage-hint">Archived chats are out of your lists but keep everything: history, files and the agent's session. Unarchive brings one back; Delete removes it for good.</p>
      {note && <p className="small accent">{note}</p>}
      <div className="card list">
        {list === null && <div className="muted">Loading…</div>}
        {list?.length === 0 && <div className="muted">No archived chats</div>}
        {list?.map((s) => (
          <div key={s.id} className="device">
            <div className="grow col min0">
              <span className="title-s ellipsis" title={s.title}>{s.title}</span>
              <span className="small muted ellipsis">{[engines.find((e) => e.id === s.engine)?.name ?? s.engine, shortAge(s.updated_at)].join(' · ')}</span>
            </div>
            {sizes && <span className="title-s nowrap">{formatBytes(sizes.get(s.id) ?? 0)}</span>}
            <Button size="s" icon={<ArrowCounterClockwise />} disabled={busy !== null} onClick={() => unarchive(s)}>Unarchive</Button>
            <IconButton size="s" label="Delete the chat" disabled={busy !== null} onClick={() => remove([s])}><Trash /></IconButton>
          </div>
        ))}
        {list && list.length > 1 && (
          <Button variant="danger" icon={<Trash />} disabled={busy !== null} onClick={() => remove(list)}>
            {busy === 'all' ? 'Deleting…' : `Delete all ${list.length} archived${total !== null ? ` · frees ${formatBytes(total)}` : storage.measuring ? ' · measuring…' : ''}`}
          </Button>
        )}
      </div>
    </>
  )
}

// ---- delete old chats

interface OldPreview { days: number; scope: string; count: number; chats: { id: string; title: string; updated_at: string; archived: boolean; routine_id: string | null }[]; kept: { pinned: number; working: number } }

const PRESETS = ['7', '30', '90', '365'] as const
const MAX_DAYS = 3650
const LISTED = 5
const dayWord = (n: number) => (n === 1 ? '1 day' : n === 365 ? '1 year' : `${n} days`)

function OldChats({ storage }: { storage: Measured }) {
  // What the previewed chats take, from the page's storage report (null until measured).
  const sizes = storage.report ? new Map(storage.report.chats.map((c) => [c.id, c.bytes])) : null
  const bytesOf = (ids: string[]) => (sizes ? ids.reduce((x, id) => x + (sizes.get(id) ?? 0), 0) : null)
  const [pick, setPick] = useState<string>('30')
  const [custom, setCustom] = useState('')
  const [preview, setPreview] = useState<OldPreview | null>(null)
  const [busy, setBusy] = useState(false)
  const [note, setNote] = useState<string | null>(null)
  const [tick, setTick] = useState(0)
  const days = pick === 'custom' ? Number(custom) : Number(pick)
  const valid = Number.isInteger(days) && days >= 1 && days <= MAX_DAYS

  useEffect(() => {
    if (!valid) { setPreview(null); return }
    let live = true
    const t = setTimeout(async () => {
      const r = await store.api.call<OldPreview>('GET', `/api/sessions/old?days=${days}&scope=older`).catch(() => null)
      if (live && r) setPreview(r)
    }, pick === 'custom' ? 300 : 0)
    return () => { live = false; clearTimeout(t) }
  }, [days, valid, pick, tick])

  const shown = preview && preview.days === days ? preview : null
  const n = shown?.chats.length ?? 0
  const total = shown && n > 0 ? bytesOf(shown.chats.map((c) => c.id)) : null
  const remove = async () => {
    const frees = total !== null ? ` They free ${formatBytes(total)}.` : ''
    if (!shown || !confirm(`Delete ${chatCount(n)} last active more than ${dayWord(days)} ago?${frees} Their history, attachments, images and the agent's record of them go for good. Pinned and working chats stay. This cannot be undone.`)) return
    setBusy(true)
    setNote(null)
    const ids = shown.chats.map((c) => c.id)
    const r = await store.request('Deleting old chats', 'POST', '/api/sessions/old/delete', { days: shown.days, scope: 'older', ids })
    if (r) {
      store.chatsDeleted(r.deleted)
      const left = ids.length - r.deleted.length
      const freed = bytesOf(r.deleted)
      setNote(`Deleted ${chatCount(r.deleted.length)}${freed !== null ? `, ${formatBytes(freed)} freed` : ''}${left > 0 ? `. ${chatCount(left)} changed meanwhile and stayed.` : '.'}`)
    }
    setBusy(false)
    setTick((x) => x + 1)
    void storage.load()
  }

  return (
    <>
      <SectionTitle text="Delete old chats" />
      <p className="small muted storage-hint">Deletes every chat not used for a while. Pinned chats and chats that are working always stay.</p>
      {note && <p className="small accent">{note}</p>}
      <div className="card">
        <Segments label="Not used for more than" value={pick} onChange={(v) => { setPick(v); setNote(null) }} disabled={busy}
          options={[...PRESETS.map((d) => ({ id: d as string, label: dayWord(Number(d)) })), { id: 'custom', label: 'Custom' }]} />
        {pick === 'custom' && (
          <TextField label="Days" value={custom} inputMode="numeric" autoFocus maxLength={4} error={custom !== '' && !valid}
            hint={custom !== '' && !valid ? `1 to ${MAX_DAYS} days` : undefined} onChange={(v) => setCustom(v.replace(/\D/g, ''))} />
        )}
        {!valid ? <div className="muted">Enter a number of days</div> : !shown ? <div className="muted">Looking…</div> : (
          <>
            <div className="old-chat">
              <span className="title-m grow">{n === 0 ? 'No chats to delete' : chatCount(n)}</span>
              {n > 0 && <span className="title-m nowrap accent">{total !== null ? `Frees ${formatBytes(total)}` : storage.measuring ? 'Measuring…' : ''}</span>}
            </div>
            <div className="small muted">Last active more than {dayWord(days)} ago</div>
            {shown.chats.slice(0, LISTED).map((c) => (
              <div key={c.id} className="old-chat small">
                <span className="grow ellipsis">{c.title}</span>
                <span className="muted nowrap">{[c.routine_id && 'routine', c.archived && 'archived', shortAge(c.updated_at)].filter(Boolean).join(' · ')}</span>
              </div>
            ))}
            {n > LISTED && <div className="small muted">and {n - LISTED} more</div>}
            {(shown.kept.pinned > 0 || shown.kept.working > 0) && (
              <div className="small accent">Staying: {[shown.kept.pinned > 0 && `${shown.kept.pinned} pinned`, shown.kept.working > 0 && `${shown.kept.working} working`].filter(Boolean).join(' · ')}</div>
            )}
          </>
        )}
        <Button variant="danger" icon={<Trash />} disabled={busy || !valid || n === 0} onClick={remove}>
          {busy ? 'Deleting…' : n > 0 ? `Delete ${chatCount(n)}${total !== null ? ` · frees ${formatBytes(total)}` : storage.measuring ? ' · measuring…' : ''}` : 'Nothing to delete'}
        </Button>
      </div>
    </>
  )
}
