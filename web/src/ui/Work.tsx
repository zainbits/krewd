/**
 * The agent's work in a chat (the app's ToolCard.kt and Running.kt). Tool calls between two replies are one row (a
 * work item, see groupWork): what was done in a line, a strip with a tick per call, and the calls themselves once it
 * is opened. A long chat has hundreds of calls, so a closed row costs one line and a strip of ticks, whatever it
 * holds; an opened one shows its newest PAGE steps. Edits that carry their changes are not in here: they stand in the
 * chat as diffs (Diff.tsx).
 *
 * A running step has no spinner: its icon breathes in the theme's colour, its line has a band of light sweeping
 * across it, and a timer counts from the tool event's `started`. All of it is CSS animation except the timer's text,
 * which changes once a second; with the system's reduced motion the icon holds its glow and the line stands still.
 */
import { Fragment, useEffect, useLayoutEffect, useMemo, useRef, useState, type MouseEvent, type ReactNode } from 'react'
import { CaretDown, Check, Copy } from '@phosphor-icons/react'
import { isDone, type TextItem, type ToolItem, type WorkItem } from '../lib/timeline'
import { durationText, elapsedText, ERROR_WORDS, errorLine, quickKind, stepLine, toolView, workSummary, type ToolKind, type ToolView } from '../lib/tools'
import { CARD_OUTPUT_LINES, fieldsText, lineCount, runText, stepLog } from '../lib/copy'
import { isTouch } from '../lib/device'
import { Button, Chip, Chips, cx, IconButton, Menu, MenuItem, Popover, PopCard, Segments, useLongPress } from './kit'

const PAGE = 40
const TAIL_LINES = 14

/** A small line icon for a kind of step, on a 16 by 16 grid (the app's ToolGlyph). */
export function ToolGlyph({ kind, size = 16 }: { kind: ToolKind; size?: number }) {
  const line = { fill: 'none', stroke: 'currentColor', strokeWidth: 1.5, strokeLinecap: 'round', strokeLinejoin: 'round' } as const
  let body: ReactNode
  switch (kind) {
    case 'shell': body = <path {...line} d="M3 4.5L6.5 8L3 11.5M8.5 11.5H13" />; break
    case 'read': body = <path {...line} d="M4 2.5H9.5L12.5 5.5V13.5H4ZM6 8.5H10.5M6 11H9" />; break
    case 'edit': body = <path {...line} d="M10.5 3L13 5.5L6 12.5L2.8 13.2L3.5 10Z" />; break
    case 'search': body = <><circle {...line} cx={7} cy={7} r={4} /><path {...line} d="M10 10L13.5 13.5" /></>; break
    case 'web': body = <><circle {...line} cx={8} cy={8} r={5.5} /><path {...line} d="M2.5 8H13.5" /><ellipse {...line} strokeWidth={1.2} cx={8} cy={8} rx={2.4} ry={5.5} /></>; break
    case 'think': body = <><circle cx={4} cy={8} r={1.1} fill="currentColor" /><circle cx={8} cy={8} r={1.1} fill="currentColor" /><circle cx={12} cy={8} r={1.1} fill="currentColor" /></>; break
    case 'work': body = <><rect {...line} strokeWidth={1.4} x={2.5} y={3} width={11} height={10} rx={2} /><path {...line} d="M5 6.5L7 8L5 9.5M8.5 10H11" /></>; break
    case 'files': body = <path {...line} d="M5 2.5H10L13 5.5V13.5H5ZM3 5V14.5H11" />; break
    case 'phoneRead': body = <><rect {...line} strokeWidth={1.4} x={3} y={1.8} width={10} height={12.4} rx={2.2} /><path {...line} d="M5.5 5.5H10.5M5.5 8H10.5M5.5 10.5H8.5" /></>; break
    case 'phoneShot': body = <><rect {...line} x={1.8} y={3.6} width={12.4} height={9.4} rx={2.4} /><circle cx={8} cy={8.3} r={2.4} fill="currentColor" /><path {...line} d="M5.6 3.6L6.5 2.2H9.5L10.4 3.6" /></>; break
    case 'phone': body = <><circle {...line} strokeWidth={1.3} opacity={0.55} cx={7} cy={6} r={3.6} /><circle cx={7} cy={6} r={1.4} fill="currentColor" /><path {...line} d="M7 7.5V13.5L9 12M7 13.5L5.4 11.9" /></>; break
    default: body = <><rect {...line} x={3.5} y={3.5} width={9} height={9} rx={2} /><circle cx={8} cy={8} r={1.2} fill="currentColor" /></>
  }
  return <svg className="tool-glyph" width={size} height={size} viewBox="0 0 16 16" aria-hidden>{body}</svg>
}

