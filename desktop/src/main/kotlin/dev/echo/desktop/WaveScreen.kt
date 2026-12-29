package dev.echo.desktop

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.ui.platform.testTag
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.echo.player.data.Track
import kotlinx.coroutines.delay

/** What the "My wave" card shows. */
enum class WaveStatus { Idle, Loading, Playing, Paused }

/**
 * The picked look of the wave (see WaveArt.kt): calm at rest, bursting when the music starts, then
 * moving with the track's own [levels] at the moment playing now.
 */
@Composable
private fun WavePicture(
    sounding: Boolean,
    positionMs: Long,
    levels: Levels?,
    modifier: Modifier = Modifier,
) {
    val motion = remember { WaveMotion(sounding) }
    val art = remember(Graphics.lite) { WaveArt(Graphics.lite) }
    // Frame time, so the picture is redrawn while it moves.
    var now by remember { mutableLongStateOf(0L) }
    val playing by rememberUpdatedState(sounding)
    val heard by rememberUpdatedState(levels)
    val clock = rememberPlaybackClock(positionMs, sounding)
    val onScreen = LocalOnScreen.current
    LaunchedEffect(onScreen) {
        // Minimized or in the tray: no frames at all until the window is back.
        if (!onScreen) return@LaunchedEffect
        var last = 0L
        while (true) {
            // Paused under test, like every endless animation.
            withInfiniteAnimationFrameNanos { frame ->
                val dt = if (last == 0L) 0f else ((frame - last) / 1_000_000_000f).coerceAtMost(0.1f)
                last = frame
                val ms = clock(System.nanoTime())
                motion.step(dt, playing, heard?.let { l -> { band -> l.at(ms, band) } })
                now = frame
            }
            // Music gets every other screen refresh; at rest it's slow enough for about 30 a
            // second, and the window can sleep in between.
            val music = playing || motion.music > 0f
            delay(
                when {
                    Graphics.lite -> if (music) MUSIC_FRAME_GAP_LITE_MS else FRAME_GAP_LITE_MS
                    else -> if (music) MUSIC_FRAME_GAP_MS else FRAME_GAP_MS
                },
            )
        }
    }
    val look = WaveStyle.look
    // Clipped, so the burst leaves through the edges instead of crossing the text.
    Canvas(modifier.clipToBounds().testTag("wave-picture")) {
        @Suppress("UNUSED_EXPRESSION") now
        with(art) { draw(look, motion, Ink.Accent, Ink.palette.light, Ink.Raised) }
    }
}

/**
 * Where the track is right now, between the player's reports: it tells the time a few times a
 * second, the bars need it every frame. Counts on from the last report while [running].
 */
@Composable
private fun rememberPlaybackClock(positionMs: Long, running: Boolean): (nowNanos: Long) -> Long {
    val at = remember { longArrayOf(0L, 0L) } // position, and when it was reported
    if (at[0] != positionMs) {
        at[0] = positionMs
        at[1] = System.nanoTime()
    }
    val isRunning by rememberUpdatedState(running)
    return { nowNanos ->
        if (!isRunning || at[1] == 0L) at[0]
        else at[0] + ((nowNanos - at[1]) / 1_000_000).coerceIn(0L, MAX_EXTRAPOLATE_MS)
    }
}

private const val FRAME_GAP_MS = 25L // plus the wait for the next screen refresh, ~1/30 s
private const val MUSIC_FRAME_GAP_MS = 4L // ~1/50 s and up
// Light graphics: ~20 a second at rest, ~30 with music.
private const val FRAME_GAP_LITE_MS = 45L
private const val MUSIC_FRAME_GAP_LITE_MS = 28L
/** The player reports at least this often; past it, the clock waits for the next report. */
private const val MAX_EXTRAPOLATE_MS = 600L

