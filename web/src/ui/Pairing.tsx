/**
 * Adding this browser to Krewd, like a new phone: this browser makes its own keys (a device key that cannot be
 * exported, and a Touch ID key for sensitive requests), then one of the owner's Krewd passkeys approves them: the one
 * on the security key (YubiKey), or the phone's (Chrome's "use a phone or tablet": a QR code, then Bluetooth).
 */
import { useEffect, useState } from 'react'
import { Export } from '@phosphor-icons/react'
import { Api, ApiError } from '../lib/api'
import { b64 } from '../lib/b64'
import { challengeParam, deviceMessage, newDeviceKey, pairPayload, saveDevice, signDevice, spki, type BrowserDevice } from '../lib/keys'
import { store, useStore } from '../lib/store'
import { makePresenceCredential, OWNER_TAP, signWithPasskey, webauthnAvailable } from '../lib/webauthn'
import { IOS, deviceName, installed, presenceName } from '../lib/device'
import { CrewFace } from './CrewFace'
import { Button } from './kit'

function guessName(): string {
  const ua = navigator.userAgent
  if (deviceName && installed()) return `Krewd on ${deviceName}`
  const browser = /Edg(iOS|A)?\//.test(ua) ? 'Edge' : /Brave/.test(ua) ? 'Brave' : /Chrome\/|CriOS\//.test(ua) ? 'Chrome' : /Firefox\/|FxiOS\//.test(ua) ? 'Firefox' : /Safari\//.test(ua) ? 'Safari' : 'Browser'
  return deviceName ? `${browser} on ${deviceName}` : browser
}

type Step = 'idle' | 'touch' | 'owner' | 'saving'

