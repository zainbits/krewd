/**
 * What this browser keeps of Krewd between loads, so the page opens at once with the last known chats instead of an
 * empty "Connecting" screen: the lists (`state`) and the events of the most recently opened chats (`chat:<id>`,
 * newest MAX_CHATS), and the pictures of unsent messages (`pic:<key>`). IndexedDB, in its own database (the device key's database is not touched). Everything here is
 * a copy: the server's answer replaces it as soon as the connection is up, and any failure just means no copy.
 */
import type { KrewdEvent } from './models'

const DB = 'krewd-cache'
const STORE = 'kv'
const MAX_CHATS = 15
/** A chat with more events than this is not kept (it would make every save slow); it loads from the server. */
const MAX_CHAT_EVENTS = 20_000

let opening: Promise<IDBDatabase> | null = null

function open(): Promise<IDBDatabase> {
  opening ??= new Promise<IDBDatabase>((resolve, reject) => {
    const req = indexedDB.open(DB, 1)
    req.onupgradeneeded = () => req.result.createObjectStore(STORE)
    req.onsuccess = () => resolve(req.result)
    req.onerror = () => reject(req.error ?? new Error('IndexedDB is not available'))
  }).catch((e) => { opening = null; throw e })
  return opening
}

async function run<T>(mode: IDBTransactionMode, body: (s: IDBObjectStore) => IDBRequest | void): Promise<T | undefined> {
  const db = await open()
  return new Promise<T | undefined>((resolve, reject) => {
    const tx = db.transaction(STORE, mode)
    const req = body(tx.objectStore(STORE))
    tx.oncomplete = () => resolve(req ? (req.result as T) : undefined)
    tx.onerror = () => reject(tx.error ?? new Error('IndexedDB failed'))
    tx.onabort = () => reject(tx.error ?? new Error('IndexedDB aborted'))
  })
}

const warn = (what: string) => (e: unknown) => { console.warn(`Krewd cache: ${what} failed`, e); return undefined }

export const readState = <T>() => run<T>('readonly', (s) => s.get('state')).catch(warn('reading the lists'))
export const saveState = (value: unknown) => run('readwrite', (s) => { s.put(value, 'state') }).catch(warn('saving the lists'))

export interface CachedChat { events: KrewdEvent[]; lastSeq: number }

export const readChat = (id: string) => run<CachedChat>('readonly', (s) => s.get(`chat:${id}`)).catch(warn('reading a chat'))

/** Keeps a chat's events and moves it to the front of the kept chats; the oldest beyond MAX_CHATS go. */
export async function saveChat(id: string, chat: CachedChat) {
  if (chat.events.length > MAX_CHAT_EVENTS) return forgetChat(id)
  try {
    const order = ((await run<string[]>('readonly', (s) => s.get('chats'))) ?? []).filter((x) => x !== id)
    order.unshift(id)
    const gone = order.splice(MAX_CHATS)
    await run('readwrite', (s) => {
      s.put(chat, `chat:${id}`)
      s.put(order, 'chats')
      gone.forEach((g) => s.delete(`chat:${g}`))
    })
  } catch (e) {
    warn('saving a chat')(e)
  }
}

export const forgetChat = (id: string) => run('readwrite', (s) => { s.delete(`chat:${id}`) }).catch(warn('forgetting a chat'))

/** A picture in a message not sent yet, by its key in the draft: shown in the text again after a reload. */
export const savePicture = (key: string, file: Blob) => run('readwrite', (s) => { s.put(file, `pic:${key}`) }).catch(warn('saving a picture'))
export const readPicture = (key: string) => run<Blob>('readonly', (s) => s.get(`pic:${key}`)).catch(warn('reading a picture'))

/** Drops the pictures that nothing unsent places any more ([wanted] by key). */
export async function prunePictures(wanted: (key: string) => boolean) {
  try {
    const keys = (await run<IDBValidKey[]>('readonly', (s) => s.getAllKeys(IDBKeyRange.bound('pic:', 'pic:\uffff')))) ?? []
    const gone = keys.filter((k) => !wanted(String(k).slice(4)))
    if (gone.length) await run('readwrite', (s) => { gone.forEach((k) => s.delete(k)) })
  } catch (e) {
    warn('dropping old pictures')(e)
  }
}

/** Unpaired: nothing of the old pairing stays in this browser. */
export const clearAll = () => run('readwrite', (s) => { s.clear() }).catch(warn('clearing'))
