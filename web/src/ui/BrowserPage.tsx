/**
 * The agents' browser, first version: every open tab with a still of it, refreshed while you look, and which chat is
 * using it. Live view with mouse and keyboard comes in the next version (use the phone's Browser tab meanwhile).
 */
import { useEffect, useState } from 'react'
import { store, useStore } from '../lib/store'
import { navigate } from './nav'
import { Button } from './kit'

interface Tab { id: string; title: string; url: string; browser?: string; session_id?: string | null; agent_active?: boolean }

function Still({ id }: { id: string }) {
  const [src, setSrc] = useState<string | null>(null)
  useEffect(() => {
    let live = true
    let last: string | null = null
    const load = async () => {
      if (document.visibilityState !== 'visible') return
      try {
        const u = await store.blobUrl(`/api/browser/tabs/${encodeURIComponent(id)}/snapshot?width=640`)
        if (!live) return URL.revokeObjectURL(u)
        if (last) URL.revokeObjectURL(last)
        last = u
        setSrc(u)
      } catch { /* a tab that is gone or gives no picture keeps its last still */ }
    }
    load()
    const t = setInterval(load, 4000)
    return () => { live = false; clearInterval(t); if (last) URL.revokeObjectURL(last) }
  }, [id])
  return src ? <img src={src} alt="" /> : <div className="muted small">No picture yet</div>
}

export function BrowserPage() {
  const sessions = useStore((s) => s.sessions)
  const [tabs, setTabs] = useState<Tab[] | null>(null)
  const [reason, setReason] = useState<string | null>(null)
  useEffect(() => {
    let live = true
    const load = () => store.api.call<{ available: boolean; reason?: string; tabs: Tab[] }>('GET', '/api/browser/tabs')
      .then((r) => { if (live) { setTabs(r.tabs); setReason(r.available ? null : r.reason ?? 'The browser is not running') } })
      .catch((e) => live && setReason(e.message))
    load()
    const t = setInterval(load, 5000)
    return () => { live = false; clearInterval(t) }
  }, [])
  return (
    <div className="page">
      <div className="page-inner wide">
        <h1>Browser</h1>
        <p className="muted">The agents' Brave on the server. Watching and steering it live with the mouse and keyboard comes in the next version; for now, use the phone's Browser tab for that.</p>
        {reason && <div className="notice error">{reason}</div>}
        <div className="tab-grid">
          {(tabs ?? []).map((t) => {
            const chat = sessions.find((s) => s.id === t.session_id)
            return (
              <div key={t.id} className="tab-card">
                <div className="tab-pic"><Still id={t.id} />{t.agent_active && <span className="live-tag"><span className="dot" />AGENT</span>}</div>
                <div className="title-s ellipsis">{t.title || t.url}</div>
                <div className="small muted ellipsis">{t.url}{t.browser && t.browser !== 'main' ? ` · ${t.browser}'s browser` : ''}</div>
                {chat && <Button variant="text" size="s" onClick={() => navigate(`/chat/${chat.id}`)}>Used by: {chat.title}</Button>}
              </div>
            )
          })}
        </div>
        {tabs && tabs.length === 0 && !reason && <p className="muted">No tabs open.</p>}
      </div>
    </div>
  )
}
