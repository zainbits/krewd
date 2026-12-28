/** While Krewd is away: a pill at the top of every page that says why (lib/connPill), and that it is back. */
import { useEffect, useState } from 'react'
import { ArrowClockwise, CheckCircle, WifiSlash, X } from '@phosphor-icons/react'
import { pillWords } from '../lib/connPill'
import { store, useStore } from '../lib/store'
import { Button, IconButton } from './kit'
import { connectionText } from './Rail'

export function ConnPill() {
  const connection = useStore((s) => s.connection)
  const restartingSince = useStore((s) => s.restartingSince)
  const downSince = useStore((s) => s.downSince)
  const back = useStore((s) => s.back)
  const [now, setNow] = useState(Date.now)
  const away = restartingSince > 0 || downSince > 0
  useEffect(() => {
    if (!away) return
    setNow(Date.now())
    const t = setInterval(() => setNow(Date.now()), 500)
    return () => clearInterval(t)
  }, [away])
  const words = away ? pillWords({ kind: connection.kind, restartingSince, downSince }, Math.max(now, restartingSince, downSince)) : null
  // The seconds are for the eye: a screen reader hears that it restarts once.
  const said = words ? words.text.replace(/ \d+ s$/, '') : back ? (back.reload ? 'Newer web app ready' : 'Krewd is back') : ''
  return (
    <div className="conn-pill-slot">
      <span className="sr-only" role="status">{said}</span>
      {words ? (
        <div className={`conn-pill ${words.tone}`} aria-hidden={words.why ? undefined : true}>
          {words.tone === 'wait' ? <span className="spinner" /> : <WifiSlash weight="bold" />}
          <span>{words.text}</span>
          {words.why && <Button variant="text" size="s" onClick={() => store.toast(connectionText(store.state.connection))}>Why?</Button>}
        </div>
      ) : back && (
        <div className="conn-pill back">
          {back.reload ? <ArrowClockwise weight="bold" /> : <CheckCircle weight="fill" />}
          <span>{back.reload ? 'Newer web app ready' : `Krewd is back${back.version ? ` · ${back.version}` : ''}`}</span>
          {back.reload && <>
            <Button variant="text" size="s" onClick={() => location.reload()}>Reload</Button>
            <IconButton size="s" label="Not now" onClick={() => store.dismissBack()}><X /></IconButton>
          </>}
        </div>
      )}
    </div>
  )
}
