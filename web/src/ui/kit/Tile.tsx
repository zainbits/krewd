/** A square picture tile (an image about to be sent): click opens it, the x removes it. */
import { X } from '@phosphor-icons/react'

export function Tile({ src, name, title, onOpen, onRemove }: { src: string; name: string; title?: string; onOpen: () => void; onRemove?: () => void }) {
  return (
    <span className="tile" title={title ?? name}>
      <button type="button" className="tile-open" onClick={onOpen} aria-label={`Open ${name}`}><img src={src} alt={name} /></button>
      {onRemove && <button type="button" className="tile-x" title="Remove" aria-label={`Remove ${name}`} onClick={onRemove}><X weight="bold" /></button>}
    </span>
  )
}
