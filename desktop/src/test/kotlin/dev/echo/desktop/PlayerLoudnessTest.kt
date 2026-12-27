package dev.echo.desktop

import dev.echo.player.data.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin

/** The gain a track gets for even loudness, measured in what VLC really puts out (into a file, not aloud). */
class PlayerLoudnessTest {

    private val tone: File = File.createTempFile("echo-tone-", ".wav").apply {
        val rate = 44_100
        val n = rate * 4
        val wav = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVE".toByteArray())
        wav.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        wav.put("data".toByteArray()).putInt(n * 2)
        for (i in 0 until n) wav.putShort((3_000 * sin(2 * PI * 440 * i / rate)).toInt().toShort())
        writeBytes(wav.array())
    }

    /** The level of each half second put out, in dB. */
    private fun played(during: (Player) -> Unit = {}, prepare: (Player) -> Unit): List<Double> {
        val out = File.createTempFile("echo-heard-", ".raw")
        val player = Player.create(
            vlcOptions = listOf("--aout=afile", "--audiofile-file=${out.absolutePath}", "--audiofile-format=s16", "--no-audiofile-wav"),
            resolve = { tone.absolutePath },
        )!!
        player.setRepeat(Repeat.Off)
        prepare(player)
        player.play(Track("a", "a", "a", 4, null), emptyList())
        during(player)
        val deadline = System.currentTimeMillis() + 20_000
        while (out.length() < 100_000 || player.state.value.playing || player.state.value.loading) {
            assertTrue("VLC put nothing out: ${player.state.value}, ${out.length()}", System.currentTimeMillis() < deadline)
            Thread.sleep(50)
        }
        player.release()
        val bytes = ByteBuffer.wrap(out.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val samples = ShortArray(bytes.remaining()).also { bytes.get(it) }
        return samples.toList().chunked(samples.size / 8).filter { it.size == samples.size / 8 }
            .map { part -> 10 * log10(part.sumOf { it.toDouble() * it } / part.size + 1e-9) }
    }

    @Test
    fun turnsATrackDownByExactlyAsMuchAsAskedAndOtherwiseLeavesItAlone() {
        val plain = played { }[3]
        // Only the smooth transition on: the gain is there, and changes nothing until a fade.
        assertEquals(plain, played { it.crossfadeMs = 3_000 }[3], 0.2)
        assertEquals(plain - 7, played { it.evenOut = { -7f } }[3], 0.2)
        assertEquals(plain - 7, played { it.evenOut = { -7f }; it.crossfadeMs = 3_000 }[3], 0.2)
    }
}
