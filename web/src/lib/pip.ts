/**
 * The picture-in-picture folded into a tab at the chat's edge: which side a drag folds it to, and what a chat shows.
 * The app's data/Pip.kt has the same rules and test cases: change both.
 */

/** Folded once this much of it is past the edge, or the pointer is this near the edge (and went that way). */
export const FOLD_PAST = 40
export const FOLD_NEAR = 20
/** How far towards the edge a drag that began near it has to go: picking the view up there does not fold it. */
export const FOLD_TRAVEL = 16

export type Side = 'left' | 'right'

/** The side the view belongs to: the half its middle is in. */
export const sideOf = (left: number, width: number, room: number): Side => (left + width / 2 > room / 2 ? 'right' : 'left')

/**
 * Whether letting go here folds the view. [left] and [width]: the view in a chat [room] wide; [pointer]: the finger or
 * mouse in it (past its edges too); [moved]: how far the drag has gone, right is more.
 */
export function folds(left: number, width: number, room: number, pointer: number, moved: number): boolean {
  if (sideOf(left, width, room) === 'right') return left + width - room > FOLD_PAST || (pointer > room - FOLD_NEAR && moved > FOLD_TRAVEL)
  return -left > FOLD_PAST || (pointer < FOLD_NEAR && moved < -FOLD_TRAVEL)
}

/** A folded view: the turn it was folded in (`browser_view.key`), its side, and how high its middle was in the chat. */
export interface Fold { key: string; side: Side; y: number }

/** The tab a chat shows over it, live or [folded] at an edge; undefined: neither. */
export interface PipState { tab: string; folded: Fold | null }

/** What the chat shows: the server's view, folded while the owner's fold is of the same turn. Nothing for a closed tab. */
export function pipOf(view: { tab: string; key: string } | null | undefined, fold: Fold | undefined, gone: string[]): PipState | undefined {
  if (!view || gone.includes(view.tab)) return undefined
  return { tab: view.tab, folded: fold?.key === view.key ? fold : null }
}
