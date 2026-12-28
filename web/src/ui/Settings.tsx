/**
 * Settings, first version: colours (match the phone, or one of five), light or dark, glass blur, code wrapping, this browser and
 * the other devices, the owner keys (adding or removing a device or a key needs an owner passkey, as on the phone),
 * the agents, and the server.
 */
import { useEffect, useState } from 'react'
import { Check, DeviceMobile, Browser as BrowserIcon, Key, Plus, Trash } from '@phosphor-icons/react'
import { store, useStore } from '../lib/store'
import { b64, unb64 } from '../lib/b64'
import { challengeParam } from '../lib/keys'
import { makeSecurityKey, OWNER_TAP, signWithPasskey } from '../lib/webauthn'
import { SEEDS, phoneScheme, readChoice, saveChoice, type ModeChoice, type ThemeChoice } from '../lib/theme'
import { shortAge } from '../lib/format'
import { isTouch } from '../lib/device'
import { KEYS } from '../lib/shortcuts'
import { SectionTitle } from './Home'
import { ContextLimit, useAgents } from './ContextLimit'
import { navigate } from './nav'
import { CrewFace, lookFor } from './CrewFace'
import { Button, Segments, Slider, ToggleRow } from './kit'
import { MAX_BLUR, readBlur, saveBlur } from '../lib/glass'

interface Device { id: string; name: string; kind?: string; created_at: string; last_seen?: string | null; current: boolean; key?: string | null }
interface OwnerKey { id: string; name: string; credential_id: string; transports?: string[] }

const onSecurityKey = (k: OwnerKey) => (k.transports ?? []).some((t) => t === 'usb' || t === 'nfc') && !(k.transports ?? []).includes('internal')
const OWNER_HINTS = ['security-key', 'hybrid', 'client-device']

export function useThemeChoice() {
  const [choice, setChoice] = useState(readChoice)
  useEffect(() => {
    const on = () => setChoice(readChoice())
    window.addEventListener('krewd-theme', on)
    return () => window.removeEventListener('krewd-theme', on)
  }, [])
  return choice
}

function setTheme(next: { theme: ThemeChoice; mode: ModeChoice }) {
  saveChoice(next)
  window.dispatchEvent(new Event('krewd-theme'))
}

/** One of the owner passkeys signs [purpose] for [payload] (what the server's challenge_param expects). */
async function ownerSign(n: any, purpose: string, payload: string, what: string) {
  const owners: string[] = (n.keys ?? []).map((k: any) => k.credential_id)
  return signWithPasskey(n.passkey_rp_id, await challengeParam(purpose, n.nonce, payload), owners, what, OWNER_HINTS, OWNER_TAP)
}

/** Removing a device: one of your owner passkeys signs for it, as on the phone. */
async function revoke(device: Device): Promise<boolean> {
  const n = await store.api.nonce('revoke')
  const passkey = await ownerSign(n, 'revoke', device.id, 'Removing with your Krewd passkey')
  await store.api.call('POST', `/api/security/devices/${device.id}/revoke`, { body: { nonce: n.nonce, passkey }, retry: false })
  return true
}

/** A new owner passkey on a security key (YubiKey: PIN and touch), signed for by an owner passkey already registered. */
async function addSecurityKey(): Promise<void> {
  const n = await store.api.nonce('add-key')
  const existing: string[] = (n.keys ?? []).map((k: any) => k.credential_id)
  const made = await makeSecurityKey(n.passkey_rp_id, await challengeParam('register', n.nonce, ''), existing)
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', unb64(made.registration.attestation_object)))
  const passkey = await ownerSign(n, 'add-key', b64(digest), 'Approving the new key with one you already have')
  await store.api.call('POST', '/api/security/keys', {
    body: { nonce: n.nonce, kind: 'passkey', name: 'Security key passkey', passkey_registration: made.registration, passkey }, retry: false,
  })
}

/** Removing an owner key, signed for by any owner key (it may be the same one). Devices added with it go too. */
async function removeKey(key: OwnerKey): Promise<string[]> {
  const n = await store.api.nonce('remove-key')
  const passkey = await ownerSign(n, 'remove-key', key.id, 'Removing with your Krewd passkey')
  const r = await store.api.call<{ phones_removed: string[] }>('POST', `/api/security/keys/${key.id}/remove`, { body: { nonce: n.nonce, passkey }, retry: false })
  return r.phones_removed ?? []
}

/** A shortcut's keys, each on its own cap. */
const Keys = ({ of }: { of: string[] }) => of.map((k) => <kbd key={k}>{k}</kbd>).flatMap((k, i) => i ? [' ', k] : [k])