export function Pairing() {
  const why = useStore((s) => (s.connection.kind === 'offline' ? s.connection.reason : null))
  const [name, setName] = useState(guessName)
  const [step, setStep] = useState<Step>('idle')
  const [error, setError] = useState<string | null>(why)
  const [info, setInfo] = useState<{ ok: boolean; problem?: string } | null>(null)

  useEffect(() => {
    if (!webauthnAvailable()) {
      setInfo({ ok: false, problem: 'This page needs a secure (HTTPS) address and a browser with passkeys.' })
      return
    }
    new Api(null).nonce('pair').then((n) => {
      if (!n.paired) setInfo({ ok: false, problem: 'Krewd is not set up yet. Set it up from the phone app first, then add this browser.' })
      else if (!n.browsers || !n.passkey_rp_id) setInfo({ ok: false, problem: 'Krewd does not take browsers yet: KREWD_WEB_ORIGINS must name this address (and passkeys be on). See the server guide.' })
      else setInfo({ ok: true })
    }).catch((e) => setInfo({ ok: false, problem: `Cannot reach Krewd: ${e.message}` }))
  }, [])

  const pair = async () => {
    setError(null)
    const api = new Api(null)
    try {
      setStep('touch')
      const n = await api.nonce('pair')
      const rpId: string = n.passkey_rp_id
      const owners: string[] = (n.keys ?? []).map((k: any) => k.credential_id)
      const id = crypto.randomUUID()
      const key = await newDeviceKey()
      const deviceKey = await spki(key.publicKey)
      const label = name.trim() || guessName()
      const presence = await makePresenceCredential(rpId, id, label, await challengeParam('presence-key', n.nonce, id))
      setStep('owner')
      const payload = await pairPayload(id, deviceKey, presence.spki, '')
      const owner = await signWithPasskey(rpId, await challengeParam('pair', n.nonce, payload), owners, 'Approving with your Krewd key', ['security-key', 'hybrid', 'client-device'], OWNER_TAP)
      setStep('saving')
      const r = await api.call<{ session: string }>('POST', '/api/security/pair', {
        auth: false,
        retry: false,
        body: {
          kind: 'browser', nonce: n.nonce, device_id: id, name: label, pin_seen: '',
          device_key: b64(deviceKey), presence_key: b64(presence.spki),
          device_sig: await signDevice(key.privateKey, deviceMessage('pair', n.nonce, '')),
          presence_registration: presence.registration, passkey: owner,
        },
      })
      const device: BrowserDevice = { id, name: label, key, presence: { credentialId: presence.credentialId, rpId }, created: Date.now() }
      await saveDevice(device)
      // Ask the browser not to clear Krewd's keys when it tidies up storage (it may say no).
      void navigator.storage?.persist?.().catch(() => false)
      store.paired(device, r.session)
    } catch (e) {
      const msg = e instanceof ApiError && e.status === 403 && /expired/.test(e.message)
        ? 'That took longer than 3 minutes. Try again.'
        : (e as Error).message
      setError(msg)
      setStep('idle')
    }
  }

  const busy = step !== 'idle'
  // An iPhone keeps a home-screen app's data apart from Safari's, and Safari clears a site's keys after a week without a visit.
  const [inSafari, setInSafari] = useState(false)
  if (IOS && !installed() && !inSafari) return <HomeScreenFirst onSkip={() => setInSafari(true)} />
  return (
    <div className="pairing">
      <div className="pairing-card">
        <div className="pairing-faces">
          <CrewFace look={{ body: 'round', color: '#ffb4a1' }} state={busy ? 'thinking' : 'idle'} size={64} />
          <CrewFace look={{ body: 'square', color: '#8fd9c0' }} state={busy ? 'reading' : 'idle'} size={64} />
        </div>
        <h1 className="wordmark">Krewd</h1>
        <p className="lead">Add this browser to Krewd. Your Krewd passkey approves it, as it does a new phone.</p>
        <ol className="steps">
          <li className={step === 'touch' ? 'now' : ''}><b>{presenceName.replace(/^y/, 'Y')}</b> makes this browser's own key. Krewd asks for it again only before sensitive steps, such as filling a password.</li>
          <li className={step === 'owner' ? 'now' : ''}><b>Your Krewd key</b> approves this browser: your security key (its PIN and a touch), or your phone passkey ({IOS ? 'the option for another device' : <i>Use a phone or tablet</i>}, then scan the QR code with that phone, Bluetooth on).</li>
        </ol>
        <label className="field">
          <span>Name of this browser</span>
          <input value={name} maxLength={60} onChange={(e) => setName(e.target.value)} disabled={busy} />
        </label>
        {info && !info.ok && <div className="notice error">{info.problem}</div>}
        {error && <div className="notice error">{error}</div>}
        <Button variant="primary" size="l" disabled={busy || !info?.ok} onClick={pair}>
          {step === 'touch' ? `Waiting for ${presenceName}…` : step === 'owner' ? 'Waiting for your passkey…' : step === 'saving' ? 'Adding…' : 'Add this browser'}
        </Button>
        <p className="fine">
          The keys stay in this browser and cannot be copied out of it. Remove this browser any time in the app (Settings &gt; Security) or here in Settings.
          If adding fails halfway, a spare "Krewd presence" passkey may be left in your password manager; you can delete it.
        </p>
      </div>
    </div>
  )
}

/** On an iPhone, in Safari: put Krewd on the home screen first and add that one, so it stays signed in. */
function HomeScreenFirst({ onSkip }: { onSkip: () => void }) {
  return (
    <div className="pairing">
      <div className="pairing-card">
        <div className="pairing-faces">
          <CrewFace look={{ body: 'round', color: '#ffb4a1' }} state="idle" size={64} />
          <CrewFace look={{ body: 'square', color: '#8fd9c0' }} state="idle" size={64} />
        </div>
        <h1 className="wordmark">Krewd</h1>
        <p className="lead">First put Krewd on your home screen. It opens like an app there and stays signed in.</p>
        <ol className="steps">
          <li className="now">Tap <b>Share</b> <Export className="inline-icon" /> (on newer iPhones it is under <b>⋯</b>).</li>
          <li className="now">Tap <b>Add to Home Screen</b>, then <b>Add</b>. Leave <b>Open as Web App</b> on if it is there.</li>
          <li className="now">Open <b>Krewd</b> from the home screen and add this {deviceName} there.</li>
        </ol>
        <p className="fine">Safari forgets sites that are not opened for a week, and would ask for the Krewd key again.</p>
        <Button variant="text" onClick={onSkip}>Use it in this browser anyway</Button>
      </div>
    </div>
  )
}
