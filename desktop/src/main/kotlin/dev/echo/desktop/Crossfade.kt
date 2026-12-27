package dev.echo.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

/** The "smooth transition" setting: how long one track fades into the next; 0 is off. */
object TrackFade {
    /** The choices in settings, in seconds. Off by default: track endings stay as the artist made them. */
    val choices = listOf(0, 3, 6, 10)

    var seconds by mutableStateOf(0)
}

/** The "even loudness" setting (see LoudnessLevel): on until turned off. */
object EvenLoudness {
    var on by mutableStateOf(true)
}

/** The "audio quality" setting as the screen shows it, and the one choice of stream it steers. */
object SoundQuality {
    var mode by mutableStateOf(dev.echo.player.data.QualityMode.Auto)

    /** Picks the quality of every stream the app fetches; Main keeps its mode in step with [mode]. */
    val stream = dev.echo.player.data.StreamQuality()
}

/**
 * The arithmetic of a crossfade, apart from the players that do it (see [Player]).
 *
 * Both tracks play through the same Windows audio session, so VLC's volume can't tell them
 * apart: turning one down turns both down. Each player's own gain is its equalizer's preamp
 * instead, which reaches down to [FLOOR_DB] only; below that a track is simply stopped.
 * The same gain evens out how loud tracks are (see LoudnessLevel), under whatever a fade does.
 */
object CrossfadeCurve {
    /**
     * The preamp at which VLC's equalizer leaves the sound as it is. It isn't 0: the equalizer
     * takes the sound at a quarter of its level (measured: 12.0 dB quieter with everything at 0).
     */
    const val UNITY_DB = 12f
    /** VLC's limits for the preamp. */
    const val MIN_PREAMP_DB = -20f
    const val MAX_PREAMP_DB = 20f
    /** The quietest a player's own gain goes, in dB. */
    const val FLOOR_DB = MIN_PREAMP_DB - UNITY_DB
    /** A fade shorter than this sounds like a cut, not a fade: then there's none. */
    const val MIN_MS = 1_000L

    /**
     * How loud the outgoing and the incoming track are at [progress] (0..1) into the fade.
     * Equal power: the two together sound as loud as one all the way through, where a
     * straight line would dip in the middle.
     */
    fun gains(progress: Float): Pair<Float, Float> {
        val p = progress.coerceIn(0f, 1f) * (PI / 2).toFloat()
        return cos(p) to sin(p)
    }

    /** The preamp that changes the sound by [db] (0: as it is), within what VLC takes. */
    fun preamp(db: Float): Float = (UNITY_DB + db).coerceIn(MIN_PREAMP_DB, MAX_PREAMP_DB)

    /** [gain] (0..1) in dB, no lower than [FLOOR_DB]. */
    fun gainDb(gain: Float): Float =
        if (gain <= 0f) FLOOR_DB else (20 * log10(gain.coerceAtMost(1f))).coerceIn(FLOOR_DB, 0f)

    /**
     * How long the fade from a track of [outMs] into one of [inMs] lasts with [settingMs] set;
     * 0: none. Short tracks get a shorter fade, at most half of either, so neither is mostly
     * fading; an unknown length (0) doesn't limit it.
     */
    fun lengthMs(settingMs: Long, outMs: Long, inMs: Long): Long {
        if (settingMs <= 0 || outMs <= 0) return 0
        var ms = minOf(settingMs, outMs / 2)
        if (inMs > 0) ms = minOf(ms, inMs / 2)
        return if (ms < MIN_MS) 0 else ms
    }

    /** Where in a track of [outMs] a fade of [fadeMs] begins. */
    fun startAtMs(outMs: Long, fadeMs: Long): Long = (outMs - fadeMs).coerceAtLeast(0)
}