/** The 28 px tile at the head of a work row or edit card; while `running`, it breathes in the theme's colour. */
export function GlyphTile({ running, tone, children }: { running?: boolean; tone?: 'error' | 'add'; children: ReactNode }) {
  return <span className={cx('glyph-tile', running && 'breathing', tone === 'error' && 'error-ink', tone === 'add' && 'add-ink')}>{children}</span>
}

/** How long a running step has taken, from `started` (the server's clock, epoch ms), counted once a second. */
export function LiveTimer({ started }: { started?: number }) {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    if (started === undefined) return
    let id = 0
    const tick = () => {
      const t = Date.now()
      setNow(t)
      id = window.setTimeout(tick, 1000 - (((t - started) % 1000) + 1000) % 1000)
    }
    tick()
    return () => window.clearTimeout(id)
  }, [started])
  if (started === undefined) return null
  return <span className="live-timer">{elapsedText(now - started)}</span>
}

export function Chevron({ open }: { open: boolean }) {
  return <CaretDown className={cx('chevron', open && 'open')} aria-hidden />
}

/** A run's summary with its screenshot count in the lavender kept for screenshots. */
function Summary({ text }: { text: string }) {
  const parts = text.split(/(\b\d+ screenshots?\b)/)
  return <>{parts.map((p, i) => (i % 2 ? <span key={i} className="saw-ink">{p}</span> : <Fragment key={i}>{p}</Fragment>))}</>
}

const exitText = (t: ToolItem) => (t.exit !== undefined && t.exit !== 0 ? `exit ${t.exit}` : 'failed')

const copyText = (text: string) => navigator.clipboard.writeText(text).catch((e) => console.warn('copy failed', e))

/** A small Copy button that shows a tick for a moment. `text` is read at the click (the whole output, not what shows). */
function CopyButton({ label, text, words }: { label: string; text: () => string; words?: boolean }) {
  const [copied, setCopied] = useState(false)
  useEffect(() => {
    if (!copied) return
    const t = setTimeout(() => setCopied(false), 1500)
    return () => clearTimeout(t)
  }, [copied])
  const click = (e: MouseEvent) => { e.stopPropagation(); void copyText(text()).then(() => setCopied(true)) }
  if (!words) return <IconButton size="s" label={label} onClick={click}>{copied ? <Check /> : <Copy />}</IconButton>
  return <button type="button" className={cx('copy-btn', copied && 'copied')} title={label} onClick={click}>{copied ? <Check /> : <Copy />}{copied ? 'Copied' : 'Copy'}</button>
}

