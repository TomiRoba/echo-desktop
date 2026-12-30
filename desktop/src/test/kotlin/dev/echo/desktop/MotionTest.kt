package dev.echo.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asSkiaBitmap
import dev.echo.player.data.Track
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The changes of state that move: which way, and that nothing is lost on the way. */
@OptIn(ExperimentalTestApi::class)
class MotionTest {
    private val lists = listOf("a", "b")

    @Test
    fun deeperPagesComeFromTheRightAndBackFromTheLeft() {
        assertEquals(PageMove(1, 0), pageMove(Screen.Search, Screen.Artist("Nara Vell"), back = false, lists))
        assertEquals(PageMove(-1, 0), pageMove(Screen.Artist("Nara Vell"), Screen.Search, back = true, lists))
        assertEquals(PageMove(1, 0), pageMove(Screen.Wave, Screen.Mix(0), back = false, lists))
        assertEquals(PageMove(-1, 0), pageMove(Screen.SettingsPart(SettingsSection.Sound), Screen.Settings, back = false, lists))
    }

    @Test
    fun railPagesFollowTheRail() {
        assertEquals(PageMove(0, 1), pageMove(Screen.Wave, Screen.Search, back = false, lists))
        assertEquals(PageMove(0, -1), pageMove(Screen.Favorites, Screen.Wave, back = false, lists))
        assertEquals(PageMove(0, 1), pageMove(Screen.PlaylistScreen("a"), Screen.PlaylistScreen("b"), back = false, lists))
        assertEquals(PageMove(0, -1), pageMove(Screen.Artist("Nara Vell"), Screen.Wave, back = false, lists))
    }

    @Test
    fun railPagesFollowARearrangedRail() {
        val rail = RailLayout().move(RailEntry.Favorites, RailEntry.Wave).order
        assertEquals(PageMove(0, 1), pageMove(Screen.Favorites, Screen.Wave, back = false, lists, rail))
    }

    @Test
    fun playPartsIntoPause() {
        // The halves of the triangle meet along one line; the bars of pause stand apart.
        assertEquals(playPauseCorner(0, 2, 0f), playPauseCorner(1, 0, 0f), 0f)
        assertEquals(10f, playPauseCorner(0, 2, 1f), 0f)
        assertEquals(14f, playPauseCorner(1, 0, 1f), 0f)
    }

    @Test
    fun theNextCoverWaitsForItsPictureThenTakesOver() = runDesktopComposeUiTest {
        var url by mutableStateOf("one")
        var loaded: (() -> Unit)? = null
        setContent {
            CoverSwap(url, Modifier.size(40.dp)) { shown, ready ->
                if (shown == "two") loaded = ready
                Box(Modifier.fillMaxSize().testTag("cover-$shown"))
            }
        }
        onNodeWithTag("cover-one").assertExists()
        url = "two"
        waitForIdle()
        onNodeWithTag("cover-one").assertExists() // still there while the next one loads
        runOnIdle { loaded!!() }
        waitForIdle()
        onNodeWithTag("cover-one").assertDoesNotExist()
        onNodeWithTag("cover-two").assertExists()
    }

    @Test
    fun aQuickStartDoesNotFlashASpinner() = runDesktopComposeUiTest {
        mainClock.autoAdvance = false
        val track = Track("x", "Slow Tide", "Nara Vell", 200, null)
        var state by mutableStateOf(PlayerState(queue = listOf(track), index = 0, playing = true))
        setContent { EchoTheme { PlayPauseGlyph(state, 24.dp, Ink.Text) } }
        state = state.copy(playing = false, loading = true)
        mainClock.advanceTimeBy(150)
        onNodeWithContentDescription(S.pause).assertExists()
        mainClock.advanceTimeBy(1000)
        onNodeWithContentDescription(S.pause).assertDoesNotExist()
    }

    @Test
    fun anAnsweredDialogTakesNoSecondAnswer() = runDesktopComposeUiTest {
        var deleted = 0
        setContent {
            EchoTheme {
                CompositionLocalProvider(LocalDialogLeaving provides true) {
                    DeleteDialog(dev.echo.player.data.Playlist("p", "Night", emptyList(), 0), onConfirm = { deleted++ }, onDismiss = {})
                }
            }
        }
        onNodeWithText(S.delete).performClick()
        assertEquals(0, deleted)
    }

