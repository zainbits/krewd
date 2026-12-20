/**
 * File changes (the app's DiffView.kt): the code in its language's colours, added lines on green and removed ones on
 * red, the changed words inside a replaced line a shade stronger, and each line's number in the file. Rows come from
 * the server's patch (lib/diff.ts); colours are worked out only once a change scrolls near the screen, and kept.
 * Full screen (DiffViewerHost, at the app's root) shows one edit's changes, or every edit of a file in a turn.
 */
import { useEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react'
import type { ThemedToken } from 'shiki/core'
import { colourDiff, colouredDiff, fileName, parseDiff, pieces, type DiffRow, type FileDiff } from '../lib/diff'
import { isDone, type ChangesItem, type ToolItem } from '../lib/timeline'
import { unfence } from '../lib/tools'
import { store, useStore } from '../lib/store'
import { useDark } from './Markdown'
import { Button, Dialog, cx } from './kit'
import { Chevron, GlyphTile, ToolGlyph } from './Work'

const PREVIEW_ROWS = 24
const PREVIEW_ALL = 32

const folderOf = (path: string) => path.slice(0, Math.max(0, path.length - fileName(path).length - 1))

function note(diff: FileDiff): string | null {
  if (diff.trimmed) return "This chat was trimmed: the change's lines were not kept"
  if (diff.big) return 'Too large to show'
  if (!diff.patch.trim()) return diff.op === 'add' ? 'New empty file' : 'No lines to show'
  if (diff.cut) return `${diff.cut} more ${diff.cut === 1 ? 'line was' : 'lines were'} not kept`
  return null
}

/** True once the element has come near the screen (and from then on). */
function useNearScreen<T extends Element>(): [React.RefObject<T | null>, boolean] {
  const ref = useRef<T>(null)
  const [near, setNear] = useState(false)
  useEffect(() => {
    const el = ref.current
    if (!el || near) return
    const o = new IntersectionObserver((es) => { if (es.some((e) => e.isIntersecting)) setNear(true) }, { rootMargin: '600px 0px' })
    o.observe(el)
    return () => o.disconnect()
  }, [near])
  return [ref, near]
}

/** A change's syntax colours: from the cache at once, else worked out once `wanted`. */
function useColours(diff: FileDiff, wanted: boolean): (ThemedToken[] | null)[] | null | undefined {
  const dark = useDark()
  const [tokens, setTokens] = useState(() => colouredDiff(diff.patch, diff.path, dark))
  useEffect(() => {
    const hit = colouredDiff(diff.patch, diff.path, dark)
    setTokens(hit)
    if (hit !== undefined || !wanted) return
    let live = true
    colourDiff(diff.patch, diff.path, dark).then((t) => live && setTokens(t)).catch((e) => console.warn('diff colours failed', diff.path, e))
    return () => { live = false }
  }, [diff.patch, diff.path, dark, wanted])
  return tokens
}

/** "+9 −3" and, with `bars`, five small bars in their proportion. */
export function DiffStat({ adds, dels, bars }: { adds: number; dels: number; bars?: boolean }) {
  const green = adds === 0 ? 0 : Math.max(1, Math.round((5 * adds) / (adds + dels)))
  const shown = dels > 0 ? Math.min(green, 4) : green
  return (
    <span className="diff-stat">
      {(adds > 0 || dels === 0) && <span className="a">+{adds}</span>}
      {dels > 0 && <span className="d">−{dels}</span>}
      {bars && adds + dels > 0 && <span className="bars" aria-hidden>{[0, 1, 2, 3, 4].map((i) => <i key={i} className={i < shown ? 'a' : dels > 0 ? 'd' : ''} />)}</span>}
    </span>
  )
}

function Tag({ tone, children }: { tone: 'add' | 'del' | 'error' | 'needs'; children: string }) {
  return <span className={`diff-tag ${tone}`}>{children}</span>
}

/** A change's rows, the first `limit` of them: wrapped, or scrolling sideways. */
function DiffRows({ diff, rows, limit, wrap, colour }: { diff: FileDiff; rows: DiffRow[]; limit?: number; wrap: boolean; colour: boolean }) {
  const [ref, near] = useNearScreen<HTMLDivElement>()
  const tokens = useColours(diff, colour && near)
  const shown = limit !== undefined && limit < rows.length ? rows.slice(0, limit) : rows
  const max = rows.reduce((m, r) => Math.max(m, r.no), 0)
  const gutter = max > 0 ? `${Math.max(2, String(max).length) + 1}ch` : '1ch'
  if (!shown.length) return null
  return (
    <div ref={ref} className={cx('diff-rows', wrap && 'wrap')} style={{ ['--diff-gutter' as string]: gutter }}>
      <div className="inner">
        {shown.map((r, i) => (
          <div key={i} className={`diff-row ${r.kind}`}>
            <span className="no">{r.no > 0 ? r.no : ''}</span>
            <span className="sign">{r.kind === 'add' ? '+' : r.kind === 'del' ? '−' : ''}</span>
            <code>{r.kind === 'gap' ? r.text : r.text ? pieces(r, tokens?.[i]).map((p, j) => (
              <span key={j} className={p.mark ? 'mark' : undefined} style={p.color ? { color: p.color } : undefined}>{p.text}</span>
            )) : ' '}</code>
          </div>
        ))}
      </div>
    </div>
  )
}

/**
 * One file of a change as a card: its name, what was added and removed, and the change (its first lines until Show
 * all). `state` puts the edit's tile in front (it breathes while the edit is written); `awaiting`: the edit waits
 * for the owner's OK and the approval card under it shows the change, so this one stays folded.
 */
export function DiffBlock({ diff, head, state, awaiting, failedOutput }: {
  diff: FileDiff; head?: boolean; state?: 'running' | 'done' | 'failed'; awaiting?: boolean; failedOutput?: string | null
}) {
  const rows = useMemo(() => parseDiff(diff.patch), [diff.patch])
  const wrap = useStore((s) => s.prefs.code_wrap === true)
  const [opened, setOpened] = useState(true)
  const [all, setAll] = useState(false)
  const open = opened && !awaiting
  const folder = folderOf(diff.path)
  const extra = note(diff)
  const failed = state === 'failed'
  const writing = state === 'running' && !awaiting
  const long = rows.length > PREVIEW_ALL
  const output = failed && failedOutput ? unfence(failedOutput).trim() : ''
  return (
    <div className={cx('diff-card', failed && 'failed')}>
      {head && (
        <button className="diff-head" onClick={() => setOpened(!opened)} disabled={awaiting} aria-expanded={open}>
          {state && <GlyphTile running={writing} tone={failed ? 'error' : undefined}><ToolGlyph kind="edit" /></GlyphTile>}
          <span className="grow col min0">
            <span className="diff-name">
              <span className="name ellipsis">{fileName(diff.path)}</span>
              {failed ? <Tag tone="error">failed</Tag> : awaiting ? <Tag tone="needs">needs your OK</Tag>
                : diff.op === 'add' ? <Tag tone="add">new</Tag> : diff.op === 'delete' ? <Tag tone="del">deleted</Tag> : null}
            </span>
            {writing ? <span className="small muted shimmer">Writing…</span> : folder && <span className="small muted ellipsis folder">&lrm;{folder}</span>}
          </span>
          <DiffStat adds={diff.adds} dels={diff.dels} bars={!!state} />
        </button>
      )}
      {open && <DiffRows diff={diff} rows={rows} limit={long && !all ? PREVIEW_ROWS : undefined} wrap={wrap} colour />}
      {open && output && <pre className="diff-error">{output}</pre>}
      {open && (extra || long || rows.length > 0) && (
        <div className="diff-foot">
          {long && <Button variant="text" size="s" onClick={() => setAll(!all)}>{all ? 'Show less' : `Show all ${rows.length} lines`}</Button>}
          {extra && <span className="small muted">{extra}</span>}
          <span className="grow" />
          {rows.length > 0 && <>
            <Button variant="text" size="s" className={cx(wrap && 'on')} aria-pressed={wrap} onClick={() => store.setPref('code_wrap', !wrap)}>Wrap</Button>
            <Button variant="text" size="s" onClick={() => openDiffViewer({ name: fileName(diff.path), folder, diffs: [diff] })}>Full screen</Button>
          </>}
        </div>
      )}
    </div>
  )
}

/** An edit in the chat: each file it changes as a card. `busy`: the chat's turn runs, so an unfinished edit is being written. */
export function EditCard({ item, busy, awaiting }: { item: ToolItem; busy: boolean; awaiting: boolean }) {
  const failed = item.status === 'failed'
  const state = failed ? 'failed' : !isDone(item) && busy ? 'running' : 'done'
  return (
    <div className="col" style={{ gap: 6 }}>
      {item.diffs.map((d, i) => <DiffBlock key={`${i}-${d.path}`} diff={d} head state={state} awaiting={awaiting} failedOutput={item.output} />)}
    </div>
  )
}

/** The files a turn changed: each opens all of its changes from that turn full screen. */
export function ChangesCard({ item }: { item: ChangesItem }) {
  const [open, setOpen] = useState(item.files.length <= 6)
  const adds = item.files.reduce((n, f) => n + f.adds, 0)
  const dels = item.files.reduce((n, f) => n + f.dels, 0)
  return (
    <div className="diff-card changes-card">
      <button className="diff-head" onClick={() => setOpen(!open)} aria-expanded={open}>
        <GlyphTile tone="add"><ToolGlyph kind="files" /></GlyphTile>
        <span className="grow">Changed {item.files.length} {item.files.length === 1 ? 'file' : 'files'}</span>
        <DiffStat adds={adds} dels={dels} />
        <Chevron open={open} />
      </button>
      {open && item.files.map((f) => (
        <button key={f.path} className="changed-file" title="Show its changes" onClick={() => openDiffViewer({ name: fileName(f.path), folder: folderOf(f.path), diffs: f.diffs })}>
          <span className="path ellipsis">&lrm;{f.path}</span>
          {f.op === 'add' ? <Tag tone="add">new</Tag> : f.op === 'delete' ? <Tag tone="del">deleted</Tag> : null}
          <DiffStat adds={f.adds} dels={f.dels} />
        </button>
      ))}
    </div>
  )
}

// --- Full screen ---

/** Changes of one file to read full screen: one edit's, or every edit of the file in a turn, in order. */
export interface DiffViewRequest { name: string; folder: string; diffs: FileDiff[] }

let request: DiffViewRequest | null = null
const listeners = new Set<() => void>()
const emit = () => listeners.forEach((f) => f())

export function openDiffViewer(r: DiffViewRequest) {
  request = r
  emit()
}

export function DiffViewerHost() {
  const r = useSyncExternalStore((f) => { listeners.add(f); return () => listeners.delete(f) }, () => request)
  const wrap = useStore((s) => s.prefs.code_wrap === true)
  if (!r) return null
  const close = () => { request = null; emit() }
  return (
    <Dialog title={r.name} className="diff-viewer" onClose={close} actions={<>
      <DiffStat adds={r.diffs.reduce((n, d) => n + d.adds, 0)} dels={r.diffs.reduce((n, d) => n + d.dels, 0)} />
      <Button variant="text" size="s" className={cx(wrap && 'on')} aria-pressed={wrap} onClick={() => store.setPref('code_wrap', !wrap)}>Wrap</Button>
    </>}>
      {r.folder && <div className="small muted ellipsis viewer-folder">&lrm;{r.folder}</div>}
      {r.diffs.map((d, i) => <ViewerPart key={i} diff={d} at={i} of={r.diffs.length} wrap={wrap} />)}
    </Dialog>
  )
}

function ViewerPart({ diff, at, of, wrap }: { diff: FileDiff; at: number; of: number; wrap: boolean }) {
  const rows = useMemo(() => parseDiff(diff.patch), [diff.patch])
  const extra = note(diff)
  return (
    <section className="viewer-part">
      {of > 1 && <div className="viewer-head"><span>Edit {at + 1} of {of}</span><DiffStat adds={diff.adds} dels={diff.dels} /></div>}
      <DiffRows diff={diff} rows={rows} wrap={wrap} colour />
      {extra && <div className="small muted viewer-note">{extra}</div>}
    </section>
  )
}