/** A right click on a step: copy its command, output, both, or its fields. A step still running offers no output. */
function StepCopyMenu({ item, running, close }: { item: ToolItem; running: boolean; close: () => void }) {
  const view = toolView(item)
  const pick = (text: string) => { void copyText(text); close() }
  const output = running ? null : view.output
  const path = view.fields.find(([k]) => k === 'path' || k === 'file_path' || k === 'url')
  return (
    <Menu label="Copy" wide>
      {view.command !== null ? (
        <>
          <MenuItem icon={<Copy />} onClick={() => pick(view.command!.trim())}>Copy command</MenuItem>
          {output && <MenuItem icon={<Copy />} hint={lineCount(output)} onClick={() => pick(output)}>Copy output</MenuItem>}
          {output && <MenuItem icon={<Copy />} hint="As a terminal log" onClick={() => pick(stepLog(item, view))}>Copy command and output</MenuItem>}
        </>
      ) : (
        <>
          {path && <MenuItem icon={<Copy />} onClick={() => pick(path[1])}>{path[0] === 'url' ? 'Copy link' : 'Copy path'}</MenuItem>}
          {view.fields.length > 0 && <MenuItem icon={<Copy />} hint={view.fields.map(([k]) => k).join(', ')} onClick={() => pick(fieldsText(view))}>Copy all fields</MenuItem>}
          {output && <MenuItem icon={<Copy />} hint={lineCount(output)} onClick={() => pick(output)}>Copy result</MenuItem>}
          <MenuItem icon={<Copy />} hint="Title, fields and result" onClick={() => pick(stepLog(item, view))}>Copy everything</MenuItem>
        </>
      )}
    </Menu>
  )
}

const steps = (n: number) => (n === 1 ? '1 step' : `${n} steps`)

/** The copy chip of an opened run: every step its filter shows, as commands or as logs with their output. */
function RunCopyCard({ tools, what, close }: { tools: ToolItem[]; what: string; close: () => void }) {
  const [mode, setMode] = useState<'commands' | 'output'>('output')
  const text = useMemo(() => runText(tools, mode === 'output'), [tools, mode])
  return (
    <PopCard label={`Copy ${what}`} title={`Copy ${what}`}>
      <Segments label="What to copy" wide value={mode} onChange={setMode}
        options={[{ id: 'commands', label: 'Commands only' }, { id: 'output', label: 'With output' }]} />
      <pre className="copy-preview">{text}</pre>
      <div className="copy-foot">
        <span className="muted">{mode === 'output' ? `${steps(tools.length)} · each output to its last ${CARD_OUTPUT_LINES} lines` : `${steps(tools.length)} · one per line`}</span>
        <Button size="s" onClick={() => { void copyText(text); close() }}><Copy /> Copy</Button>
      </div>
    </PopCard>
  )
}

/** Opens a popover on a right click or a held finger (and keeps the browser's own menu away). */
function useContextPop() {
  const [open, setOpen] = useState(false)
  const hold = useLongPress(() => setOpen(true))
  return { open, close: () => setOpen(false), hold }
}

/**
 * A run of the agent's work. `busy`: the chat's turn is running, so a call that is not done is still going (in an
 * idle chat it was cut off); `live`: this is the chat's last row, so a closing thought means the agent thinks now.
 * `images`: a call's pictures.
 */
