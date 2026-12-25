/** The one extra tap Safari wants before a passkey prompt or the share sheet (lib/tap.ts). */
import { useSyncExternalStore } from 'react'
import { tapAsk } from '../lib/tap'
import { Button, Dialog } from './kit'

export function TapHost() {
  const ask = useSyncExternalStore(tapAsk.subscribe, tapAsk.get)
  if (!ask) return null
  return (
    <Dialog title={ask.title} className="tap-dialog" onClose={ask.cancel}>
      <p>{ask.text}</p>
      <Button variant="primary" size="l" onClick={ask.go}>{ask.label}</Button>
    </Dialog>
  )
}