    private fun app(body: androidx.compose.ui.test.DesktopComposeUiTest.(dev.echo.player.data.Library, Shortcuts) -> Unit) {
        val home = java.nio.file.Files.createTempDirectory("echo-motion").toFile()
        val library = dev.echo.player.data.Library(File(home, "library.json"))
        val player = Player.create(muted = true, resolve = { throw java.io.IOException("offline") })!!
        val keys = Shortcuts()
        try {
            runDesktopComposeUiTest(1200, 800) {
                setContent { App(library, player, dev.echo.player.data.Wave(library), shortcuts = keys, catalog = Catalog { """{"data":[]}""" }) }
                body(library, keys)
            }
        } finally {
            player.release()
            home.deleteRecursively()
        }
    }

    private fun androidx.compose.ui.test.DesktopComposeUiTest.keep(name: String) {
        val out = File(System.getenv("ECHO_MOTION") ?: return).apply { mkdirs() }
        File(out, "$name.png").writeBytes(org.jetbrains.skia.Image.makeFromBitmap(onAllNodes(isRoot())[0].captureToImage().asSkiaBitmap()).encodeToData()!!.bytes)
    }

    @Test
    fun backReturnsToTheSamePlaceInTheList() = app { library, keys ->
        runOnIdle { (1..60).forEach { library.toggleFavorite(Track("t$it", "Tune $it", "Nara Vell", 180, null)) } }
        onNodeWithTag("rail-favorites").performClick()
        onNodeWithText("Tune 60").assertExists()
        onNode(hasScrollToIndexAction()).performScrollToIndex(40)
        waitForIdle()
        val row = (1..60).last { runCatching { onNodeWithText("Tune $it").assertIsDisplayed() }.isSuccess }
        onNodeWithText("Tune 60").assertDoesNotExist()
        onNodeWithText("Tune $row").performMouseInput { rightClick() }
        waitForIdle()
        onNodeWithTag("menu-artist").performClick()
        mainClock.autoAdvance = false
        mainClock.advanceTimeBy(80)
        keep("page-80ms")
        mainClock.autoAdvance = true
        waitForIdle()
        runOnIdle { keys.perform(KeyAction.Back) }
        waitForIdle()
        onNodeWithText("Tune $row").assertIsDisplayed()
        onNodeWithText("Tune 60").assertDoesNotExist()
    }

    @Test
    fun aDialogFadesAwayAndIsAnsweredOnce() = app { library, _ ->
        onNodeWithTag("rail-new").performClick()
        onNodeWithTag("dialog-field").performTextInput("Night")
        mainClock.autoAdvance = false
        onNodeWithTag("dialog-confirm").performClick()
        mainClock.advanceTimeBy(48)
        onNodeWithTag("dialog").assertExists()
        onNodeWithTag("dialog-confirm").performClick()
        mainClock.advanceTimeBy(1000)
        onNodeWithTag("dialog").assertDoesNotExist()
        assertEquals(listOf("Night"), library.playlists.value.map { it.name })
        mainClock.autoAdvance = true
    }

    /** Set ECHO_MOTION to a folder to look at the pictures on their way. */
    @Test
    fun filmstrip() {
        val out = File(System.getenv("ECHO_MOTION") ?: return).apply { mkdirs() }
        runDesktopComposeUiTest(480, 120) {
            mainClock.autoAdvance = false
            var on by mutableStateOf(false)
            setContent {
                EchoTheme {
                    Row(Modifier.fillMaxSize().background(Ink.Background)) {
                        PlayPauseIcon(on, null, 110.dp, Ink.Text)
                        HeartIcon(on, null, 110.dp, Ink.Text, Ink.Muted)
                        FavoriteButton(on, { on = !on }, size = 110.dp, iconSize = 60.dp)
                    }
                }
            }
            onNodeWithContentDescription(S.addFavorite).performClick()
            repeat(10) { i ->
                val bitmap = onRoot().captureToImage().asSkiaBitmap()
                File(out, "%02d.png".format(i)).writeBytes(org.jetbrains.skia.Image.makeFromBitmap(bitmap).encodeToData()!!.bytes)
                mainClock.advanceTimeBy(48)
            }
        }
    }
}