export function WorkCard({ item, busy, live, images }: { item: WorkItem; busy: boolean; live: boolean; images: (t: ToolItem) => ReactNode }) {
  const [open, setOpen] = useState(false)
  const tools = useMemo(() => item.steps.filter((s): s is ToolItem => s.type === 'tool'), [item.steps])
  const kinds = useMemo(() => tools.map(quickKind), [tools])
  const solo = item.steps.length === 1
  const running = busy ? [...tools].reverse().find((t) => !isDone(t)) : undefined
  const failed = tools.filter((t) => t.status === 'failed').length
  const thinking = live && !running && item.steps[item.steps.length - 1]?.type === 'text'
  const lead = running ?? tools[tools.length - 1]
  const leadView = toolView(lead)
  const took = durationText(tools.reduce((n, t) => n + (t.ms ?? 0), 0))
  const summary = workSummary(kinds)
  const second: ReactNode[] = []
  if (!solo && (running || thinking)) second.push(<Summary key="s" text={summary} />)
  if (!solo && failed > 0) second.push(<span key="f" className="error-ink">{failed} failed</span>)
  if (solo && failed > 0) second.push(<span key="f" className="error-ink">{exitText(lead)}</span>)
  if (!running && took) second.push(<Fragment key="t">{took}</Fragment>)
  const { line, mono } = stepLine(lead, leadView)
  const pop = useContextPop()
  return (
    <div className={cx('work-card', solo && failed > 0 && 'failed')}>
      <Popover open={pop.open} onClose={pop.close} placement="down-end" trigger={
      <button className="work-head" onClick={() => setOpen(!open)} {...pop.hold} aria-expanded={open} title={isTouch() ? undefined : 'Right-click to copy'}>
        <GlyphTile running={!!running || thinking} tone={!running && !thinking && solo && failed > 0 ? 'error' : undefined}>
          <ToolGlyph kind={running ? leadView.kind : thinking ? 'think' : solo ? leadView.kind : 'work'} />
        </GlyphTile>
        <span className="work-sum">
          {solo || running ? (
            <span className={cx('work-line', running && 'shimmer')}>{!solo && 'Running '}{mono ? <span className="mono">{line}</span> : line}</span>
          ) : (
            <span className={cx('work-line', thinking && 'shimmer')}>{thinking ? 'Thinking…' : <Summary text={summary.charAt(0).toUpperCase() + summary.slice(1)} />}</span>
          )}
          {second.length > 0 && <span className="work-sub">{second.map((p, i) => <Fragment key={i}>{i > 0 && ' · '}{p}</Fragment>)}</span>}
          {solo && failed > 0 && !open && <ErrorLine text={errorLine(leadView.output)} />}
          {tools.length > 1 && <Strip tools={tools} kinds={kinds} busy={busy} />}
        </span>
        {running && <LiveTimer started={running.started} />}
        <Chevron open={open} />
      </button>}>
        {solo ? <StepCopyMenu item={lead} running={!!running} close={pop.close} /> : <RunCopyCard tools={tools} what={`all ${tools.length} steps`} close={pop.close} />}
      </Popover>
      {open && (solo
        ? <div className="work-solo"><StepDetail item={lead} view={leadView} />{images(lead)}</div>
        : <Steps item={item} tools={tools} kinds={kinds} busy={busy} images={images} />)}
    </div>
  )
}

function ErrorLine({ text }: { text: string | null }) {
  return text ? <span className="err-line" title={text}>{text}</span> : null
}

type Filter = 'failed' | 'shell' | 'read' | null

/** The opened run: its newest PAGE steps (older ones a click away), and filters once there are many. */
function Steps({ item, tools, kinds, busy, images }: { item: WorkItem; tools: ToolItem[]; kinds: ToolKind[]; busy: boolean; images: (t: ToolItem) => ReactNode }) {
  const [filter, setFilter] = useState<Filter>(null)
  const [pages, setPages] = useState(1)
  const pick = (f: Filter) => { setFilter(f); setPages(1) }
  const failed = tools.filter((t) => t.status === 'failed')
  const shells = tools.filter((_, i) => kinds[i] === 'shell')
  const reads = tools.filter((_, i) => kinds[i] === 'read')
  const picked = filter === 'failed' ? failed : filter === 'shell' ? shells : filter === 'read' ? reads : tools
  const steps: (ToolItem | TextItem)[] = filter === null ? item.steps : picked
  const [copying, setCopying] = useState(false)
  const n = picked.length
  const what = filter === 'failed' ? (n === 1 ? '1 failed step' : `${n} failed steps`)
    : filter === 'shell' ? (n === 1 ? '1 command' : `${n} commands`)
    : filter === 'read' ? (n === 1 ? '1 read' : `${n} reads`) : `all ${n} steps`
  const shown = steps.slice(Math.max(0, steps.length - PAGE * pages))
  const earlier = steps.length - shown.length
  return (
    <div className="work-steps">
      <div className="work-steps-head">
        {tools.length > 12 && (
          <Chips>
            <Chip selected={filter === null} onClick={() => pick(null)}>All {tools.length}</Chip>
            {failed.length > 0 && <Chip selected={filter === 'failed'} onClick={() => pick('failed')}>Failed {failed.length}</Chip>}
            {shells.length > 0 && shells.length < tools.length && <Chip selected={filter === 'shell'} onClick={() => pick('shell')}>Commands {shells.length}</Chip>}
            {reads.length > 0 && reads.length < tools.length && <Chip selected={filter === 'read'} onClick={() => pick('read')}>Reads {reads.length}</Chip>}
          </Chips>
        )}
        <span className="grow" />
        {/* Copies what the filter shows (thoughts are left out). */}
        <Popover open={copying} onClose={() => setCopying(false)} placement="down-end"
          trigger={<IconButton size="s" label="Copy these steps" onClick={() => setCopying(!copying)}><Copy /></IconButton>}>
          <RunCopyCard tools={picked} what={what} close={() => setCopying(false)} />
        </Popover>
      </div>
      {earlier > 0 && <Button variant="text" size="s" className="earlier" onClick={() => setPages(pages + 1)}>Show {Math.min(PAGE, earlier)} earlier of {earlier}</Button>}
      {shown.map((s) => (s.type === 'tool' ? <StepRow key={s.key} item={s} busy={busy} images={images} /> : <ThoughtStep key={s.key} item={s} />))}
    </div>
  )
}