export function Settings() {
  const choice = useThemeChoice()
  const prefs = useStore((s) => s.prefs)
  const engines = useStore((s) => s.engines)
  const version = useStore((s) => s.version)
  const me = useStore((s) => s.device)
  const [devices, setDevices] = useState<Device[] | null>(null)
  const [keys, setKeys] = useState<OwnerKey[]>([])
  const [busy, setBusy] = useState<string | null>(null)
  const agents = useAgents()
  const phone = !!phoneScheme(prefs.theme_scheme, false)

  const load = () => store.api.call<{ devices: Device[]; keys: OwnerKey[] }>('GET', '/api/security')
    .then((r) => { setDevices(r.devices); setKeys(r.keys ?? []) })
    .catch((e) => store.toast(e.message, { error: true }))

  const addKey = async () => {
    setBusy('add-key')
    try {
      await addSecurityKey()
      store.toast('Security key added: it works in the app and in browsers')
      load()
    } catch (e) {
      store.toast(`Adding: ${(e as Error).message}`, { error: true })
    } finally {
      setBusy(null)
    }
  }

  const dropKey = async (k: OwnerKey) => {
    const with_ = (devices ?? []).filter((d) => d.key === k.id)
    const note = with_.length ? ` Devices added with it are removed too: ${with_.map((d) => d.name + (d.current ? ' (this browser)' : '')).join(', ')}.` : ''
    if (!confirm(`Remove the owner key “${k.name}”?${note}`)) return
    setBusy(k.id)
    try {
      const gone = await removeKey(k)
      if (me && gone.includes(me.id)) await store.unpair()
      else load()
    } catch (e) {
      store.toast(`Removing: ${(e as Error).message}`, { error: true })
    } finally {
      setBusy(null)
    }
  }
  useEffect(() => { load() }, [])

  const remove = async (d: Device) => {
    if (!confirm(d.current ? 'Remove this browser from Krewd? You can add it again later with your passkey.' : `Remove “${d.name}” from Krewd?`)) return
    setBusy(d.id)
    try {
      await revoke(d)
      if (d.current) await store.unpair()
      else load()
    } catch (e) {
      store.toast(`Removing: ${(e as Error).message}`, { error: true })
    } finally {
      setBusy(null)
    }
  }

  return (
    <div className="page">
      <div className="page-inner">
        <h1>Settings</h1>

        <SectionTitle text="Colours" />
        <div className="card">
          <div className="swatches">
            <button className={`swatch phone${choice.theme === 'phone' ? ' on' : ''}`} onClick={() => setTheme({ ...choice, theme: 'phone' })} title="The phone's wallpaper colours">
              <span className="swatch-dot" style={{ background: phone ? prefs.theme_scheme?.light?.primary : 'var(--outline)' }}>{choice.theme === 'phone' && <Check weight="bold" />}</span>
              <span className="small">Match phone</span>
            </button>
            {SEEDS.map((s) => (
              <button key={s.id} className={`swatch${choice.theme === s.id ? ' on' : ''}`} onClick={() => setTheme({ ...choice, theme: s.id })}>
                <span className="swatch-dot" style={{ background: s.hex }}>{choice.theme === s.id && <Check weight="bold" />}</span>
                <span className="small">{s.name}</span>
              </button>
            ))}
          </div>
          {choice.theme === 'phone' && !phone && <p className="small muted">The phone has not shared its colours yet (it does from Krewd 0.42 on, when the app opens). Until then: Mint.</p>}
          <Segments<ModeChoice> wide label="Light or dark" value={choice.mode} onChange={(mode) => setTheme({ ...choice, mode })}
            options={[{ id: 'system', label: 'Like the system' }, { id: 'light', label: 'Light' }, { id: 'dark', label: 'Dark' }]} />
          <GlassBlur />
        </div>

        <SectionTitle text="Chat" />
        <ToggleRow title="Wrap long code lines" hint="Shared with the phone" checked={prefs.code_wrap === true} onChange={(v) => store.setPref('code_wrap', v)} />

        <SectionTitle text="Chats & storage" />
        <div className="card">
          <p className="small muted">What chats take on the server, archived chats (unarchive or delete them) and deleting chats not used for a while.</p>
          <Button onClick={() => navigate('/settings/chats')}>Chats & storage</Button>
        </div>

        <SectionTitle text="Devices" />
        <div className="card list">
          {devices === null && <div className="muted">Loading…</div>}
          {devices?.map((d) => (
            <div key={d.id} className="device">
              {d.kind === 'browser' ? <BrowserIcon size={24} /> : <DeviceMobile size={24} />}
              <div className="grow col min0">
                <span className="title-s ellipsis">{d.name}{d.current && <span className="tag">this browser</span>}</span>
                <span className="small muted">{d.kind === 'browser' ? 'Browser' : 'Phone'} · added {shortAge(d.created_at)}{d.last_seen ? ` · seen ${shortAge(d.last_seen)}` : ''}</span>
              </div>
              <Button size="s" disabled={busy === d.id} onClick={() => remove(d)}><Trash /> Remove</Button>
            </div>
          ))}
          <p className="small muted">Removing a device needs your Krewd passkey: the security key, or the phone's over a QR code.</p>
          {me && <Button variant="text" className="danger-ink" onClick={async () => { if (confirm('Forget this browser here only? It stays listed in Krewd until removed there.')) await store.unpair() }}>Forget this browser here only</Button>}
        </div>

        <SectionTitle text="Owner keys" />
        <div className="card list">
          {keys.map((k) => (
            <div key={k.id} className="device">
              <Key size={24} />
              <div className="grow col min0">
                <span className="title-s ellipsis">{k.name}</span>
                <span className="small muted">{onSecurityKey(k) ? 'Passkey on a security key' : 'Phone passkey'}</span>
              </div>
              <Button size="s" disabled={busy === k.id || keys.length < 2} onClick={() => dropKey(k)}><Trash /> Remove</Button>
            </div>
          ))}
          <p className="small muted">Your owner keys approve new phones and browsers. The last one cannot be removed. A phone passkey is added in the phone app.</p>
          <Button disabled={busy === 'add-key'} onClick={addKey}><Plus /> {busy === 'add-key' ? 'Touch your security key…' : 'Add security key'}</Button>
        </div>

        <SectionTitle text="Agents" />
        <div className="card list">
          {engines.map((e) => (
            <div key={e.id} className="device">
              <CrewFace look={lookFor(e.id, engines)} state="idle" size={28} animate={false} />
              <div className="grow col min0">
                <span className="title-s">{e.name}</span>
                <span className={`small ${e.problem ? 'error-ink' : 'muted'}`}>{e.problem ?? (e.profile ? `Runs on the profile ${e.profile}` : 'Runs on its sign-in account')}</span>
              </div>
            </div>
          ))}
          {agents.agents.filter((a) => a.context_limit).map((a) => <ContextLimit key={a.engine} agent={a} onChanged={agents.changed} />)}
          <p className="small muted">Sign-ins and profiles are changed in the phone app for now.</p>
        </div>

        <SectionTitle text="Plan usage" />
        <div className="card">
          <p className="small muted">How much of each agent's subscription limits is used (5-hour, weekly), for agents on their sign-in account.</p>
          <Button onClick={() => navigate('/settings/usage')}>Plan usage</Button>
        </div>

        {!isTouch() && <>
        <SectionTitle text="Keyboard" />
        <div className="card keys">
          <div><Keys of={KEYS.find} /> Find a chat or a page</div>
          <div><Keys of={KEYS.newTask} /> New task</div>
          <div><Keys of={KEYS.send} /> Send · <Keys of={KEYS.newLine} /> New line</div>
          <div><kbd>Esc</kbd> Close a panel or picture</div>
        </div>
        </>}

        <SectionTitle text="Krewd" />
        <div className="card list">
          <div className="small muted">Server {version || '?'} · web app {__KREWD_VERSION__}{version && version !== __KREWD_VERSION__ ? ' · reload the page for the newer web app' : ''}</div>
          <Button onClick={async () => {
            if (!confirm('Restart the Krewd backend? Every running turn stops (it takes 10 to 15 s). Only for when something is stuck.')) return
            // The server then says so to every open app (ConnPill).
            await store.api.call('POST', '/api/admin/restart', { retry: false }).catch((e) => store.toast(e.message, { error: true }))
          }}>Restart Krewd backend</Button>
        </div>
      </div>
    </div>
  )
}

