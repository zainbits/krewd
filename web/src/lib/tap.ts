/**
 * Safari opens a passkey prompt or the share sheet only right after a tap. When the tap that started something is
 * used up (a second prompt in a row, a file that had to load first), `freshTap` asks for another one (ui/TapHost).
 * Other browsers go straight on.
 */
import { WEBKIT } from './device'

export interface TapAsk { title: string; text: string; label: string; go: () => void; cancel: () => void }
export class TapCancelled extends Error {}

let asking: TapAsk | null = null
const listeners = new Set<() => void>()
const set = (a: TapAsk | null) => { asking = a; listeners.forEach((f) => f()) }
export const tapAsk = { subscribe: (f: () => void) => { listeners.add(f); return () => { listeners.delete(f) } }, get: () => asking }

function askTap(title: string, text: string, label: string): Promise<void> {
  asking?.cancel()
  return new Promise((resolve, reject) => set({
    title, text, label,
    go: () => { set(null); resolve() },
    cancel: () => { set(null); reject(new TapCancelled('Cancelled.')) },
  }))
}

/** Runs [act], which needs a tap just before it, asking for one when there is none left. */
export async function withTap<T>(title: string, text: string, label: string, act: () => Promise<T>): Promise<T> {
  if (!WEBKIT) return act()
  const active = (navigator as { userActivation?: { isActive: boolean } }).userActivation?.isActive
  if (active === false) await askTap(title, text, label)
  const began = performance.now()
  try {
    return await act()
  } catch (e) {
    // Refused at once, before anything could show: the tap did not count, so one more.
    if ((e as DOMException)?.name !== 'NotAllowedError' || performance.now() - began > 400) throw e
    await askTap(title, text, label)
    return act()
  }
}
