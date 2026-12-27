/**
 * A chat's files (ui/ChatFiles.tsx, docs/api.md `GET /api/sessions/{id}/files`): what a tile and a row say, and where
 * the tiles of the grid go. The app's data/ChatFiles.kt has the same words and test cases: change both.
 */
import type { FileRef } from './models'

export interface ChatFile extends FileRef {
  size: number
  /** When the chat last named or wrote it. */
  at: string
  /** A reply named it; else Krewd found it by the chat's own work. */
  named: boolean
  /** Changes with the file, so its small copy can be kept. */
  version: string
  /** Below the shared folder; "" at its top. */
  folder: string
  width?: number
  height?: number
  /** A text file's first words. */
  peek?: string
}
export interface ChatFileList { files: ChatFile[]; total: number }

export type FileKind = 'picture' | 'video' | 'sound' | 'app' | 'pdf' | 'page' | 'table' | 'archive' | 'text' | 'other'

const KINDS: [FileKind, string][] = [
  ['picture', 'png jpg jpeg gif webp avif bmp svg heic'],
  ['video', 'mp4 mov mkv webm avi m4v'],
  ['sound', 'mp3 wav ogg m4a flac aac opus'],
  ['app', 'apk aab ipa exe msi deb rpm appimage dmg'],
  ['pdf', 'pdf'],
  ['page', 'html htm xhtml'],
  ['table', 'csv tsv xlsx xls ods'],
  ['archive', 'zip gz tgz tar xz 7z rar zst'],
  ['text', 'md markdown txt log json yaml yml toml xml srt vtt doc docx odt rtf patch diff'],
]
const extOf = (name: string) => /[^.]\.([A-Za-z0-9]{1,10})$/.exec(name)?.[1] ?? ''

export function fileKind(name: string): FileKind {
  const ext = extOf(name).toLowerCase()
  return KINDS.find(([, all]) => ext && all.split(' ').includes(ext))?.[0] ?? 'other'
}

/** "APK", "PNG"; "File" without an extension. */
export const typeName = (name: string) => extOf(name).toUpperCase() || 'File'

/** A picture tile's height for its width: the picture's own shape, but a very long or flat one is cut. */
export const tileShape = (f: { width?: number; height?: number }) =>
  f.width && f.height ? Math.min(1.8, Math.max(0.45, f.height / f.width)) : 1

/** Masonry: each tile, in order, goes to the column that is shortest so far. [heights] in column widths. */
export function masonry(heights: number[], columns: number): number[][] {
  const out: number[][] = Array.from({ length: Math.max(1, columns) }, () => [])
  const tall = out.map(() => 0)
  heights.forEach((h, i) => {
    let to = 0
    for (let c = 1; c < tall.length; c++) if (tall[c] < tall[to] - 0.01) to = c
    out[to].push(i)
    tall[to] += h
  })
  return out
}

/** "1 file", "12 files", "the newest 500 of 730 files". */
export const countWords = (shown: number, total: number) =>
  total > shown ? `the newest ${shown} of ${total} files` : total === 1 ? '1 file' : `${total} files`