/** How much the glass (composer, chat title, menus) blurs what is behind it; this browser only, applied as it moves. */
function GlassBlur() {
  const [blur, setBlur] = useState(readBlur)
  return (
    <>
      <Slider title="Glass blur" hint="Composer, chat title and menus · this browser" value={blur} min={0} max={MAX_BLUR}
        format={(v) => (v === 0 ? 'Off' : `${Math.round((v / MAX_BLUR) * 100)}%`)}
        onChange={(v) => { setBlur(v); saveBlur(v) }} />
      <GlassPreview />
    </>
  )
}

/** A bit of chat under a glass title and composer, so the blur can be judged while the slider moves. */
function GlassPreview() {
  return (
    <div className="glass-preview" aria-hidden>
      <div className="glass-preview-chat">
        <div className="gp-shapes"><span /><span /><span /><span /><span /><span /></div>
        <div className="gp-bubble">Can you check the build and send me the APK?</div>
        <p>On it. The <b>release build</b> passed all <code>146 tests</code>; the APK is in your outputs folder.</p>
        <p>Next I will update the docs and the changelog, then stop the test servers.</p>
        <div className="gp-shapes"><span /><span /><span /><span /><span /><span /></div>
      </div>
      <div className="gp-glass gp-top"><span className="gp-dot" /> Glass preview</div>
      <div className="gp-glass gp-bottom">Reply…</div>
    </div>
  )
}
