/**
 * Projects on Home (the app's ui/Projects.kt): the rows of Pinned and the projects, which open to their chats, and what
 * putting a chat in a project, renaming and deleting one open. One at a time, drawn once by App (`ProjectDialogs`);
 * any screen opens one with `openProjects`. What goes where is in lib/projects.ts.
 */
import { useEffect, useRef, useState, useSyncExternalStore, type ReactNode } from 'react'
import { ArrowUp, CaretDown, Folder, FolderSimple, FolderSimpleMinus, PencilSimple, Plus, PushPin, Trash } from '@phosphor-icons/react'
import type { Session } from '../lib/models'
import { PINNED, SHOWN, aboveWords, namedProject, projectChoices, projectOf, type HomeProject, type Project } from '../lib/projects'
import { store, useStore } from '../lib/store'
import { ActionSheet, Button, Dialog, MenuItem, TextField, cx, useLongPress } from './kit'

type Open = { what: 'pick' | 'new'; chat: string } | { what: 'menu' | 'rename'; id: string }
let ui: Open | null = null
const listeners = new Set<() => void>()
const set = (next: Open | null) => { ui = next; listeners.forEach((f) => f()) }

export const openProjects = (open: Open) => set(open)

/** Points a row out for a moment: its colour comes up and goes. */
const pointOut = (el: Element | null) => {
  const lit = { backgroundColor: 'var(--primary-container)', color: 'var(--on-primary-container)' }
  el?.animate([{ ...lit, offset: 0 }, { ...lit, offset: 0.6 }, { offset: 1 }], 1500)
}