/** One call in an opened run: its kind, what it did in a line, how it ended; a click shows the rest. */
function StepRow({ item, busy, images }: { item: ToolItem; busy: boolean; images: (t: ToolItem) => ReactNode }) {
  const [open, setOpen] = useState(false)
  const view = toolView(item)
  const { line, mono } = stepLine(item, view)
  const going = busy && !isDone(item)
  const failed = item.status === 'failed'
  const took = durationText(item.ms)
  const pop = useContextPop()
  return (
    <div className="step">
      <Popover open={pop.open} onClose={pop.close} placement="down-end" trigger={
      <button className="step-row" onClick={() => setOpen(!open)} {...pop.hold} aria-expanded={open}>
        <span className={cx('step-glyph', going && 'breathing', failed ? 'error-ink' : going ? 'primary-ink' : view.kind === 'phoneShot' && 'saw-ink')}><ToolGlyph kind={view.kind} size={15} /></span>
        <span className={cx('step-line', mono && 'mono', going && 'shimmer')}>{line}</span>
        {item.images.length > 0 && !open && <span className={cx('step-meta', view.kind === 'phoneShot' && 'saw-ink')}>picture</span>}
        {going ? <LiveTimer started={item.started} /> : failed ? <span className="step-meta error-ink strong">{exitText(item)}</span> : took && <span className="step-meta">{took}</span>}
      </button>}>
        <StepCopyMenu item={item} running={going} close={pop.close} />
      </Popover>
      {failed && !open && <div className="step-error"><ErrorLine text={errorLine(view.output)} /></div>}
      {open && <div className="step-detail"><StepDetail item={item} view={view} />{images(item)}</div>}
    </div>
  )
}

/** A thought among the steps: its first line, the whole of it on a click. */
function ThoughtStep({ item }: { item: TextItem }) {
  const [open, setOpen] = useState(false)
  const text = item.text.trim()
  return (
    <div className="step">
      <button className={cx('step-row thought-step', open && 'open')} onClick={() => setOpen(!open)} aria-expanded={open}>
        <span className="step-glyph"><ToolGlyph kind="think" size={15} /></span>
        <span className="step-line">{open ? text : text.split('\n')[0]}</span>
      </button>
    </div>
  )
}

/** All of a call: a command with what it printed, or its fields and its result. */
function StepDetail({ item, view }: { item: ToolItem; view: ToolView }) {
  const failed = item.status === 'failed'
  const foot = [item.exit !== undefined ? `exit ${item.exit}` : failed ? 'failed' : null, durationText(item.ms)].filter(Boolean).join(' · ') || null
  if (view.command !== null) return <Terminal command={view.command} output={view.output} failed={failed} foot={foot} />
  return (
    <>
      {view.fields.length > 0 && <dl className="fields">{view.fields.map(([k, v]) => <div key={k}><dt>{k}</dt><dd>{v}</dd><CopyButton label={`Copy ${k}`} text={() => v} /></div>)}</dl>}
      {view.output && <Terminal command={null} output={view.output} failed={failed} foot={foot} />}
    </>
  )
}

