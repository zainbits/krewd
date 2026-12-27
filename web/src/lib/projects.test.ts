import { test } from 'node:test'
import assert from 'node:assert/strict'
import type { Session } from './models'
import { aboveWords, canHaveProject, homeGroups, namedProject, projectChoices, type Project } from './projects.ts'

// The same cases as the app's ProjectsTest.kt.
const KREWD = { id: 'k', name: 'Krewd' }, SHED = { id: 's', name: 'Garden shed' }, EMPTY = { id: 'e', name: 'Lisbon' }
const ALL: Project[] = [EMPTY, KREWD, SHED]
/** A chat last active at [hour] of the 27th; `d26` for the day before. */
const chat = (id: string, hour: number, more: Partial<Session> = {}) =>
  ({ id, engine: 'claude', title: id, status: 'idle', created_at: '', updated_at: `2026-12-27T${String(hour).padStart(2, '0')}:00:00+00:00`, ...more }) as Session
const d26 = { updated_at: '2026-12-26T12:00:00+00:00' }
const today = (iso: string) => iso.startsWith('2026-12-27')
const ids = (list: Session[]) => list.map((s) => s.id).join(' ')
const group = (list: Session[], projects: Project[] | null = ALL, needing: string[] = []) => homeGroups(list, new Set(needing), projects, today)

test('a chat shows in one place: working, unread, its project, pinned, today or earlier', () => {
  const g = group([
    chat('work', 9, { status: 'running', unread: true, pinned: true, project_id: 'k' }),
    chat('new', 8, { unread: true, pinned: true, project_id: 'k' }),
    chat('in', 7, { project_id: 'k' }), chat('pin', 6, { pinned: true }), chat('now', 5), chat('old', 0, d26),
  ])
  assert.deepEqual([ids(g.working), ids(g.unread), ids(g.pinned), ids(g.today), ids(g.earlier)], ['work', 'new', 'pin', 'now', 'old'])
  assert.deepEqual(g.projects.map((p) => [p.name, ids(p.chats), ids(p.above), p.working, p.unread]), [['Krewd', 'in', 'work new', 1, 1]])
  assert.equal(aboveWords(g.projects[0]), '1 working and 1 unread')
})

test('a pinned chat is first in its project, not under Pinned', () => {
  const g = group([chat('a', 9, { project_id: 'k' }), chat('b', 8, { project_id: 'k' }), chat('p', 0, { ...d26, pinned: true, project_id: 'k' })])
  assert.equal(ids(g.projects[0].chats), 'p a b')
  assert.equal(g.pinned.length, 0)
})

test('the project with the latest activity is first, whatever that chat is doing', () => {
  const g = group([
    chat('k1', 7, { project_id: 'k' }), chat('s1', 5, { project_id: 's' }), chat('s2', 9, { project_id: 's', unread: true }),
  ])
  assert.deepEqual(g.projects.map((p) => p.name), ['Garden shed', 'Krewd'])
})

test('a project without chats is not on Home; one with only working chats is', () => {
  assert.deepEqual(group([chat('a', 9)]).projects, [])
  assert.deepEqual(group([chat('a', 9, { project_id: 'k', archived: true })]).projects, [])
  const g = group([chat('a', 9, { project_id: 'k', status: 'running' })])
  assert.deepEqual(g.projects.map((p) => [p.name, p.chats.length, p.above.length]), [['Krewd', 0, 1]])
})

test('a chat that waits for an OK is under Needs you, and counts as working in its project', () => {
  const g = group([chat('a', 9, { status: 'waiting', project_id: 'k' }), chat('b', 8, { status: 'running', project_id: 'k' })], ALL, ['a'])
  assert.equal(ids(g.working), 'b')
  assert.deepEqual([ids(g.projects[0].above), g.projects[0].working], ['a b', 2])
})

test('a deleted project, and a server without projects, leave the normal list', () => {
  const list = [chat('a', 9, { project_id: 'gone' }), chat('p', 8, { project_id: 'gone', pinned: true })]
  for (const projects of [ALL, null]) {
    const g = group(list, projects)
    assert.deepEqual([ids(g.today), ids(g.pinned), g.projects.length], ['a', 'p', 0])
  }
})

test('names are the same whatever their capitals and spaces', () => {
  assert.equal(namedProject(' garden  SHED ', ALL), SHED)
  assert.equal(namedProject('gardenshed', ALL), SHED)
  assert.equal(namedProject('Garden-shed', ALL), null)
  assert.equal(namedProject('', ALL), null)
})

test('the sheet lists the ones on Home first, then the empty ones', () => {
  const list = [chat('a', 9, { project_id: 's' }), chat('b', 8, { project_id: 's', unread: true }), chat('c', 7, { project_id: 'k' })]
  assert.deepEqual(projectChoices(list, ALL).map((c) => [c.project.name, c.count]), [['Garden shed', 2], ['Krewd', 1], ['Lisbon', 0]])
})

test('routine runs and the manager have no project', () => {
  assert.equal(canHaveProject(chat('a', 9), ALL), true)
  assert.equal(canHaveProject(chat('a', 9, { run_chat: true }), ALL), false)
  assert.equal(canHaveProject(chat('a', 9, { manager: true }), ALL), false)
  assert.equal(canHaveProject(chat('a', 9), null), false)
})
