/**
 * The + menu's Camera: this computer's camera in a dialog. Take a photo, look at it, then use it (it is attached
 * like a picked file) or take another. The camera is switched off as soon as the dialog closes or the photo is taken.
 */
import { useEffect, useRef, useState } from 'react'
import { Camera, ArrowCounterClockwise, Check } from '@phosphor-icons/react'
import { Button, Dialog } from './kit'

export function CameraDialog({ onClose, onPhoto }: { onClose: () => void; onPhoto: (file: File) => void }) {
  const video = useRef<HTMLVideoElement>(null)
  const stream = useRef<MediaStream | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [ready, setReady] = useState(false)
  const [shot, setShot] = useState<{ blob: Blob; url: string } | null>(null)

  const stop = () => { stream.current?.getTracks().forEach((t) => t.stop()); stream.current = null; setReady(false) }
  const start = async () => {
    setError(null)
    if (!navigator.mediaDevices?.getUserMedia) { setError('This browser cannot use a camera here.'); return }
    try {
      const s = await navigator.mediaDevices.getUserMedia({ video: { width: { ideal: 1920 }, height: { ideal: 1080 } }, audio: false })
      stream.current = s
      if (video.current) { video.current.srcObject = s; await video.current.play().catch(() => undefined) }
      setReady(true)
    } catch (e) {
      const name = (e as DOMException).name
      setError(name === 'NotAllowedError' ? 'Camera access is blocked: allow it for this site in the browser, then try again.'
        : name === 'NotFoundError' ? 'No camera found on this computer.' : `The camera did not start (${(e as Error).message}).`)
    }
  }
  useEffect(() => { void start(); return stop }, []) // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => () => { if (shot) URL.revokeObjectURL(shot.url) }, [shot])

  const take = () => {
    const v = video.current
    if (!v || !v.videoWidth) return
    const canvas = document.createElement('canvas')
    canvas.width = v.videoWidth
    canvas.height = v.videoHeight
    canvas.getContext('2d')!.drawImage(v, 0, 0)
    canvas.toBlob((blob) => {
      if (!blob) return setError('The photo could not be made.')
      stop()
      setShot({ blob, url: URL.createObjectURL(blob) })
    }, 'image/jpeg', 0.92)
  }
  const retake = () => { setShot(null); void start() }
  const use = () => {
    if (!shot) return
    const stamp = new Date().toISOString().slice(0, 19).replace(/[-:]/g, '').replace('T', '-')
    onPhoto(new File([shot.blob], `photo-${stamp}.jpg`, { type: 'image/jpeg' }))
  }

  return (
    <Dialog title="Camera" onClose={onClose} className="camera">
      <div className="camera-view">
        {shot ? <img src={shot.url} alt="The photo" /> : <video ref={video} playsInline muted />}
        {!ready && !shot && !error && <span className="muted">Starting the camera…</span>}
        {error && <div className="notice error">{error}</div>}
      </div>
      <div className="actions">
        {shot ? (
          <>
            <Button variant="text" icon={<ArrowCounterClockwise />} onClick={retake}>Retake</Button>
            <Button variant="primary" icon={<Check weight="bold" />} onClick={use}>Use photo</Button>
          </>
        ) : error ? (
          <Button onClick={() => void start()}>Try again</Button>
        ) : (
          <Button variant="primary" icon={<Camera />} disabled={!ready} onClick={take}>Take photo</Button>
        )}
      </div>
    </Dialog>
  )
}