/** Scrolls to a chat that shows further up on Home, and points it out. */
function jumpTo(chat: string) {
  const el = document.querySelector(`.home [data-chat="${chat}"]`)
  el?.scrollIntoView({ block: 'center', behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' })
  setTimeout(() => pointOut(el), 350)
}

export function PinnedRow({ chats, row }: { chats: Session[]; row: (s: Session) => ReactNode }) {
  return <FoldRow id={PINNED} icon={<PushPin />} name="Pinned" chats={chats} count={chats.length} row={row} />
}

export function ProjectRow({ project: p, row }: { project: HomeProject; row: (s: Session) => ReactNode }) {
  return (
    <FoldRow id={p.id} icon={<Folder />} name={p.name} chats={p.chats} count={p.chats.length + p.above.length} row={row}
      onHold={() => openProjects({ what: 'menu', id: p.id })}
      status={<>
        {p.working > 0 && <span className="fold-status">{p.working} working</span>}
        {p.unread > 0 && <span className="fold-status"><span className="unread-dot" />{p.unread} unread</span>}
      </>}
      foot={p.above.length > 0 && <button type="button" className="fold-more" onClick={() => jumpTo(p.above[0].id)}><ArrowUp />{aboveWords(p)}, shown above</button>} />
  )
}

function FoldRow({ id, icon, name, chats, count, status, foot, row, onHold }: {
  id: string; icon: ReactNode; name: string; chats: Session[]; count: number; status?: ReactNode; foot?: ReactNode
  row: (s: Session) => ReactNode; onHold?: () => void
}) {
  const fold = useStore((s) => s.folds[id])
  const flash = useStore((s) => (s.flash?.id === id ? s.flash.seq : 0))
  const head = useRef<HTMLButtonElement>(null)
  useEffect(() => { if (flash) pointOut(head.current) }, [flash])
  const hold = useLongPress(() => onHold?.())
  const shown = fold === 'all' ? chats : chats.slice(0, SHOWN)
  const hidden = chats.length - shown.length
  return (
    <section className={cx('fold-group', fold && 'open')}>
      <button ref={head} type="button" className="fold-row" aria-expanded={!!fold} onClick={() => store.setFold(id, fold ? null : 'open')} {...(onHold ? hold : {})}>
        <span className="fold-icon">{icon}</span>
        <span className="grow ellipsis">{name}</span>
        {status}
        <span className="fold-count">{count}</span>
        <CaretDown className="fold-caret" />
      </button>
      {fold && (
        <div className="fold-body">
          {shown.map(row)}
          {hidden > 0 && <button type="button" className="fold-more" onClick={() => store.setFold(id, 'all')}>Show {hidden} more</button>}
          {foot}
        </div>
      )}
    </section>
  )
}

/** The project of a chat that shows outside it (Working, Unread). */
export function ProjectTag({ s, dot }: { s: Session; /** After other words of the line. */ dot?: boolean }) {
  const project = useStore((st) => projectOf(s, st.projects))
  return project && <>{dot && <span>·</span>}<span className="project-tag"><FolderSimple /><span className="ellipsis">{project.name}</span></span></>
}

export function ProjectDialogs() {
  const open = useSyncExternalStore((f) => { listeners.add(f); return () => listeners.delete(f) }, () => ui)
  const sessions = useStore((s) => s.sessions)
  const archived = useStore((s) => s.archived)
  const projects = useStore((s) => s.projects)
  const chat = open && 'chat' in open ? sessions.find((s) => s.id === open.chat) ?? archived?.find((s) => s.id === open.chat) : undefined
  const project = open && 'id' in open ? projects?.find((p) => p.id === open.id) : undefined
  const gone = !!open && !chat && !project
  useEffect(() => { if (gone) set(null) }, [gone])
  if (!open || gone) return null
  // What one closes with may have opened the next: only its own closing clears it.
  const close = () => { if (ui === open) set(null) }
  if (project) {
    return open.what === 'rename' ? <NameDialog key="rename" title="Rename project" project={project} save="Save" onClose={close} onSave={(name) => void store.renameProject(project, name)} /> : (
      <ActionSheet title={project.name} onClose={close}>
        <MenuItem icon={<PencilSimple />} onClick={() => set({ what: 'rename', id: project.id })}>Rename</MenuItem>
        <MenuItem icon={<Trash />} danger aside="its chats stay" onClick={() => void store.deleteProject(project)}>Delete project</MenuItem>
      </ActionSheet>
    )
  }
  if (!chat) return null
  if (open.what === 'new') return <NameDialog key="new" title="New project" about={chat.title} save="Create" onClose={close} onSave={(name) => void store.moveToProject(chat.id, name)} />
  const now = projectOf(chat, projects)
  return (
    <ActionSheet title={now ? 'Move to project' : 'Add to project'} about={chat.title} onClose={close}>
      {projectChoices(sessions, projects).map(({ project: p, count }) => (
        <MenuItem key={p.id} icon={<Folder />} checked={now ? p.id === now.id : undefined} aside={count || undefined}
          onClick={() => { if (p.id !== now?.id) void store.moveToProject(chat.id, p) }}>{p.name}</MenuItem>
      ))}
      {!!projects?.length && <hr />}
      <MenuItem icon={<Plus />} onClick={() => set({ what: 'new', chat: chat.id })}>New project</MenuItem>
      {now && <MenuItem icon={<FolderSimpleMinus />} onClick={() => void store.moveToProject(chat.id, null)}>Take out of {now.name}</MenuItem>}
    </ActionSheet>
  )
}

/** A project's name: a new one for a chat ([about]), or another one for [project]. */
function NameDialog({ title, about, project, save, onClose, onSave }: {
  title: string; about?: string; project?: Project; save: string; onClose: () => void; onSave: (name: string) => void
}) {
  const online = useStore((s) => s.connection.kind === 'online')
  const projects = useStore((s) => s.projects)
  const [value, setValue] = useState(project?.name ?? '')
  const name = value.trim()
  const known = name ? namedProject(name, projects?.filter((p) => p.id !== project?.id) ?? null) : null
  // A new name that is already there moves the chat there; renaming cannot make two into one.
  const ok = online && !!name && (project ? name !== project.name && !known : true)
  return (
    <Dialog title={title} className="board-dialog small-dialog" onClose={onClose}>
      <form onSubmit={(e) => { e.preventDefault(); if (ok) { onClose(); onSave(name) } }}>
        <TextField label={about ? `For “${about}”` : 'Its name'} placeholder="Its name" aria-label="Project name" value={value} maxLength={60} autoFocus autoComplete="off"
          onFocus={(e) => e.currentTarget.select()} onChange={setValue} hint={known ? `${known.name} is already a project.` : undefined} />
        <div className="actions"><Button variant="text" onClick={onClose}>Cancel</Button><Button variant="primary" submit disabled={!ok}>{known && !project ? 'Move there' : save}</Button></div>
      </form>
    </Dialog>
  )
}
