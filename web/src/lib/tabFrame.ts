/**
 * A frame on a tab's socket (`/api/browser/tabs/<id>/live`, see docs/api.md "A tab's socket"): a 2-byte length, that
 * many bytes of JSON (the head), then the picture: JPEG, or WebP for the full-size frame of a still page on a slow
 * link. `n` is what the viewer confirms; `w` x `h` is the page's viewport in CSS pixels, which stays the same while
 * the picture's own size changes (smaller while the page moves, full size once still).
 */
export interface TabFrame {
  n: number
  w: number
  h: number
  view: string
  sharp: boolean
  mime: string
  picture: Uint8Array<ArrayBuffer>
}

/** Null for a message that is not a frame (too short, or its head is not JSON). */
export function parseTabFrame(data: ArrayBuffer): TabFrame | null {
  const bytes = new Uint8Array(data)
  if (bytes.length < 2) return null
  const length = (bytes[0] << 8) | bytes[1]
  if (!length || 2 + length >= bytes.length) return null
  let head: any
  try { head = JSON.parse(new TextDecoder().decode(bytes.subarray(2, 2 + length))) } catch { return null }
  if (!head || typeof head !== 'object') return null
  return {
    n: Number(head.n) || 0, w: Number(head.w) || 0, h: Number(head.h) || 0, view: String(head.view ?? 'horizontal'),
    sharp: !!head.sharp, mime: typeof head.mime === 'string' ? head.mime : 'image/jpeg',
    picture: bytes.subarray(2 + length) as Uint8Array<ArrayBuffer>,
  }
}

/**
 * The canvas a tab is drawn on keeps one size while frames of different sizes come: the page's viewport, scaled up
 * to what a full-size picture is (at most 1920 on its longer side). So the layout around it never jumps.
 */
export function canvasSize(w: number, h: number): { width: number; height: number } | null {
  if (w <= 0 || h <= 0) return null
  const scale = Math.max(1, Math.min(1920 / w, 1920 / h))
  return { width: Math.round(w * scale), height: Math.round(h * scale) }
}
