package dev.echo.desktop

import dev.echo.player.data.LocalTracks
import dev.echo.player.data.Track
import dev.echo.player.data.toJson
import dev.echo.player.data.toTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import kotlin.coroutines.coroutineContext

/**
 * The music files on this computer: found by themselves in [folders], played from where they lie.
 * What was read from them is kept in [dir], so a scan only opens files that are new or changed.
 */
class LocalMusic(
    private val dir: File,
    folders: List<File>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry(val path: String, val size: Long, val changed: Long, /** Null: not a song. */ val track: Track?)

    private val index = File(dir, "music.json")
    private val covers = File(dir, "covers")

    @Volatile private var entries: Map<String, Entry> = emptyMap()
    @Volatile private var files: Map<String, File> = emptyMap()

    private val _tracks = MutableStateFlow<List<Track>>(emptyList())
    /** By artist, then title. */
    val tracks: StateFlow<List<Track>> = _tracks.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _folders = MutableStateFlow(folders)
    val folders: StateFlow<List<File>> = _folders.asStateFlow()

    private var job: Job? = null
    private var scannedAt = 0L

    init {
        runCatching {
            val saved = JSONArray(index.readText())
            show(List(saved.length()) { i ->
                val o = saved.getJSONObject(i)
                Entry(o.getString("path"), o.getLong("size"), o.getLong("changed"), o.optJSONObject("track")?.toTrack())
            })
        }
    }

    /** The file of the track [id], if it's one of these and still there. */
    fun file(id: String): File? = files[id]?.takeIf { it.isFile }

    fun track(id: String): Track? = _tracks.value.find { it.id == id }

    fun setFolders(list: List<File>) {
        if (list == _folders.value) return
        _folders.value = list
        refresh(now = true)
    }

    /** Looks for new and gone files in the background; often called, it does so at most every [REST_MS]. */
    @Synchronized
    fun refresh(now: Boolean = false) {
        if (!now && (job?.isActive == true || clock() - scannedAt < REST_MS)) return
        val before = job
        scannedAt = clock()
        job = scope.launch {
            before?.cancel()
            before?.join()
            _scanning.value = true
            try {
                scan()
            } finally {
                _scanning.value = false
            }
        }
    }

    internal suspend fun scan() {
        val context = coroutineContext
        val known = entries
        val found = ArrayList<Entry>()
        val seen = HashSet<String>()
        for (folder in _folders.value) {
            val root = folder.toPath()
            if (!Files.isDirectory(root)) continue
            Files.walkFileTree(root, emptySet(), MAX_DEPTH, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                    context.ensureActive()
                    return if (path != root && skipped(path)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
                }

                override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                    context.ensureActive()
                    val name = path.fileName.toString()
                    if (!attrs.isRegularFile || name.startsWith(".") || name.substringAfterLast('.', "").lowercase() !in AudioTags.EXTENSIONS) {
                        return FileVisitResult.CONTINUE
                    }
                    val at = path.toAbsolutePath().toString()
                    if (!seen.add(at)) return FileVisitResult.CONTINUE
                    val changed = attrs.lastModifiedTime().toMillis()
                    found += known[at]?.takeIf { it.size == attrs.size() && it.changed == changed }
                        ?: Entry(at, attrs.size(), changed, read(path.toFile(), at))
                    return if (found.size >= MAX_FILES) FileVisitResult.TERMINATE else FileVisitResult.CONTINUE
                }

                // A folder Windows won't let us into: the others are still looked through.
                override fun visitFileFailed(path: Path, e: java.io.IOException) = FileVisitResult.CONTINUE
                override fun postVisitDirectory(path: Path, e: java.io.IOException?) = FileVisitResult.CONTINUE
            })
        }
        context.ensureActive()
        if (found.size == known.size && found.all { known[it.path] === it }) return
        show(found)
        save(found)
        val used = found.mapNotNullTo(HashSet()) { it.track?.id }
        covers.listFiles()?.forEach { if (it.nameWithoutExtension !in used) it.delete() }
    }

    /** Programs and projects keep sounds of their own in folders like these: not anyone's music. */
    private fun skipped(path: Path): Boolean {
        val name = path.fileName.toString()
        if (name.startsWith(".") || name.startsWith("$") || name.lowercase() in NOT_MUSIC) return true
        return PROJECT_MARKS.any { Files.exists(path.resolve(it)) }
    }

    private fun read(file: File, path: String): Track? {
        val tags = AudioTags.read(file) ?: return null
        if (tags.durationMs < MIN_MS) return null
        val id = LocalTracks.id(path.lowercase())
        val (title, artist) = LocalTracks.name(file.name, tags.title, tags.artist)
        val cover = tags.cover?.let { bytes ->
            runCatching {
                covers.mkdirs()
                File(covers, "$id.img").apply { writeBytes(bytes) }.toURI().toString().replaceFirst("file:/", "file:///")
            }.getOrNull()
        }
        return Track(id, title, artist, tags.durationMs / 1000, cover)
    }

    private fun show(list: List<Entry>) {
        entries = list.associateBy { it.path }
        files = list.mapNotNull { e -> e.track?.let { it.id to File(e.path) } }.toMap()
        _tracks.value = list.mapNotNull { it.track }.distinctBy { it.id }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { t: Track -> t.artist.ifEmpty { "\uFFFF" } }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    }

    private fun save(list: List<Entry>) {
        runCatching {
            dir.mkdirs()
            val fresh = File(dir, "music.json.tmp")
            fresh.writeText(JSONArray(list.map { e ->
                JSONObject().put("path", e.path).put("size", e.size).put("changed", e.changed).put("track", e.track?.toJson() ?: JSONObject.NULL)
            }).toString())
            Files.move(fresh.toPath(), index.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        /** Shorter is a ringtone or a sound effect. */
        const val MIN_MS = 30_000L
        const val MAX_DEPTH = 12
        const val MAX_FILES = 20_000
        const val REST_MS = 15_000L
        private val NOT_MUSIC = setOf("node_modules", "appdata", "windows", "program files", "program files (x86)", "programdata", "build", "cache", "temp", "tmp")
        private val PROJECT_MARKS = listOf(".git", ".venv", ".gradle", "package.json", "build.gradle", "build.gradle.kts", "pom.xml")

        /** The one the app uses, for the screens; null until it starts (and in most tests). */
        var store: LocalMusic? = null

        /** The user's own Music folder, wherever they moved it. */
        fun musicFolder(): File {
            val home = File(System.getProperty("user.home"), "Music")
            if (!com.sun.jna.Platform.isWindows()) return home
            return runCatching {
                com.sun.jna.platform.win32.Shell32Util.getKnownFolderPath(com.sun.jna.platform.win32.KnownFolders.FOLDERID_Music)
            }.getOrNull()?.takeIf { it.isNotBlank() }?.let(::File) ?: home
        }
    }
}
