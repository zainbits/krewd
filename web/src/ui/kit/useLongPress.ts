/** Holding a finger on something, or a right click, opens its menu (iOS sends no contextmenu event for a hold). */
import { useRef, type MouseEvent, type TouchEvent } from 'react'

export function useLongPress(open: () => void) {
  const s = useRef<{ timer?: ReturnType<typeof setTimeout>; x: number; y: number; held: boolean }>({ x: 0, y: 0, held: false }).current
  const stop = () => clearTimeout(s.timer)
  return {
    onTouchStart: (e: TouchEvent) => {
      stop()
      s.held = false
      if (e.touches.length !== 1) return
      s.x = e.touches[0].clientX
      s.y = e.touches[0].clientY
      s.timer = setTimeout(() => { s.held = true; navigator.vibrate?.(10); open() }, 480)
    },
    onTouchMove: (e: TouchEvent) => { if (Math.hypot(e.touches[0].clientX - s.x, e.touches[0].clientY - s.y) > 10) stop() },
    // After a hold, letting go is not a tap on the thing.
    onTouchEnd: (e: TouchEvent) => { stop(); if (s.held && e.cancelable) e.preventDefault() },
    onTouchCancel: stop,
    // A mouse has no touch to clear the last hold: without this a second right click does nothing.
    onMouseDown: () => { s.held = false },
    onContextMenu: (e: MouseEvent) => { e.preventDefault(); stop(); if (!s.held) { s.held = true; open() } },
  }
}
