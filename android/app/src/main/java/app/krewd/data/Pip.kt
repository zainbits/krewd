package app.krewd.data

/*
 * The picture-in-picture of a chat, folded into a tab at the chat's edge or not: which side a drag folds it to, and
 * what a chat shows. The web's lib/pip.ts has the same rules and test cases: change both.
 */

/** Folded once this much of it (dp) is past the edge, or the finger is this near the edge (and went that way). */
const val FOLD_PAST = 40f
const val FOLD_NEAR = 20f

/** How far towards the edge a drag that began near it has to go: picking the view up there does not fold it. */
const val FOLD_TRAVEL = 16f

/** The view belongs to the right side: its middle is in that half. */
fun pipOnRight(left: Float, width: Float, room: Float): Boolean = left + width / 2 > room / 2

/**
 * Whether letting go here folds the view (all dp). [left] and [width]: the view in a chat [room] wide; [finger]: where
 * the finger is in it; [moved]: how far the drag has gone, right is more.
 */
fun pipFolds(left: Float, width: Float, room: Float, finger: Float, moved: Float): Boolean =
    if (pipOnRight(left, width, room)) left + width - room > FOLD_PAST || (finger > room - FOLD_NEAR && moved > FOLD_TRAVEL)
    else -left > FOLD_PAST || (finger < FOLD_NEAR && moved < -FOLD_TRAVEL)

/**
 * A folded view: the turn it was folded in ([BrowserView.key]; null: the chat had no view of its agent's then), its
 * side, and how high its middle was on the screen (px).
 */
data class PipFold(val key: String?, val right: Boolean, val y: Float)

/** The tab a chat shows over it, live or [folded] at an edge. */
data class Pip(val tab: String, val folded: PipFold? = null)

/** The owner folded the view, and a later turn has browsed since: the fold (and a tab picked by hand with it) is over. */
fun foldOver(view: BrowserView?, fold: PipFold?): Boolean = fold != null && view != null && view.key != fold.key

/**
 * What a chat shows as picture-in-picture: the tab the owner [picked] by hand, else the agent's [view]; folded while
 * the owner's [fold] lasts, which is until a later turn browses (then the agent's tab opens, also over a folded pick).
 * Never a tab the live view found closed ([gone]).
 */
fun pipOf(view: BrowserView?, picked: String?, fold: PipFold?, gone: Set<String>): Pip? {
    val over = foldOver(view, fold)
    val tab = picked?.takeUnless { over } ?: view?.tab ?: return null
    if (tab in gone) return null
    // A fold of the agent's view goes with it; one of a picked tab stays until that tab closes.
    return Pip(tab, fold?.takeUnless { over })
}
