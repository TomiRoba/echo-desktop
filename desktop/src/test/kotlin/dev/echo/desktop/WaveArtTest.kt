package dev.echo.desktop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.jetbrains.skia.Image
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The pictures of the "My wave" card: how they follow the sound, and how they look. */
class WaveArtTest {
    private fun WaveMotion.run(seconds: Float, sounding: Boolean, levels: ((Int) -> Float)?) =
        repeat((seconds * 60).toInt()) { step(1 / 60f, sounding, levels) }

    @Test
    fun `a beat stands out, an even hum does not`() {
        val m = WaveMotion(true)
        m.run(3f, true) { 0.8f }
        assertTrue("hum ${m.kick}", m.kick < 0.05f)
        m.run(0.4f, true) { 0.2f }
        m.run(0.07f, true) { 0.9f }
        assertTrue("beat ${m.kick}", m.kick > 0.6f)
        m.run(0.6f, true) { 0.2f }
        assertTrue("after ${m.kick}", m.kick < 0.1f)
    }

    @Test
    fun `it bursts on a start, not on opening the page or a short wait for the network`() {
        val m = WaveMotion(true)
        m.run(1f, true) { 0.5f }
        assertEquals(1f, m.music, 0f)
        assertTrue(m.since >= WaveMotion.LONG_AGO)
        m.run(0.4f, false, null)
        m.run(0.2f, true) { 0.5f }
        assertTrue(m.since >= WaveMotion.LONG_AGO)
        m.run(2f, false, null)
        assertEquals(0f, m.music, 0f)
        m.run(0.5f, true) { 0.5f }
        assertEquals(0.5f, m.since, 0.05f)
    }

    @Test
    fun `a saved look comes back, an unknown one is the star`() {
        for (look in WaveLook.entries) assertEquals(look, WaveLook.of(look.name))
        assertEquals(WaveLook.Nova, WaveLook.of(null))
        assertEquals(WaveLook.Nova, WaveLook.of("Equalizer"))
    }

    /** Every look at rest, on the burst and with music, in a dark, a coloured and a light theme. */
    @Test
    fun pictures() {
        val out = File("build/wave").apply { mkdirs() }
        val w = 560
        val h = 240
        val palettes = listOf(Palette.Dark, Palette.Ember, Palette.Light, Palette.Sakura)
        for (lite in listOf(false, true)) {
            val sheet = ImageBitmap(w * 5, h * 4 * palettes.size)
            val canvas = Canvas(sheet)
            for ((p, palette) in palettes.withIndex()) for (look in WaveLook.entries) {
                val art = WaveArt(lite)
                val frames = ArrayList<IntArray>()
                for (col in 0 until 5) {
                    var t = 0.0
                    val m = WaveMotion(false)
                    m.run(1f, false, null)
                    // At rest; drawn in; bursting; on a beat; between two beats.
                    val seconds = listOf(0f, 0.15f, 0.45f, 3.13f, 3.45f)[col]
                    repeat((seconds * 60).toInt()) { t += 1 / 60.0; m.step(1 / 60f, true) { demoLevel(t, it) } }
                    val tile = ImageBitmap(w, h)
                    CanvasDrawScope().draw(Density(1.25f), LayoutDirection.Ltr, Canvas(tile), Size(w.toFloat(), h.toFloat())) {
                        drawRect(palette.raised)
                        with(art) { draw(look, m, palette.accent, palette.light, palette.raised) }
                    }
                    frames += IntArray(w * h).also { tile.readPixels(it) }
                    canvas.drawImage(tile, Offset((col * w).toFloat(), ((p * 4 + look.ordinal) * h).toFloat()), androidx.compose.ui.graphics.Paint())
                }
                assertNotEquals("$look at rest and with music", frames[0].toList(), frames[3].toList())
                assertTrue("$look at rest is empty", frames[0].distinct().size > 20)
            }
            File(out, if (lite) "lite.png" else "full.png").writeBytes(Image.makeFromBitmap(sheet.asSkiaBitmap()).encodeToData()!!.bytes)
        }
    }

    /** Software drawing of a wide card, the slowest way there is: it still has to fit a frame. */
    @Test
    fun speed() {
        val w = 1100
        val h = 240
        val image = ImageBitmap(w, h)
        val report = StringBuilder()
        for (lite in listOf(false, true)) for (look in WaveLook.entries) {
            val art = WaveArt(lite)
            val m = WaveMotion(true)
            var t = 0.0
            val times = LongArray(240) {
                t += 1 / 60.0
                m.step(1 / 60f, true) { b -> demoLevel(t, b) }
                val from = System.nanoTime()
                CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(w.toFloat(), h.toFloat())) {
                    drawRect(Color.Black)
                    with(art) { draw(look, m, Color.White, false, Color.Black) }
                }
                System.nanoTime() - from
            }.sorted()
            report.append("$look ${if (lite) "lite" else "full"}: ${times[120] / 1000} us, worst twentieth ${times[228] / 1000} us\n")
            assertTrue("$look takes ${times[120] / 1000} us", times[120] < 40_000_000)
        }
        File("build/wave").mkdirs()
        File("build/wave/speed.txt").writeText(report.toString())
    }
}
