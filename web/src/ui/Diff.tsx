/** A file change in its colours (the app's DiffView.kt): rows from the server's patch, coloured by lib/diff.ts. */
import { useEffect, useMemo, useState } from 'react'
import type { ThemedToken } from 'shiki/core'
import { colourDiff, fileName, parseDiff, type FileDiff } from '../lib/diff'
import { store, useStore } from '../lib/store'
import { useDark } from './Markdown'
import { Button } from './kit'

const PREVIEW_ROWS = 24
const PREVIEW_ALL = 32

function note(diff: FileDiff): string | null {
  if (diff.trimmed) return "This chat was trimmed: the change's lines were not kept"
  if (diff.big) return 'Too large to show'
  if (!diff.patch.trim()) return diff.op === 'add' ? 'New empty file' : 'No lines to show'
  if (diff.cut) return `${diff.cut} more ${diff.cut === 1 ? 'line was' : 'lines were'} not kept`
  return null
}

export function DiffBlock({ diff, head, state }: { diff: FileDiff; head?: boolean; state?: 'running' | 'done' | 'failed' }) {
  const rows = useMemo(() => parseDiff(diff.patch), [diff.patch])
  const dark = useDark()
  const wrap = useStore((s) => s.prefs.code_wrap === true)
  const [tokens, setTokens] = useState<(ThemedToken[] | null)[] | null>(null)
  const [open, setOpen] = useState(true)
  const [all, setAll] = useState(false)
  useEffect(() => {
    let live = true
    setTokens(null)
    colourDiff(rows, diff.path, dark).then((t) => live && setTokens(t)).catch((e) => console.warn('diff colours failed', diff.path, e))
    return () => { live = false }
  }, [rows, diff.path, dark])
  const shown = !all && rows.length > PREVIEW_ALL ? rows.slice(0, PREVIEW_ROWS) : rows
  const digits = Math.max(2, String(rows.reduce((m, r) => Math.max(m, r.no), 0)).length)
  const numbered = rows.some((r) => r.no > 0)
  const folder = diff.path.slice(0, Math.max(0, diff.path.length - fileName(diff.path).length - 1))
  const extra = note(diff)
  return (
    <div className={`diff-card${state === 'failed' ? ' failed' : ''}`}>
      {head && (
        <button className="diff-head" onClick={() => setOpen(!open)} aria-expanded={open}>
          <span className="grow col" style={{ minWidth: 0 }}>
            <span style={{ display: 'flex', alignItems: 'center', gap: 6, minWidth: 0 }}>
              <span className="name ellipsis">{fileName(diff.path)}</span>
              {state === 'failed' ? <span className="diff-tag error-ink">failed</span> : diff.op === 'add' ? <span className="diff-tag">new</span> : diff.op === 'delete' ? <span className="diff-tag">deleted</span> : null}
            </span>
            {state === 'running' ? <span className="small muted shimmer">Writing…</span> : folder && <span className="small muted ellipsis folder">&lrm;{folder}</span>}
          </span>
          <span className="diff-stat">{(diff.adds > 0 || diff.dels === 0) && <span className="a">+{diff.adds}</span>}{diff.dels > 0 && <span className="d">−{diff.dels}</span>}</span>
        </button>
      )}
      {open && shown.length > 0 && (
        <div className={`diff-rows${wrap ? ' wrap' : ''}`} style={{ ['--diff-gutter' as string]: numbered ? `${digits + 1}ch` : '1ch' }}>
          <div className="inner">
            {shown.map((r, i) => (
              <div key={i} className={`diff-row ${r.kind}`}>
                <span className="no">{r.no > 0 ? r.no : ''}</span>
                <span className="sign">{r.kind === 'add' ? '+' : r.kind === 'del' ? '−' : ''}</span>
                <code>{r.kind !== 'gap' && tokens?.[i] ? tokens[i]!.map((t, j) => <span key={j} style={t.color ? { color: t.color } : undefined}>{t.content}</span>) : r.text || ' '}</code>
              </div>
            ))}
          </div>
        </div>
      )}
      {open && (extra || rows.length > PREVIEW_ALL || shown.length > 0) && (
        <div className="diff-foot">
          {rows.length > PREVIEW_ALL && <Button variant="text" onClick={() => setAll(!all)}>{all ? 'Show less' : `Show all ${rows.length} lines`}</Button>}
          {extra && <span className="small muted">{extra}</span>}
          <span className="grow" />
          {shown.length > 0 && <Button variant="text" onClick={() => store.setPref('code_wrap', !wrap)}>{wrap ? 'Do not wrap' : 'Wrap'}</Button>}
        </div>
      )}
    </div>
  )
}
