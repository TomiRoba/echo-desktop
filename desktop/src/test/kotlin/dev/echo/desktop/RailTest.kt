package dev.echo.desktop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import dev.echo.player.data.Library
import dev.echo.player.data.Wave
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalTestApi::class)
class RailTest {
    private val player = Player.create(muted = true)!!
    private val library = Library(File.createTempFile("library", ".json").apply { delete() })
    private val music = LocalMusic(File.createTempFile("music", "").apply { delete() }, emptyList())

    @After
    fun tearDown() {
        Rail.layout = RailLayout()
        player.release()
    }

    private fun ComposeUiTest.y(tag: String) = onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.center.y

    /** Pulls [tag]'s button to [to] in small steps, like a hand. */
    private fun ComposeUiTest.pull(tag: String, to: Float) {
        val left = onNodeWithTag("rail-entries").fetchSemanticsNode().boundsInRoot
        var y = y(tag)
        val step = if (to > y) 8f else -8f
        onNodeWithTag("rail-entries").performMouseInput { moveTo(Offset(36f, y - left.top)); press() }
        while ((to - y) * step > 0) {
            y += step
            onNodeWithTag("rail-entries").performMouseInput { moveTo(Offset(36f, y - left.top)) }
            waitForIdle()
        }
        onNodeWithTag("rail-entries").performMouseInput { release() }
        waitForIdle()
        mainClock.advanceTimeBy(1_000)
    }

    @Test
    fun aButtonPulledDownStaysThereAndOpensNothing() = runDesktopComposeUiTest(1200, 800) {
        setContent { App(library, player, Wave(library), music = music) }
        val slots = listOf("nav-wave", "nav-search", "nav-settings", "rail-favorites", "rail-computer").map { y(it) }
        pull("nav-search", slots[3])
        assertEquals(
            listOf(RailEntry.Wave, RailEntry.Settings, RailEntry.Favorites, RailEntry.Search, RailEntry.Computer),
            Rail.layout.order,
        )
        assertEquals(slots, listOf("nav-wave", "nav-settings", "rail-favorites", "nav-search", "rail-computer").map { y(it) })
        onNodeWithTag("search-field").assertDoesNotExist()

        // And far past the top: it stops at the first place.
        pull("rail-computer", slots[0] - 200f)
        assertEquals(RailEntry.Computer, Rail.layout.order.first())
        assertEquals(slots[0], y("rail-computer"), 1f)
        // A plain click still opens the page.
        onNodeWithTag("nav-settings").performClick()
        onNodeWithTag("settings-Look").assertExists()
    }

    @Test
    fun aButtonHiddenWithTheRightClickComesBackTheSameWay() = runDesktopComposeUiTest(1200, 800) {
        setContent { App(library, player, Wave(library), music = music) }
        val search = y("nav-search")
        onNodeWithTag("nav-search").performMouseInput { rightClick() }
        onNodeWithTag("rail-menu-Wave").assertDoesNotExist()
        onNodeWithTag("rail-menu-Search").performClick()
        onNodeWithTag("nav-search").assertDoesNotExist()
        // The menu is still there for the next one.
        onNodeWithTag("rail-menu-Settings").performClick()
        onNodeWithTag("nav-settings").assertDoesNotExist()
        mainClock.advanceTimeBy(1_000)
        assertEquals(search, y("rail-favorites"), 1f)
        onNodeWithTag("rail-menu-Search").performClick()
        mainClock.advanceTimeBy(1_000)
        assertEquals(search, y("nav-search"), 1f)
        onNodeWithTag("rail-menu-reset").performClick()
        onNodeWithTag("nav-settings").assertExists()
        assertEquals(RailLayout(), Rail.layout)
    }

    /** Settings hidden from the settings page itself: the profile then leads there. */
    @Test
    fun hiddenSettingsAreReachedFromTheProfile() = runDesktopComposeUiTest(1200, 800) {
        setContent { App(library, player, Wave(library), music = music) }
        onNodeWithTag("nav-profile").performClick()
        mainClock.advanceTimeBy(1_000)
        onNodeWithTag("profile-settings").assertDoesNotExist()
        onNodeWithTag("nav-settings").performClick()
        onNodeWithTag("settings-Sidebar").performClick()
        mainClock.advanceTimeBy(1_000)
        onNodeWithTag("sidebar-Settings-0").performClick()
        onNodeWithTag("nav-settings").assertDoesNotExist()
        onNodeWithTag("nav-profile").performClick()
        mainClock.advanceTimeBy(1_000)
        onNodeWithTag("profile-settings").performScrollTo().performClick()
        mainClock.advanceTimeBy(1_000)
        onNodeWithTag("settings-Sidebar").assertIsDisplayed()
    }

    @Test
    fun theArrangementIsRemembered() {
        val file = File.createTempFile("settings", ".properties").apply { delete() }
        try {
            assertEquals(RailLayout(), Settings(file).rail)
            val mine = RailLayout().move(RailEntry.Favorites, RailEntry.Wave).show(RailEntry.Search, false)
            Settings(file).rail = mine
            assertEquals(mine, Settings(file).rail)
        } finally {
            file.delete()
        }
    }

    @Test
    fun aDamagedArrangementStillHasEveryButtonOnce() {
        val layout = RailLayout.parse("Search,Nonsense,-Wave,Search,-Computer")
        assertEquals(listOf(RailEntry.Search, RailEntry.Wave, RailEntry.Computer, RailEntry.Settings, RailEntry.Favorites), layout.order)
        assertTrue("волна не прячется", layout.shows(RailEntry.Wave))
        assertEquals(setOf(RailEntry.Computer), layout.hidden)
    }
}
