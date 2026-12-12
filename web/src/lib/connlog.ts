/**
 * The connection log (temporary, while reconnects are being debugged): what the live connection did and why, kept in
 * this browser (newest MAX entries) and sent to the server's client-connection.log once it is online, so a drop can
 * be read on the Krewd machine instead of being described from memory.
 */
const KEY = 'krewd.connlog'
const MAX = 300

export interface ConnEntry { t: string; kind: string; [k: string]: unknown }

let entries: ConnEntry[] = (() => {
  try { return JSON.parse(localStorage.getItem(KEY) ?? '[]') as ConnEntry[] } catch { return [] }
})()
/** How many of [entries] (from the start) the server already has. */
let sent = Number(localStorage.getItem(`${KEY}.sent`) ?? '0')

function save() {
  localStorage.setItem(KEY, JSON.stringify(entries))
  localStorage.setItem(`${KEY}.sent`, String(sent))
}

export function connLog(kind: string, detail: Record<string, unknown> = {}) {
  entries.push({ t: new Date().toISOString(), kind, visible: document.visibilityState === 'visible', ...detail })
  if (entries.length > MAX) {
    const cut = entries.length - MAX
    entries = entries.slice(cut)
    sent = Math.max(0, sent - cut)
  }
  save()
}

export const connEntries = () => entries.slice()

/** Sends what the server does not have yet; [post] throws when it cannot. */
export async function sendConnLog(post: (batch: ConnEntry[]) => Promise<unknown>) {
  const upTo = entries.length
  const batch = entries.slice(sent, upTo)
  if (!batch.length) return
  await post(batch)
  sent = Math.min(upTo, entries.length)
  save()
}
