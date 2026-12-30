package dev.echo.desktop

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The buttons of the side panel that can be moved and hidden, in the order they come in until moved. */
enum class RailEntry(internal val screen: Screen) {
    Wave(Screen.Wave), Search(Screen.Search), Settings(Screen.Settings), Favorites(Screen.Favorites), Computer(Screen.Computer);

    /** "My wave" is where Echo starts and where "back" ends up, so it always has its button. */
    val canHide: Boolean get() = this != Wave

    internal val title: String
        get() = when (this) {
            Wave -> S.navWave
            Search -> S.navSearch
            Settings -> S.settings
            Favorites -> S.favorites
            Computer -> S.deviceMusic
        }
}

/** How the listener arranged the side panel. */
data class RailLayout(val order: List<RailEntry> = RailEntry.entries, val hidden: Set<RailEntry> = emptySet()) {
    fun shows(entry: RailEntry) = entry !in hidden

    fun show(entry: RailEntry, on: Boolean): RailLayout = when {
        on -> copy(hidden = hidden - entry)
        entry.canHide -> copy(hidden = hidden + entry)
        else -> this
    }

    /** [entry] takes the place of [to]; the ones between make way. */
    fun move(entry: RailEntry, to: RailEntry): RailLayout {
        val at = order.indexOf(to)
        return copy(order = order.toMutableList().apply { remove(entry); add(at, entry) })
    }

    /** "Search,-Settings,Wave…": the order, a minus before the hidden ones. */
    override fun toString() = order.joinToString(",") { if (it in hidden) "-${it.name}" else it.name }

    companion object {
        /** Whatever was saved, every button is there once: unknown names are skipped, missing ones come last. */
        fun parse(saved: String?): RailLayout {
            val known = saved.orEmpty().split(',').mapNotNull { word ->
                RailEntry.entries.find { it.name == word.trim().removePrefix("-") }?.let { it to word.trim().startsWith("-") }
            }.distinctBy { it.first }
            return RailLayout(
                order = known.map { it.first } + (RailEntry.entries - known.map { it.first }.toSet()),
                hidden = known.filter { it.second && it.first.canHide }.map { it.first }.toSet(),
            )
        }
    }
}

/** The side panel as it is now; saved by Main. */
object Rail {
    var layout by mutableStateOf(RailLayout())
}

/**
 * The movable buttons of the panel, one under another. Press one and pull: it follows the mouse
 * and the others make way; let go and it settles. A press that doesn't move stays a click.
 */
@Composable
internal fun RailEntries(shown: List<RailEntry>, slot: Dp, button: @Composable (RailEntry) -> Unit) {
    val step = with(LocalDensity.current) { slot.toPx() }
    val scope = rememberCoroutineScope()
    val shownNow by rememberUpdatedState(shown)
    /** The button in hand, and where its top is. */
    var held by remember { mutableStateOf<RailEntry?>(null) }
    var heldTop by remember { mutableFloatStateOf(0f) }
    val tops = remember { RailEntry.entries.associateWith { Animatable(shown.indexOf(it).coerceAtLeast(0) * step) } }
    val height by animateDpAsState(slot * shown.size, Motion.smooth(), label = "railHeight")
    Box(
        Modifier.fillMaxWidth().height(height).testTag("rail-entries").pointerInput(step) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (!currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                val entry = shownNow.getOrNull((down.position.y / step).toInt()) ?: return@awaitEachGesture
                // Past the slop the press is a drag; taking the movement cancels the button's click.
                val start = awaitVerticalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                    ?: return@awaitEachGesture
                val grabbedTop = tops.getValue(entry).value
                fun follow(y: Float) {
                    val list = shownNow
                    heldTop = (grabbedTop + y - down.position.y).coerceIn(0f, (list.size - 1).coerceAtLeast(0) * step)
                    val over = list.getOrNull((heldTop / step).roundToInt()) ?: return
                    if (over != entry && entry in list) Rail.layout = Rail.layout.move(entry, over)
                }
                follow(start.position.y)
                held = entry
                try {
                    drag(start.id) { change ->
                        follow(change.position.y)
                        change.consume()
                    }
                } finally {
                    // From where it was let go it glides into its place.
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        tops.getValue(entry).snapTo(heldTop)
                        held = null
                    }
                }
            }
        },
    ) {
        for (entry in shown) key(entry) {
            val inHand = held == entry
            val top = tops.getValue(entry)
            val place = shown.indexOf(entry) * step
            val seen = remember { Animatable(if (place == top.value) 1f else 0f) }
            LaunchedEffect(Unit) {
                // Back from hiding: it appears in its own place, it doesn't travel there.
                if (seen.value == 0f) {
                    top.snapTo(place)
                    seen.animateTo(1f, Motion.smooth())
                }
            }
            LaunchedEffect(place, inHand) { if (!inHand && seen.value > 0f) top.animateTo(place, Motion.smooth()) }
            val lift by animateFloatAsState(if (inHand) 1.08f else 1f, Motion.quick(), label = "railLift")
            Box(
                Modifier
                    .zIndex(if (inHand) 1f else 0f)
                    .offset { IntOffset(0, (if (held == entry) heldTop else top.value).roundToInt()) }
                    .graphicsLayer {
                        alpha = seen.value
                        scaleX = lift
                        scaleY = lift
                    },
                contentAlignment = Alignment.Center,
            ) {
                // Solid while in hand: the buttons it passes over don't show through.
                if (inHand) Box(Modifier.size(slot - 8.dp).shadow(8.dp, RoundedCornerShape(12.dp)).background(Ink.SurfaceHigh))
                button(entry)
            }
        }
    }
}

/** A right click anywhere on the panel offers which buttons to keep, so a hidden one is never lost. */
@Composable
internal fun RailMenu(files: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var at by remember { mutableStateOf<IntOffset?>(null) }
    var last by remember { mutableStateOf(IntOffset.Zero) }
    Box(
        modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type != PointerEventType.Press || !event.buttons.isSecondaryPressed) continue
                    val change = event.changes.first()
                    change.consume()
                    last = change.position.round()
                    at = last
                }
            }
        },
    ) {
        content()
        Box(Modifier.offset { last }.size(1.dp)) {
            EchoMenu(at != null, onDismiss = { at = null }) { RailMenuItems(files) { at = null } }
        }
    }
}

@Composable
private fun ColumnScope.RailMenuItems(files: Boolean, close: () -> Unit) {
    for (entry in Rail.layout.order) {
        if (!entry.canHide || entry == RailEntry.Computer && !files) continue
        val on = Rail.layout.shows(entry)
        DropdownMenuItem(
            text = { Text(entry.title, style = MaterialTheme.typography.bodyMedium) },
            // Stays open: several can be changed at once, and the panel shows each change behind it.
            onClick = { Rail.layout = Rail.layout.show(entry, !on) },
            trailingIcon = { Icon(AppIcons.Check, null, Modifier.size(18.dp).graphicsLayer { alpha = if (on) 1f else 0f }) },
            colors = MenuDefaults.itemColors(textColor = if (on) Ink.Text else Ink.Muted, trailingIconColor = Ink.Text),
            modifier = Modifier.height(36.dp).padding(horizontal = 4.dp).clip(RoundedCornerShape(8.dp)).testTag("rail-menu-${entry.name}"),
        )
    }
    if (Rail.layout != RailLayout()) {
        Hairline()
        MenuItem(S.sidebarReset, tag = "rail-menu-reset") { close(); Rail.layout = RailLayout() }
    }
}
