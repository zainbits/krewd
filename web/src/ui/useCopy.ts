import { useEffect, useState } from 'react'
import { store } from '../lib/store'

/** Copies text, and says so for a moment: `[copied, copy]`. */
export function useCopy(): [copied: boolean, copy: (text: string) => void] {
  const [copied, setCopied] = useState(false)
  useEffect(() => {
    if (!copied) return
    const t = setTimeout(() => setCopied(false), 1500)
    return () => clearTimeout(t)
  }, [copied])
  const copy = (text: string) => {
    navigator.clipboard.writeText(text).then(() => setCopied(true)).catch((e) => {
      console.warn('copy failed', e)
      store.toast('Could not copy', { error: true })
    })
  }
  return [copied, copy]
}
