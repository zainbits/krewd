package app.krewd.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.krewd.constants.ShellDimensions
import io.github.zainbits.cohesion.GlassBackdrop
import io.github.zainbits.cohesion.GlassStyle
import io.github.zainbits.cohesion.LocalGlassStyle
import io.github.zainbits.cohesion.glassPullContent
import io.github.zainbits.cohesion.glassPullGesture
import io.github.zainbits.cohesion.rememberGlassPullState
import io.github.zainbits.vitreous.GlassGroup
import io.github.zainbits.vitreous.GlassIconButton
import io.github.zainbits.vitreous.GlassShape
import io.github.zainbits.vitreous.GlassSurface

/*
 * Krewd's floating pills, buttons and panels, in one place, so every screen has the same liquid feel (Cohesion
 * through Vitreous). There is one version of each piece; it draws one of two ways:
 *  - Glass: the glass switch is on, the caller asked for glass and the screen has content behind it
 *    ([LocalKrewdBackdrop]): liquid glass that stretches under the finger and merges with its neighbours.
 *  - Flat: anything else (the switch off, battery saver or heat, or nothing worth seeing through): the same piece
 *    in a solid colour. It still stretches, bounces and merges; only the offscreen glass pass is gone, which is
 *    where the power goes.
 */

/** How strongly a [KrewdPill]'s glassTint colours its glass (a selected browser tab). */
private const val GLASS_TINT_ALPHA = 0.55f

/** The content glass on this screen shows (the tab screens, a routine's page, a picture); null = nothing. */
val LocalKrewdBackdrop = compositionLocalOf<GlassBackdrop?> { null }

private enum class Look { Glass, Flat }

/** Set inside a [LiquidRow], whose look its pieces share. */
private val LocalRowLook = compositionLocalOf<Look?> { null }

@Composable
private fun look(glass: Boolean): Look {
    LocalRowLook.current?.let { return it }
    return if (glass && LocalKrewdGlass.current.on && LocalKrewdBackdrop.current != null) Look.Glass else Look.Flat
}

@Composable
private fun flatStyle(color: Color = Color.Unspecified): GlassStyle {
    val fill = if (color.isSpecified) color else MaterialTheme.colorScheme.surfaceContainerHigh
    return remember(fill) { GlassStyle(solidColor = fill) }
}

/**
 * Pills side by side that act as one liquid bar: in glass or flat they draw in one pass, and pulling one into
 * its neighbour (or pieces closer than half of [merge]) flows them together, like the chat's back button and
 * title. Put [KrewdPill]s and [KrewdIconPill]s inside.
 */
@Composable
fun LiquidRow(
    modifier: Modifier = Modifier,
    glass: Boolean = true,
    merge: Dp = 10.dp,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(8.dp),
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable RowScope.() -> Unit,
) {
    val look = look(glass)
    val style = if (look == Look.Glass) LocalGlassStyle.current else flatStyle()
    GlassGroup(
        backdrop = if (look == Look.Glass) LocalKrewdBackdrop.current else null,
        modifier = modifier,
        style = style,
        merge = merge,
    ) { group ->
        CompositionLocalProvider(LocalRowLook provides look) {
            Row(group, horizontalArrangement, verticalAlignment, content)
        }
    }
}

/**
 * A floating capsule (a page title, a status chip, a URL bar, a browser tab). It stretches under the finger in
 * glass and flat; with [onClick] a press released over it is a click, with [onLongClick] a press held still.
 * In a scrolling row give its [scrollAxis], so a drag along the row scrolls it. Content colour: the theme's
 * (the glass tint keeps it readable over anything).
 */