@Composable
fun WaveScreen(
    status: WaveStatus,
    message: String?,
    onStart: () -> Unit,
    onToggle: () -> Unit,
    recent: List<Track>,
    onPlayRecent: (Track, List<Track>) -> Unit,
    bottomInset: androidx.compose.ui.unit.Dp = 0.dp,
    sounding: Boolean = false,
    positionMs: Long = 0L,
    levels: Levels? = null,
    showHint: Boolean = true,
    /** "Your mixes", under the wave card (see Mixes.kt). */
    mixes: @Composable () -> Unit = {},
) {
    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .smoothWheel(scroll)
                .verticalScroll(scroll)
                .padding(start = PagePadding, end = PagePadding, bottom = bottomInset + 32.dp),
        ) {
            Column(Modifier.widthIn(max = PageMaxWidth)) {
                Spacer(Modifier.height(32.dp))
                WaveCard(status, onStart, onToggle, sounding, positionMs, levels, showHint)
                message?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = Ink.Muted, modifier = Modifier.padding(top = 16.dp))
                }

            }

            mixes()

            if (recent.isNotEmpty()) {
                SectionTitle(S.recently)
                val row = rememberLazyListState()
                // Grab a cover and pull the row along; let go and it coasts.
                LazyRow(
                    Modifier.dragToScroll(row).testTag("recent-row"),
                    state = row,
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    contentPadding = PaddingValues(end = 8.dp),
                ) {
                    items(recent, key = { it.id }) { track -> RecentTile(track) { onPlayRecent(track, recent) } }
                }
                GlassScrollbar(rememberScrollbarAdapter(row), Modifier.padding(top = 6.dp), vertical = false, tag = "recent-scrollbar")
            }

        }
        PageScrollbar(rememberScrollbarAdapter(scroll), bottomInset)
    }
}

/** The hero: a picture that lives with the music, what the wave is, one action. */
@Composable
private fun WaveCard(
    status: WaveStatus,
    onStart: () -> Unit,
    onToggle: () -> Unit,
    sounding: Boolean,
    positionMs: Long,
    levels: Levels?,
    showHint: Boolean,
) {
    val shape = RoundedCornerShape(24.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Ink.Raised)
            .border(0.75.dp, Ink.Hairline, shape),
    ) {
        WavePicture(
            sounding = sounding,
            positionMs = positionMs,
            levels = levels,
            modifier = Modifier.fillMaxWidth().height(240.dp),
        )
        Column(Modifier.padding(start = 32.dp, end = 32.dp, bottom = 32.dp)) {
            Text(S.myWave, style = MaterialTheme.typography.headlineLarge, color = Ink.Text)
            // How the wave works, for the first few launches; after that it's known.
            if (showHint) {
                Spacer(Modifier.height(8.dp))
                Text(
                    S.waveHint,
                    style = MaterialTheme.typography.bodyLarge,
                    color = Ink.Muted,
                    modifier = Modifier.widthIn(max = 640.dp),
                )
            }
            Spacer(Modifier.height(24.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // One button that changes, not four in turn: its triangle parts into the bars of pause.
                CapsuleButton(
                    when (status) {
                        WaveStatus.Idle -> S.listen
                        WaveStatus.Loading -> S.picking
                        WaveStatus.Playing -> S.pause
                        WaveStatus.Paused -> S.resume
                    },
                    if (status == WaveStatus.Playing) AppIcons.Pause else AppIcons.Play,
                    primary = true,
                    enabled = status != WaveStatus.Loading,
                    live = true,
                    onClick = if (status == WaveStatus.Idle) onStart else onToggle,
                )
                when (status) {
                    WaveStatus.Idle -> Unit
                    WaveStatus.Loading -> {
                        Spacer(Modifier.width(8.dp))
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Ink.Muted)
                    }
                    WaveStatus.Playing, WaveStatus.Paused -> CapsuleButton(S.again, onClick = onStart)
                }
            }
        }
    }
}

/** A cover with its title; under the mouse a play disc rises in the corner. */
@Composable
private fun RecentTile(track: Track, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val hovered = source.hovered()
    Column(Modifier.width(168.dp).tappable(pressed = 0.97f, source = source, onClick = onClick)) {
        Box {
            Artwork(track.thumbnail, 168.dp, corner = 12.dp)
            PlayDisc(hovered, Modifier.align(Alignment.BottomEnd).padding(10.dp))
        }
        Spacer(Modifier.height(10.dp))
        Text(
            track.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = Ink.Text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            track.artist,
            style = MaterialTheme.typography.bodySmall,
            color = Ink.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The play disc that rises over a cover under the mouse. */
@Composable
private fun PlayDisc(visible: Boolean, modifier: Modifier) {
    AnimatedVisibility(
        visible,
        modifier = modifier,
        enter = fadeIn(Motion.quick()) + scaleIn(Motion.lively(), initialScale = 0.7f),
        exit = fadeOut(Motion.quick()) + scaleOut(Motion.quick(), targetScale = 0.7f),
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(Ink.Text), contentAlignment = Alignment.Center) {
            Icon(AppIcons.Play, null, Modifier.size(22.dp), tint = Ink.Background)
        }
    }
}
