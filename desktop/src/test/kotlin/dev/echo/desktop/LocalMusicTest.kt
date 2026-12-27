package dev.echo.desktop

import dev.echo.player.data.LocalTracks
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URI
import java.nio.file.Files

/** Music files on the computer: real small files of each kind (31 seconds of a quiet tone, made with ffmpeg). */
class LocalMusicTest {
    private val samples = File(javaClass.getResource("/music/tone.mp3")!!.toURI()).parentFile
    private val root = Files.createTempDirectory("echo-music").toFile()
    private val data = Files.createTempDirectory("echo-music-data").toFile()

    private fun put(sample: String, to: String) = File(root, to).apply {
        parentFile.mkdirs()
        File(samples, sample).copyTo(this, overwrite = true)
    }

    private fun scan(music: LocalMusic) = runBlocking { music.scan() }

    @Test
    fun readsTheTagsAndLengthOfEveryKind() {
        for (kind in AudioTags.EXTENSIONS) {
            val tags = AudioTags.read(File(samples, "tone.$kind"))
            assertNotNull(kind, tags)
            assertEquals(kind, "\u041d\u043e\u0447\u044c", tags!!.title)
            assertEquals(kind, "Mira Vale", tags.artist)
            assertEquals(kind, 31_000.0, tags.durationMs.toDouble(), 150.0)
            if (kind != "wav") assertEquals(kind, "Lanterns", tags.album)
            if (kind in setOf("mp3", "m4a", "flac")) assertTrue(kind, tags.cover!!.size > 100)
        }
    }

    @Test
    fun aDamagedFileIsLeftOutQuietly() {
        for (kind in AudioTags.EXTENSIONS) {
            val whole = File(samples, "tone.$kind").readBytes()
            for (keep in listOf(0, 3, 40, 1_100, whole.size / 2)) {
                val cut = File(root, "cut.$kind").apply { writeBytes(whole.copyOf(minOf(keep, whole.size))) }
                AudioTags.read(cut) // nothing thrown, whatever it makes of it
            }
            val noise = whole.copyOf().also { b -> for (i in b.indices step 7) b[i] = (b[i] + 91).toByte() }
            AudioTags.read(File(root, "noise.$kind").apply { writeBytes(noise) })
        }
    }

    @Test
    fun findsMusicAndNothingElse() {
        put("tone.mp3", "a.mp3")
        val bare = put("tone-bare.mp3", "Albums/2020/Otto Lind - Harbor.MP3")
        put("short.mp3", "ringtone.mp3")
        put("tone.mp3", "project/.git/x.mp3")
        put("tone.mp3", "project/assets/x.mp3")
        put("tone.mp3", ".hidden/x.mp3")
        put("tone.mp3", "node_modules/x.mp3")
        File(root, "notes.txt").writeText("x")
        File(root, "fake.mp3").writeText("not music at all".repeat(200))
        val music = LocalMusic(data, listOf(root, File(root, "Albums"), File(root, "gone")))
        scan(music)
        assertEquals(listOf("\u041d\u043e\u0447\u044c", "Harbor"), music.tracks.value.map { it.title })
        val harbor = music.tracks.value[1]
        assertEquals("Otto Lind", harbor.artist)
        assertEquals(31L, harbor.durationSec)
        assertTrue(LocalTracks.isLocal(harbor.id))
        assertEquals(bare, music.file(harbor.id))
        // The cover is a picture of its own on disk.
        val cover = File(URI(music.tracks.value[0].thumbnail!!))
        assertArrayEquals(AudioTags.read(File(root, "a.mp3"))!!.cover, cover.readBytes())

        // The next launch knows them before it has looked, by the same ids.
        val again = LocalMusic(data, listOf(root))
        assertEquals(music.tracks.value, again.tracks.value)
        // A file that went away goes from the list, and its cover from the disk.
        File(root, "a.mp3").delete()
        assertNull(again.file(again.tracks.value[0].id))
        scan(again)
        assertEquals(listOf(harbor), again.tracks.value)
        assertTrue(!cover.exists())
    }

    @Test
    fun theServerGivesAFileFromWhereItLies() {
        val file = put("tone.flac", "x.flac")
        val music = LocalMusic(data, listOf(root)).also(::scan)
        val cacheDir = File(data, "audio")
        val cache = AudioCache(cacheDir, okhttp3.OkHttpClient(), urlFor = { id, _ -> error("asked YouTube for $id") }, invalidate = {})
        val server = AudioServer(cache, music::file)
        try {
            val id = music.tracks.value.single().id
            assertArrayEquals(file.readBytes(), URI(server.url(id)).toURL().readBytes())
            assertEquals(0, cacheDir.listFiles()!!.size)
            // Gone meanwhile: an answer at once, so the player goes on to the next track.
            file.delete()
            assertTrue(runCatching { URI(server.url(id)).toURL().readBytes() }.isFailure)
        } finally {
            server.stop()
        }
    }

    /** VLC itself opens each kind through Echo's server and reads it to the end. */
    @Test
    fun everyKindPlays() {
        for (kind in AudioTags.EXTENSIONS) put("tone.$kind", "$kind/tone.$kind")
        val music = LocalMusic(data, listOf(root)).also(::scan)
        val cache = AudioCache(File(data, "audio"), okhttp3.OkHttpClient(), urlFor = { _, _ -> error("YouTube") }, invalidate = {})
        val server = AudioServer(cache, music::file)
        val player = Player.create(muted = true, resolve = server::url)!!
        try {
            assertEquals(AudioTags.EXTENSIONS.size, music.tracks.value.size)
            for (t in music.tracks.value) {
                val samples = player.samples(t.id, t.durationSec * 1000)
                assertEquals(music.file(t.id)!!.extension, 31.0, (samples?.size ?: 0) / Levels.RATE.toDouble(), 0.5)
            }
        } finally {
            player.release()
            server.stop()
        }
    }
}