/** A console: green prompt, the command, a hairline, then the end of what it printed (the whole a click away). */
export function Terminal({ command, output, failed, foot }: { command: string | null; output: string | null; failed: boolean; foot?: string | null }) {
  const [all, setAll] = useState(false)
  const lines = useMemo(() => (output ? output.split('\n') : []), [output])
  const more = lines.length > TAIL_LINES + 2
  const shown = more && !all ? lines.slice(-TAIL_LINES) : lines
  return (
    <div className={cx('terminal', failed && 'failed')}>
      {command && (
        <div className="term-cmd-row">
          <div className={cx('term-cmd', !all && 'clamp')}><span className="term-prompt">$</span> {command.trim()}</div>
          <CopyButton label="Copy command" text={() => command.trim()} />
        </div>
      )}
      {command && output && <hr />}
      {/* The copy takes the whole output, also while only its end is shown. */}
      {output && (
        <div className="term-out-head">
          <span className="term-muted">{command ? 'output' : 'result'} · {lineCount(output)}</span>
          <span className="grow" />
          <CopyButton words label={command ? 'Copy output' : 'Copy result'} text={() => output} />
        </div>
      )}
      {/* Of a failed call only the lines that read like the error are red: the rest stays readable. */}
      {output && <pre>{failed ? shown.map((l, i) => <Fragment key={i}>{ERROR_WORDS.test(l) ? <span className="term-error">{l}</span> : l}{i < shown.length - 1 && '\n'}</Fragment>) : shown.join('\n')}</pre>}
      {command && !output && <div className="term-muted">no output</div>}
      {(more || foot) && (
        <div className="term-foot">
          {foot && <span className={failed ? 'term-error' : 'term-muted'}>{foot}</span>}
          <span className="grow" />
          {more && <button className="term-more" onClick={() => setAll(!all)}>{all ? 'Show the end only' : `Show all ${lines.length} lines`}</button>}
        </div>
      )}
    </div>
  )
}

/**
 * One tick per call, in order: grey for a call that went through, red for one that failed, green for an edit,
 * lavender for a phone screenshot, hollow for a screen read, the theme's colour (pulsing) for the one running. More
 * calls than fit share ticks, each taking its loudest colour.
 */
function Strip({ tools, kinds, busy }: { tools: ToolItem[]; kinds: ToolKind[]; busy: boolean }) {
  const ref = useRef<HTMLSpanElement>(null)
  const [width, setWidth] = useState(0)
  useLayoutEffect(() => {
    const el = ref.current
    if (!el) return
    const o = new ResizeObserver(([e]) => setWidth(e.contentRect.width))
    o.observe(el)
    return () => o.disconnect()
  }, [])
  const slots = Math.max(1, Math.min(tools.length, Math.floor((width + 2) / 7)))
  const ticks: number[] = []
  for (let slot = 0; slot < slots; slot++) {
    // The strongest call in the slot wins: 5 failed, 4 running, 3 screenshot, 2 edit, 1 screen read, 0 quiet.
    let level = 0
    for (let i = Math.floor((slot * tools.length) / slots); i < Math.floor(((slot + 1) * tools.length) / slots); i++) {
      const t = tools[i]
      level = Math.max(level, t.status === 'failed' ? 5 : busy && !isDone(t) ? 4 : kinds[i] === 'phoneShot' ? 3 : t.kind === 'edit' || t.kind === 'delete' || t.kind === 'move' ? 2 : kinds[i] === 'phoneRead' ? 1 : 0)
    }
    ticks.push(level)
  }
  return (
    <span className="strip" ref={ref} aria-hidden>
      {width > 0 && ticks.map((l, i) => <i key={i} className={TICK[l]} />)}
    </span>
  )
}

const TICK = ['', 'read', 'edit', 'shot', 'now', 'failed']

