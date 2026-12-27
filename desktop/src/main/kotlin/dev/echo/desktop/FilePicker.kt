package dev.echo.desktop

import com.sun.jna.Function
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.Guid
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import kotlinx.coroutines.suspendCancellableCoroutine
import java.awt.FileDialog
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.io.File
import javax.swing.SwingUtilities
import kotlin.coroutines.resume

/**
 * The system's own open-file window for a picture; null if nothing was picked.
 *
 * The modal dialog runs its own event loop. Opened straight from a Compose click or coroutine,
 * that loop re-enters Compose's dispatcher and the app dies with "Fatal exception in coroutines
 * machinery". So it is shown from a fresh event of its own, outside Compose, and the caller
 * suspends until it closes; Echo keeps drawing behind it.
 */
suspend fun pickPicture(title: String, extensions: Collection<String>): File? =
    suspendCancellableCoroutine { done ->
        SwingUtilities.invokeLater {
            val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow as? Frame
                ?: Frame.getFrames().firstOrNull { it.isVisible }
            val dialog = FileDialog(owner, title, FileDialog.LOAD)
            // Windows filters by this pattern; other systems by the filter below.
            dialog.file = extensions.joinToString(";") { "*.$it" }
            dialog.setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in extensions }
            dialog.isMultipleMode = false
            val picked = try {
                dialog.isVisible = true
                val name = dialog.file
                val dir = dialog.directory
                if (name == null || dir == null) null
                else File(dir, name).takeIf { it.isFile && it.extension.lowercase() in extensions }
            } catch (e: Exception) {
                null
            } finally {
                dialog.dispose()
            }
            if (done.isActive) done.resume(picked)
        }
    }

/**
 * Windows' own window for choosing a folder; null if none was chosen. It lives on a thread of its
 * own, as Windows asks of it, so Echo keeps drawing behind it.
 */
suspend fun pickFolder(title: String): File? {
    val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
        ?.let { runCatching { Pointer(Native.getComponentID(it)) }.getOrNull() }
    return suspendCancellableCoroutine { done ->
        Thread({
            val picked = runCatching { folderDialog(title, owner) }
                .onFailure { System.err.println("Folder window: $it") }.getOrNull()
            if (done.isActive) done.resume(picked)
        }, "folder-window").apply { isDaemon = true }.start()
    }
}

private fun folderDialog(title: String, owner: Pointer?): File? {
    val ole = NativeLibrary.getInstance("ole32")
    fun ok(result: Int, what: String) = check(result >= 0) { "$what: 0x%08X".format(result) }
    fun call(self: Pointer, method: Int, vararg args: Any?): Int =
        Function.getFunction(self.getPointer(0).getPointer(method.toLong() * Native.POINTER_SIZE)).invokeInt(arrayOf(self, *args))
    ok(ole.getFunction("CoInitializeEx").invokeInt(arrayOf(null, 0x2)), "CoInitializeEx") // apartment threaded
    try {
        val out = PointerByReference()
        val dialogClass = Guid.GUID.fromString("{DC1C5A9C-E88A-4DDE-A5A1-60F82A20AEF7}")
        val dialogType = Guid.GUID.fromString("{D57C7288-D4AD-4768-BE02-9D969532D960}")
        dialogClass.write()
        dialogType.write()
        ok(ole.getFunction("CoCreateInstance").invokeInt(arrayOf(dialogClass.pointer, null, 1, dialogType.pointer, out)), "CoCreateInstance")
        val dialog = out.value
        try {
            val options = IntByReference()
            ok(call(dialog, 10, options), "GetOptions")
            ok(call(dialog, 9, options.value or 0x20 or 0x40), "SetOptions") // folders, only real ones
            call(dialog, 17, WString(title))
            if (call(dialog, 3, owner) < 0) return null // closed without choosing
            ok(call(dialog, 20, out), "GetResult")
            val item = out.value
            try {
                ok(call(item, 5, 0x80058000.toInt(), out), "GetDisplayName") // its path
                val path = out.value
                return File(path.getWideString(0)).also { ole.getFunction("CoTaskMemFree").invokeVoid(arrayOf(path)) }.takeIf { it.isDirectory }
            } finally {
                call(item, 2)
            }
        } finally {
            call(dialog, 2)
        }
    } finally {
        ole.getFunction("CoUninitialize").invokeVoid(emptyArray())
    }
}