@Composable
fun KrewdPill(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    glass: Boolean = true,
    height: Dp = ShellDimensions.TITLE_PILL_HEIGHT,
    color: Color = Color.Unspecified,
    contentColor: Color = Color.Unspecified,
    contentAlignment: Alignment = Alignment.CenterStart,
    onLongClick: (() -> Unit)? = null,
    scrollAxis: Orientation? = null,
    glassTint: Color = Color.Unspecified,
    content: @Composable BoxScope.() -> Unit,
) {
    val look = look(glass)
    val ink = if (contentColor.isSpecified) contentColor else MaterialTheme.colorScheme.onSurface
    CompositionLocalProvider(LocalContentColor provides ink) {
        GlassSurface(
            backdrop = if (look == Look.Glass) LocalKrewdBackdrop.current else null,
            modifier = modifier.height(height),
            shape = GlassShape.Capsule,
            style = if (look != Look.Glass) flatStyle(color)
            else if (glassTint.isSpecified) LocalGlassStyle.current.let { it.copy(tint = glassTint, tintAlpha = maxOf(it.tintAlpha, GLASS_TINT_ALPHA)) }
            else LocalGlassStyle.current,
            contentAlignment = contentAlignment,
            elastic = true,
            onClick = onClick,
            enabled = enabled,
            onLongClick = onLongClick,
            scrollAxis = scrollAxis,
            content = content,
        )
    }
}

/** A round floating button with an icon: glass or flat it swells, stretches toward the finger and wobbles back. */
@Composable
fun KrewdIconPill(
    onClick: () -> Unit,
    @DrawableRes icon: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    glass: Boolean = true,
    size: Dp = ShellDimensions.TITLE_PILL_HEIGHT,
    iconSize: Dp = 24.dp,
    color: Color = Color.Unspecified,
    contentColor: Color = Color.Unspecified,
) {
    val look = look(glass)
    val iconContent: @Composable () -> Unit = {
        val ink = if (contentColor.isSpecified) contentColor else LocalContentColor.current
        Icon(painterResource(icon), contentDescription = null, tint = if (enabled) ink else ink.copy(alpha = 0.38f), modifier = Modifier.size(iconSize))
    }
    val ink = if (contentColor.isSpecified) contentColor else MaterialTheme.colorScheme.onSurface
    CompositionLocalProvider(LocalContentColor provides ink) {
        GlassIconButton(
            onClick = onClick,
            backdrop = if (look == Look.Glass) LocalKrewdBackdrop.current else null,
            contentDescription = contentDescription,
            modifier = modifier,
            size = size,
            enabled = enabled,
            style = if (look == Look.Glass) LocalGlassStyle.current else flatStyle(color),
            icon = iconContent,
        )
    }
}

/**
 * An icon button with no shape of its own (the composer's attach button): the icon itself swells and stretches
 * toward the finger like the glass pieces.
 */
@Composable
fun StretchIconButton(
    onClick: () -> Unit,
    @DrawableRes icon: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** Drawn in the accent colour (a mode that is on, such as voice mode). */
    active: Boolean = false,
) {
    val tint = if (active) MaterialTheme.colorScheme.primary else androidx.compose.material3.LocalContentColor.current
    val pull = rememberGlassPullState()
    Box(
        modifier
            .size(48.dp)
            .glassPullGesture(pull, enabled, onTap = onClick)
            .semantics {
                role = Role.Button
                if (contentDescription != null) this.contentDescription = contentDescription
                if (enabled) this.onClick(label = null) { onClick(); true }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.matchParentSize().glassPullContent(pull), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), contentDescription = null, tint = tint)
        }
    }
}

/**
 * A floating panel or card (the composer, the chat's title, a sheet, a menu, a small card): liquid glass over
 * [backdrop] while the glass is on, else the same panel drawn flat in [color] (the theme's surface container by
 * default), with no offscreen pass. Its shape, stretch ([elastic]) and clicks are the same either way. [glassStyle]
 * overrides the glass's look (a card that needs more tint to read); inside a glass group the group's look wins.
 */
@Composable
fun KrewdPanel(
    backdrop: GlassBackdrop?,
    shape: GlassShape,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    glassStyle: GlassStyle? = null,
    elastic: Boolean = false,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    clipContent: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val glass = if (LocalKrewdGlass.current.on) backdrop else null
    GlassSurface(
        backdrop = glass,
        modifier = modifier,
        shape = shape,
        style = if (glass != null) glassStyle ?: LocalGlassStyle.current else flatStyle(color),
        elastic = elastic,
        onClick = onClick,
        enabled = enabled,
        onLongClick = onLongClick,
        clipContent = clipContent,
        content = content,
    )
}
