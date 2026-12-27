package dev.echo.desktop

import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset

/** What a music file says of itself. [cover] is a JPEG or PNG as it lies in the file. */
class AudioTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    /** 0: not known. */
    val durationMs: Long = 0,
    val cover: ByteArray? = null,
) {
    companion object {
        /** The kinds of files Echo's VLC plays and this can read the length of. */
        val EXTENSIONS = setOf("mp3", "m4a", "flac", "ogg", "opus", "wav")

        private const val MAX_COVER = 12 * 1024 * 1024
        private const val MAX_TAG = 40 * 1024 * 1024

        /** Null if [file] isn't music of a known kind, or is too damaged to tell. */
        fun read(file: File): AudioTags? = runCatching {
            RandomAccessFile(file, "r").use { f ->
                val head = ByteArray(12)
                if (f.length() < 1_000) return null
                f.readFully(head)
                f.seek(0)
                val start = String(head, Charsets.ISO_8859_1)
                when {
                    start.startsWith("fLaC") -> flac(f, 0, null)
                    start.startsWith("OggS") -> ogg(f)
                    start.startsWith("RIFF") && start.endsWith("WAVE") -> wav(f)
                    start.substring(4, 8) == "ftyp" -> mp4(f)
                    start.startsWith("ID3") || (head[0].toInt() and 0xFF == 0xFF && head[1].toInt() and 0xE0 == 0xE0) -> mp3(f)
                    else -> null
                }
            }
        }.getOrNull()

        private fun RandomAccessFile.bytes(n: Int): ByteArray {
            if (n < 0 || n > MAX_TAG || filePointer + n > length()) throw EOFException()
            return ByteArray(n).also(::readFully)
        }

        private fun ByteArray.be(at: Int, n: Int): Long = (0 until n).fold(0L) { v, i -> (v shl 8) or (this[at + i].toLong() and 0xFF) }
        private fun ByteArray.le(at: Int, n: Int): Long = (n - 1 downTo 0).fold(0L) { v, i -> (v shl 8) or (this[at + i].toLong() and 0xFF) }
        private fun picture(bytes: ByteArray): ByteArray? = bytes.takeIf {
            it.size in 100..MAX_COVER && ((it[0] == 0xFF.toByte() && it[1] == 0xD8.toByte()) || (it[0] == 0x89.toByte() && it[1] == 'P'.code.toByte()))
        }

        // ---- MP3

        private fun mp3(f: RandomAccessFile): AudioTags? {
            var tags = AudioTags()
            var audio = 0L
            val head = f.bytes(10)
            if (String(head, 0, 3, Charsets.ISO_8859_1) == "ID3") {
                val size = syncsafe(head, 6)
                tags = runCatching { id3(f.bytes(size), head[3].toInt(), head[5].toInt()) }.getOrDefault(tags)
                audio = 10L + size + if (head[5].toInt() and 0x10 != 0) 10 else 0
            }
            f.seek(audio)
            if (f.length() - audio > 4 && String(f.bytes(4), Charsets.ISO_8859_1) == "fLaC") return flac(f, audio, tags)
            // The end of a file without a new tag may hold an old one.
            if (tags.title == null && f.length() > 128) {
                f.seek(f.length() - 128)
                val old = f.bytes(128)
                if (String(old, 0, 3, Charsets.ISO_8859_1) == "TAG") {
                    fun text(at: Int, n: Int) = legacy(old.copyOfRange(at, at + n)).substringBefore('\u0000').trim().ifEmpty { null }
                    tags = AudioTags(text(3, 30), tags.artist ?: text(33, 30), tags.album ?: text(63, 30), 0, tags.cover)
                }
            }
            val ms = mp3Length(f, audio) ?: return null
            return AudioTags(tags.title, tags.artist, tags.album, ms, tags.cover)
        }

        private fun syncsafe(b: ByteArray, at: Int) = (0..3).fold(0) { v, i -> (v shl 7) or (b[at + i].toInt() and 0x7F) }

        private fun id3(raw: ByteArray, version: Int, flags: Int): AudioTags {
            val b = if (flags and 0x80 != 0 && version < 4) unsynced(raw) else raw
            var title: String? = null
            var artist: String? = null
            var album: String? = null
            var cover: ByteArray? = null
            val old = version == 2
            var at = 0
            if (flags and 0x40 != 0 && !old) at = if (version == 4) syncsafe(b, 0) else b.be(0, 4).toInt() + 4
            val header = if (old) 6 else 10
            while (at + header <= b.size && b[at] != 0.toByte()) {
                val id = String(b, at, if (old) 3 else 4, Charsets.ISO_8859_1)
                val size = when {
                    old -> b.be(at + 3, 3).toInt()
                    version == 4 -> syncsafe(b, at + 4)
                    else -> b.be(at + 4, 4).toInt()
                }
                val from = at + header
                if (size <= 0 || from + size > b.size) break
                var body = b.copyOfRange(from, from + size)
                if (version == 4) {
                    val how = b[at + 9].toInt()
                    if (how and 0x01 != 0 && body.size > 4) body = body.copyOfRange(4, body.size)
                    if (how and 0x02 != 0) body = unsynced(body)
                }
                when (id) {
                    "TIT2", "TT2" -> title = text(body)
                    "TPE1", "TP1" -> artist = text(body)
                    "TALB", "TAL" -> album = text(body)
                    "APIC", "PIC" -> if (cover == null) cover = id3Picture(body, old)
                }
                at = from + size
            }
            return AudioTags(title, artist, album, 0, cover)
        }

        private fun unsynced(b: ByteArray): ByteArray {
            val out = java.io.ByteArrayOutputStream(b.size)
            var i = 0
            while (i < b.size) {
                out.write(b[i].toInt())
                if (b[i] == 0xFF.toByte() && i + 1 < b.size && b[i + 1] == 0.toByte()) i++
                i++
            }
            return out.toByteArray()
        }

        private fun charset(code: Int): Charset? = when (code) {
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> null
        }

        private fun text(body: ByteArray): String? {
            if (body.size < 2) return null
            val raw = body.copyOfRange(1, body.size)
            val s = charset(body[0].toInt())?.let { String(raw, it) } ?: legacy(raw)
            // Several artists come one after another, a zero between them.
            return s.split('\u0000').map { it.trim('\uFEFF', ' ') }.filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { null }
        }

        /**
         * Tags from before Unicode say "Latin-1", but in Russian files hold Windows' Cyrillic: many
         * letters from its range and hardly a plain one means that.
         */
        private fun legacy(raw: ByteArray): String {
            // Some write plain UTF-8 here; bytes that read as that by chance are next to impossible.
            if (raw.any { it < 0 }) runCatching { return Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(raw)).toString() }
            val high = raw.count { it.toInt() and 0xFF >= 0xC0 }
            val latin = raw.count { it.toInt().toChar() in 'a'..'z' || it.toInt().toChar() in 'A'..'Z' }
            return String(raw, if (high >= 3 && high > latin) Charset.forName("windows-1251") else Charsets.ISO_8859_1)
        }

        private fun id3Picture(body: ByteArray, old: Boolean): ByteArray? {
            var at = if (old) 4 else 1 + body.drop(1).indexOf(0) + 1 // past the kind of picture
            at++ // what it shows
            val wide = body[0].toInt() == 1 || body[0].toInt() == 2
            while (at + 1 < body.size) { // past its description
                if (wide) {
                    if (body[at] == 0.toByte() && body[at + 1] == 0.toByte()) { at += 2; break }
                    at += 2
                } else if (body[at++] == 0.toByte()) break
            }
            return if (at < body.size) picture(body.copyOfRange(at, body.size)) else null
        }

        private val RATES = intArrayOf(44_100, 48_000, 32_000)
        private val V1_L3 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
        private val V2_L3 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)

        /** From the count of frames most files carry in the first one; without it, from the steady bitrate. */
        private fun mp3Length(f: RandomAccessFile, from: Long): Long? {
            f.seek(from)
            val b = f.bytes(minOf(64 * 1024L, f.length() - from).toInt())
            for (i in 0 until b.size - 200) {
                if (b[i] != 0xFF.toByte() || b[i + 1].toInt() and 0xE0 != 0xE0) continue
                val version = b[i + 1].toInt() shr 3 and 3 // 3: MPEG 1, 2: MPEG 2, 0: 2.5
                val layer = b[i + 1].toInt() shr 1 and 3
                val rateIndex = b[i + 2].toInt() shr 2 and 3
                val bitIndex = b[i + 2].toInt() shr 4 and 15
                if (version == 1 || layer != 1 || rateIndex == 3 || bitIndex == 0 || bitIndex == 15) continue
                val rate = RATES[rateIndex] / when (version) { 3 -> 1; 2 -> 2; else -> 4 }
                val kbps = (if (version == 3) V1_L3 else V2_L3)[bitIndex]
                val perFrame = if (version == 3) 1152 else 576
                val size = perFrame / 8 * kbps * 1000 / rate + (b[i + 2].toInt() shr 1 and 1)
                // Two frames in a row: not a chance match.
                if (i + size + 1 < b.size && (b[i + size] != 0xFF.toByte() || b[i + size + 1].toInt() and 0xE0 != 0xE0)) continue
                val mono = b[i + 3].toInt() shr 6 and 3 == 3
                val side = if (version == 3) (if (mono) 17 else 32) else (if (mono) 9 else 17)
                val info = i + 4 + side
                val name = String(b, info, 4, Charsets.ISO_8859_1)
                if ((name == "Xing" || name == "Info") && b[info + 7].toInt() and 1 != 0) return b.be(info + 8, 4) * perFrame * 1000 / rate
                if (String(b, i + 36, 4, Charsets.ISO_8859_1) == "VBRI") return b.be(i + 50, 4) * perFrame * 1000 / rate
                return (f.length() - from - i) * 8 / kbps
            }
            return null
        }

        // ---- FLAC and Ogg

        private fun flac(f: RandomAccessFile, from: Long, known: AudioTags?): AudioTags? {
            f.seek(from + 4)
            var ms = 0L
            var tags = known ?: AudioTags()
            var cover = known?.cover
            while (true) {
                val head = f.bytes(4)
                val size = head.be(1, 3).toInt()
                when (head[0].toInt() and 0x7F) {
                    0 -> {
                        val b = f.bytes(size)
                        val rate = b.be(10, 3) shr 4
                        val samples = b.be(13, 5) and 0xF_FFFF_FFFFL
                        if (rate > 0) ms = samples * 1000 / rate
                    }
                    4 -> tags = vorbis(f.bytes(size), 0)
                    6 -> if (cover == null) cover = flacPicture(f.bytes(size)) else f.seek(f.filePointer + size)
                    else -> f.seek(f.filePointer + size)
                }
                if (head[0].toInt() and 0x80 != 0) break
            }
            return AudioTags(tags.title, tags.artist, tags.album, ms, cover ?: tags.cover)
        }

        private fun flacPicture(b: ByteArray): ByteArray? = runCatching {
            var at = 4
            at += 4 + b.be(at, 4).toInt()
            at += 4 + b.be(at, 4).toInt()
            at += 16
            picture(b.copyOfRange(at + 4, at + 4 + b.be(at, 4).toInt()))
        }.getOrNull()

        private fun vorbis(b: ByteArray, from: Int): AudioTags {
            var at = from
            at += 4 + b.le(at, 4).toInt()
            val count = b.le(at, 4).toInt()
            at += 4
            var title: String? = null
            val artists = ArrayList<String>()
            var album: String? = null
            var cover: ByteArray? = null
            for (i in 0 until count) {
                if (at + 4 > b.size) break
                val n = b.le(at, 4).toInt()
                if (n < 0 || at + 4 + n > b.size) break
                val s = String(b, at + 4, n, Charsets.UTF_8)
                at += 4 + n
                val value = s.substringAfter('=', "").trim()
                if (value.isEmpty()) continue
                when (s.substringBefore('=').uppercase()) {
                    "TITLE" -> title = value
                    "ARTIST" -> artists += value
                    "ALBUM" -> album = value
                    "METADATA_BLOCK_PICTURE" -> cover = runCatching { flacPicture(java.util.Base64.getMimeDecoder().decode(value)) }.getOrNull()
                }
            }
            return AudioTags(title, artists.joinToString(", ").ifEmpty { null }, album, 0, cover)
        }

        private fun ogg(f: RandomAccessFile): AudioTags? {
            // The first two packets: what it is, then the comments (which a cover spreads over pages).
            val packets = ArrayList<ByteArray>()
            var part = java.io.ByteArrayOutputStream()
            while (packets.size < 2) {
                val head = f.bytes(27)
                if (String(head, 0, 4, Charsets.ISO_8859_1) != "OggS") return null
                val sizes = f.bytes(head[26].toInt() and 0xFF)
                for (s in sizes) {
                    val n = s.toInt() and 0xFF
                    part.write(f.bytes(n))
                    if (part.size() > MAX_TAG) return null
                    if (n < 255) {
                        packets += part.toByteArray()
                        part = java.io.ByteArrayOutputStream()
                    }
                }
            }
            val first = packets[0]
            val opus = String(first, 0, 8, Charsets.ISO_8859_1) == "OpusHead"
            if (!opus && String(first, 1, 6, Charsets.ISO_8859_1) != "vorbis") return null
            val rate = if (opus) 48_000L else first.le(12, 4)
            val skip = if (opus) first.le(10, 2) else 0
            val tags = runCatching { vorbis(packets[1], if (opus) 8 else 7) }.getOrDefault(AudioTags())
            // How many samples there are is on the last page.
            val tail = minOf(f.length(), 70_000L).toInt()
            f.seek(f.length() - tail)
            val b = f.bytes(tail)
            var last = tail - 27
            while (last >= 0 && !(b[last] == 'O'.code.toByte() && b[last + 1] == 'g'.code.toByte() && b[last + 2] == 'g'.code.toByte() && b[last + 3] == 'S'.code.toByte())) last--
            if (last < 0 || rate <= 0) return null
            return AudioTags(tags.title, tags.artist, tags.album, (b.le(last + 6, 8) - skip) * 1000 / rate, tags.cover)
        }

        // ---- WAV

        private fun wav(f: RandomAccessFile): AudioTags? {
            f.seek(12)
            var perSecond = 0L
            var title: String? = null
            var artist: String? = null
            var data = 0L
            while (f.filePointer + 8 <= f.length()) {
                val head = f.bytes(8)
                val size = head.le(4, 4)
                val next = f.filePointer + size + (size and 1)
                when (String(head, 0, 4, Charsets.ISO_8859_1)) {
                    "fmt " -> perSecond = f.bytes(16).le(8, 4)
                    "data" -> data = minOf(size, f.length() - f.filePointer)
                    "LIST" -> if (size < 100_000) {
                        val b = f.bytes(size.toInt())
                        var at = 4
                        while (at + 8 <= b.size) {
                            val n = b.le(at + 4, 4).toInt()
                            if (n < 0 || at + 8 + n > b.size) break
                            val s = legacy(b.copyOfRange(at + 8, at + 8 + n)).substringBefore('\u0000').trim().ifEmpty { null }
                            when (String(b, at, 4, Charsets.ISO_8859_1)) { "INAM" -> title = s; "IART" -> artist = s }
                            at += 8 + n + (n and 1)
                        }
                    }
                }
                if (next <= f.filePointer - 8 || next > f.length()) break
                f.seek(next)
            }
            return if (perSecond <= 0) null else AudioTags(title, artist, null, data * 1000 / perSecond)
        }

        // ---- M4A

        private fun mp4(f: RandomAccessFile): AudioTags? {
            var ms = 0L
            var title: String? = null
            var artist: String? = null
            var album: String? = null
            var cover: ByteArray? = null
            var sound = false
            fun walk(until: Long, path: String) {
                while (f.filePointer + 8 <= until) {
                    val start = f.filePointer
                    val head = f.bytes(8)
                    var size = head.be(0, 4)
                    if (size == 1L) size = f.bytes(8).be(0, 8) else if (size == 0L) size = until - start
                    val end = start + size
                    if (size < 8 || end > until) return
                    val name = String(head, 4, 4, Charsets.ISO_8859_1)
                    when (val at = "$path/$name") {
                        "/moov", "/moov/trak", "/moov/trak/mdia", "/moov/udta", "/moov/udta/meta/ilst" -> walk(end, at)
                        "/moov/udta/meta" -> { f.bytes(4); walk(end, at) }
                        "/moov/trak/mdia/hdlr" -> if (String(f.bytes(12), 8, 4, Charsets.ISO_8859_1) == "soun") sound = true
                        "/moov/mvhd" -> {
                            val b = f.bytes(32)
                            val wide = b[0].toInt() == 1
                            val scale = if (wide) b.be(20, 4) else b.be(12, 4)
                            val length = if (wide) b.be(24, 8) else b.be(16, 4)
                            if (scale > 0) ms = length * 1000 / scale
                        }
                        else -> if (path.endsWith("/ilst") && size in 24..MAX_TAG.toLong()) {
                            val b = f.bytes((end - f.filePointer).toInt())
                            if (String(b, 4, 4, Charsets.ISO_8859_1) == "data") {
                                val value = b.copyOfRange(16, minOf(b.size.toLong(), b.be(0, 4)).toInt().coerceAtLeast(16))
                                when (name) {
                                    "\u00A9nam" -> title = String(value, Charsets.UTF_8).trim().ifEmpty { null }
                                    "\u00A9ART" -> artist = String(value, Charsets.UTF_8).trim().ifEmpty { null }
                                    "\u00A9alb" -> album = String(value, Charsets.UTF_8).trim().ifEmpty { null }
                                    "covr" -> cover = picture(value)
                                }
                            }
                        }
                    }
                    f.seek(end)
                }
            }
            walk(f.length(), "")
            return if (sound) AudioTags(title, artist, album, ms, cover) else null
        }
    }
}
