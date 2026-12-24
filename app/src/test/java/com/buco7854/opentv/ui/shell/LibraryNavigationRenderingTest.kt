package com.buco7854.opentv.ui.shell

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import com.buco7854.opentv.R
import com.buco7854.opentv.contract.RoomMemberDto
import com.buco7854.opentv.contract.WatchIntentPeer
import com.buco7854.opentv.core.model.ChannelKind
import com.buco7854.opentv.core.model.HubSource
import com.buco7854.opentv.data.prefs.PlayerSettings
import com.buco7854.opentv.source.CatalogGroup
import com.buco7854.opentv.source.CatalogItem
import com.buco7854.opentv.source.ContentRef
import com.buco7854.opentv.source.SourceId
import com.buco7854.opentv.ui.browse.BrowseCategories
import com.buco7854.opentv.ui.browse.BrowseChrome
import com.buco7854.opentv.ui.browse.BrowseHeading
import com.buco7854.opentv.ui.browse.BrowseScrollPosition
import com.buco7854.opentv.ui.browse.BrowseTabs
import com.buco7854.opentv.ui.browse.BrowseToolbar
import com.buco7854.opentv.ui.browse.ChannelList
import com.buco7854.opentv.ui.browse.FilterField
import com.buco7854.opentv.ui.browse.SeriesList
import com.buco7854.opentv.ui.browse.XtreamSeriesList
import com.buco7854.opentv.ui.components.PendingRows
import com.buco7854.opentv.ui.components.Pill
import com.buco7854.opentv.ui.components.PosterGrid
import com.buco7854.opentv.ui.components.PosterItem
import com.buco7854.opentv.ui.components.ScreenHeader
import com.buco7854.opentv.ui.components.ScreenTitle
import com.buco7854.opentv.ui.components.SourceLoadFailed
import com.buco7854.opentv.ui.components.SourceSignedOut
import com.buco7854.opentv.ui.components.SourceUnreachable
import com.buco7854.opentv.ui.components.kindIcon
import com.buco7854.opentv.ui.details.DetailHeader
import com.buco7854.opentv.ui.details.DetailPending
import com.buco7854.opentv.ui.details.DetailTags
import com.buco7854.opentv.ui.details.Poster
import com.buco7854.opentv.ui.home.CatalogSourceEntry
import com.buco7854.opentv.ui.home.HomeFeed
import com.buco7854.opentv.ui.home.HomeLibrary
import com.buco7854.opentv.ui.home.HomeShowcase
import com.buco7854.opentv.ui.home.HomeTitle
import com.buco7854.opentv.ui.hub.ServerAccountLinks
import com.buco7854.opentv.ui.hub.rememberHubPageOpener
import com.buco7854.opentv.ui.player.PendingControlRequest
import com.buco7854.opentv.ui.player.PendingJoinRequest
import com.buco7854.opentv.ui.player.PlayerChrome
import com.buco7854.opentv.ui.player.PlayerChromeActions
import com.buco7854.opentv.ui.player.PlayerChromeState
import com.buco7854.opentv.ui.player.TrackOption
import com.buco7854.opentv.ui.player.WatchTogetherActions
import com.buco7854.opentv.ui.player.WatchTogetherContent
import com.buco7854.opentv.ui.player.WatchTogetherState
import com.buco7854.opentv.ui.settings.SettingsNavigation
import com.buco7854.opentv.ui.settings.SettingsSection
import com.buco7854.opentv.ui.settings.ThemePicker
import com.buco7854.opentv.ui.theme.OpenTvDesign
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryNavigationRenderingTest {
    @Test
    fun `theme previews expose a single selection and support touch`() {
        var theme by mutableStateOf(PlayerSettings.THEME_DARK)
        render("settings-previews", content = {
            ThemePicker(theme) { theme = it }
        }).use { screen ->
            fun selected(label: String) = screen.clickableText(label).config[SemanticsProperties.Selected]
            assertTrue(selected("Dark"))
            assertFalse(selected("Light"))
            screen.tap(screen.clickableText("Light"))
            assertEquals(PlayerSettings.THEME_LIGHT, theme)
            assertFalse(selected("Dark"))
            assertTrue(selected("Light"))
        }
    }

    @Test
    @Config(qualifiers = "fr-w320dp-h640dp-mdpi")
    fun `compact More and settings keep actions visible on narrow phones`() {
        var settings = false
        val member = HubSource(2, "Local", "https://local.example", "one", "alex", "USER", 1)
        val admin = HubSource(3, "Cinema", "https://tv.example", "two", "alex", "ADMIN", 1)
        var opened: String? = null
        render("more-fr", width = 320, height = 640) {
            MoreMenuContent(onSettings = { settings = true }, onDownloads = {}, onLog = {},
                hubs = listOf(member, admin), activeHubId = admin.id,
                openPage = { _, url -> opened = url })
        }.use { screen ->
            screen.tap(screen.destination("Votre compte"))
            assertEquals("https://tv.example/security", opened)
            screen.tap(screen.destination("Administration"))
            assertEquals("https://tv.example/admin", opened)
            screen.tap(screen.destination("Lectures en cours"))
            assertEquals("https://tv.example/sessions", opened)
            screen.tap(screen.destination("Réglages"))
            assertTrue(settings)
            assertTrue(screen.hasText("Téléchargements"))
        }
        render("more-member-fr", width = 320, height = 640) {
            MoreMenuContent(onSettings = {}, onDownloads = {}, onLog = {},
                hubs = listOf(member, admin.copy(userId = null)), activeHubId = member.id,
                openPage = { _, url -> opened = url })
        }.use { screen ->
            screen.tap(screen.destination("Votre compte"))
            assertEquals("https://local.example/security", opened)
            assertFalse(screen.hasText("Administration"))
            assertFalse(screen.hasText("Lectures en cours"))
        }
        var selection: SettingsSection? = null
        render("settings-nav-fr", width = 320, height = 640) {
            SettingsNavigation(SettingsSection.APPEARANCE) { selection = it }
        }.use { screen ->
            listOf("Apparence", "Lecture", "Pistes", "Sous-titres", "Téléchargements", "Réseau").forEach {
                val bounds = screen.destination(it).boundsInRoot
                assertTrue(bounds.left >= 0f && bounds.right <= 320f && bounds.height >= 48f)
            }
            screen.tap(screen.destination("Réseau"))
            assertEquals(SettingsSection.NETWORK, selection)
        }
    }

    @Test
    fun `phone nav selection and hover leave the dock background clear and touch opens its destination`() {
        var selected: DockSection? = null
        render("nav-phone", content = { Scene(onSection = { selected = it }) }).use { screen ->
            val home = screen.destination("Home")
            val browse = screen.destination("Browse")
            screen.assertSpacedTargets(listOf("Home", "Browse", "Favorites", "Search", "More"), 8f)
            val before = browse.boundsInRoot
            val background = screen.backgroundAt(browse)
            assertEquals(background, screen.backgroundAt(home))
            assertTrue(home.config[SemanticsProperties.Selected])
            screen.hover(browse)
            screen.awaitBackground(browse, background)
            screen.capture("nav-phone-hover")
            assertEquals(before, screen.destination("Browse").boundsInRoot)
            assertTrue(screen.destination("Browse").boundsInRoot.left - home.boundsInRoot.right >= 8f)
            screen.tap(screen.destination("Browse"))
            screen.awaitBackground(browse, background)
            assertEquals(DockSection.BROWSE, selected)
            screen.tap(screen.destination("More"))
            assertEquals(DockSection.MORE, selected)
        }
    }

    @Test
    @Config(qualifiers = "fr-w320dp-h844dp-mdpi")
    fun `small French phone keeps five independent accessible touch targets`() {
        render("nav-phone-fr-320", width = 320, content = { Scene() }).use { screen ->
            screen.assertSpacedTargets(listOf("Accueil", "Parcourir", "Favoris", "Recherche", "Plus"), 8f)
            listOf("Accueil", "Parcourir", "Favoris", "Recherche", "Plus").forEach { name ->
                val target = screen.destination(name)
                assertTrue(target.boundsInRoot.right <= 320f)
                val layouts = mutableListOf<TextLayoutResult>()
                assertTrue(target.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
                assertFalse("Truncated navigation label: $name", layouts.any { result ->
                    (0 until result.lineCount).any(result::isLineEllipsized)
                })
            }
        }
    }

    @Test
    @Config(qualifiers = "fr-w960dp-h540dp-television-mdpi")
    fun `TV Home keeps the primary action and recent titles in reach of the remote`() {
        val titles = listOf("Le dernier train pour la côte", "Grand large", "La traversée", "Alpes", "Loin de tout")
        val feed = HomeFeed(
            SourceId.Hub(1, 2), loading = false, favorites = emptySet(),
            recent = titles.mapIndexed { index, title ->
                HomeTitle(
                    CatalogItem(ContentRef.HubContent("movie-$index"), title, null, ChannelKind.MOVIE, "Drame", progress = .55f),
                    23 * 60_000L, "Une photographe retourne en Bretagne pour retrouver les paysages de son enfance.",
                )
            },
            live = listOf(CatalogItem(ContentRef.HubContent("live"), "France UHD", null, ChannelKind.LIVE, "Direct")),
        )
        var played: CatalogItem? = null
        render("home-tv-fr", width = 960, height = 540, keyboard = true) {
            Scene(showcase = { HomeShowcase(feed, {}, {}, { played = it }, {}, { _, _ -> }, {}, {}) })
        }.use { screen ->
            assertTrue(screen.destination("Séries").boundsInRoot.bottom <= 528f)
            assertTrue(screen.destination("Séries").boundsInRoot.height >= 36f)
            val first = screen.clickableText(titles.first())
            assertTrue(first.boundsInRoot.height >= 160f && first.boundsInRoot.bottom <= 532f)
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals(feed.recent.first().item, played)
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            screen.capture("home-tv-fr-down")
            screen.awaitFocusRing(screen.clickableText(titles.first()))
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
            screen.capture("home-tv-fr-right")
            screen.awaitFocusRing(screen.clickableText(titles[1]))
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals(feed.recent[1].item, played)
            repeat(3) { screen.key(android.view.KeyEvent.KEYCODE_DPAD_RIGHT) }
            screen.awaitFocusRing(screen.clickableText(titles.last()))
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            screen.capture("home-tv-fr-live")
            screen.awaitFocusRing(screen.clickableText("Guide TV"))
            screen.focus(screen.destination("Séries"))
            repeat(2) { screen.key(android.view.KeyEvent.KEYCODE_DPAD_DOWN) }
            screen.capture("home-tv-fr-settings")
            screen.awaitFocusRing(screen.destination("Réglages"))
        }
    }

    @Test
    @Config(qualifiers = "w854dp-h480dp-television-mdpi")
    fun `compact TV keeps the rail and can enter Browse with the remote`() {
        var selected: DockSection? = null
        render("nav-tv-compact", width = 854, height = 480, keyboard = true) {
            Scene(onSection = { selected = it })
        }.use { screen ->
            val home = screen.destination("Home")
            val browse = screen.destination("Browse")
            assertTrue(browse.boundsInRoot.top - home.boundsInRoot.bottom >= 12f)
            screen.focus(home)
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            screen.awaitFocusRing(browse)
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals(DockSection.BROWSE, selected)
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-television-mdpi")
    fun `TV Browse shows the grid beside the rail and scrolls the focused row into view`() {
        render("browse-tv-posters", width = 960, height = 540, keyboard = true) {
            ScrollScene(ScrollLayout.POSTERS)
        }.use { screen ->
            assertTrue(screen.clickableText("Title 3").boundsInRoot.height >= 300f)
            assertTrue(screen.field().boundsInRoot.right < screen.button("List view").boundsInRoot.left)
            screen.focus(screen.clickableText("Title 0"))
            screen.capture("browse-tv-poster-focus")
            screen.awaitFocusRing(screen.clickableText("Title 0"))
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            screen.capture("browse-tv-poster-down")
            screen.awaitFocusRing(screen.clickableText("Title 4"))
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-television-mdpi")
    fun `TV episode controls keep play centered and next reachable`() {
        var next = false
        render("player-tv", width = 960, height = 540, keyboard = true) {
            Scaffold { padding ->
                Box(Modifier.padding(padding)) {
                    PlayerChrome(
                        PlayerChromeState(
                            title = "The last train to the coast", subtitleLine = "Season 2 · Episode 4", isLive = false,
                            playing = false, buffering = false, positionMs = 730_000, durationMs = 2_500_000,
                            scrubFraction = null, showGuide = false, showWatchTogether = true,
                            watchTogetherPending = false, pipSupported = false,
                        ),
                        PlayerChromeActions(
                            onBack = {}, onInteraction = {}, onChromeFocusChanged = {}, onTogglePlayback = {},
                            onSeekBack = {}, onSeekForward = {}, onScrub = {}, onScrubFinished = {},
                            onOpenGuide = {}, onOpenWatchTogether = {}, onOpenAudio = {}, onOpenSubtitles = {},
                            onOpenSpeed = {}, onChangeScale = {}, onEnterPip = {}, onRotate = {},
                            onPreviousEpisode = null, onNextEpisode = { next = true },
                        ),
                    )
                }
            }
        }.use { screen ->
            val play = screen.button("Play").boundsInRoot
            assertEquals(480f, play.center.x, 1f)
            assertEquals(270f, play.center.y, 1f)
            val forward = screen.button("Forward").boundsInRoot
            assertTrue(forward.left - play.right >= 24f)
            assertTrue(screen.button("Next episode").boundsInRoot.left - forward.right >= 24f)
            assertFalse(screen.nodes().any {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Rotate screen") == true
            })
            repeat(2) { screen.key(android.view.KeyEvent.KEYCODE_DPAD_RIGHT) }
            screen.capture("player-tv-focus-next")
            screen.awaitFocusRing(screen.button("Next episode"))
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            assertTrue(next)
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-television-mdpi")
    fun `TV nav focus does not grow into its neighbors and remote activation opens the next destination`() {
        var selected: DockSection? = null
        render("nav-tv", width = 1280, height = 720, keyboard = true, content = { Scene(onSection = { selected = it }) }).use { screen ->
            assertTrue(screen.destination("Settings").boundsInRoot.height >= 36f)
            screen.assertSpacedTargets(listOf("Home", "Browse", "Favorites", "Search", "More"), 12f, vertical = true)
            val homeBefore = screen.destination("Home").boundsInRoot
            screen.focus(screen.destination("Home"))
            screen.awaitFocusRing(screen.destination("Home"))
            screen.capture("nav-tv-focus-home")
            assertEquals(homeBefore, screen.destination("Home").boundsInRoot)
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            assertTrue(screen.destination("Browse").config.getOrNull(SemanticsProperties.Focused) == true)
            screen.awaitFocusRing(screen.destination("Browse"))
            screen.capture("nav-tv-focus-browse")
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals(DockSection.BROWSE, selected)
        }
    }

    @Test
    @Config(qualifiers = "fr-w320dp-h640dp-mdpi")
    fun `pending rows have one loading description and only back is interactive`() {
        var back = false
        render("server-pending-fr", width = 320, height = 640) {
            Surface(Modifier.fillMaxSize()) {
                Column {
                    ScreenHeader("Serveur", { back = true }, listOf("Cinéma · alex"))
                    PendingRows(3, Modifier.padding(horizontal = 16.dp, vertical = 14.dp))
                }
            }
        }.use { screen ->
            val pending = screen.nodes().single { it.config.contains(SemanticsProperties.ProgressBarRangeInfo) }
            assertEquals(listOf("Chargement…"), pending.config[SemanticsProperties.ContentDescription])
            assertFalse(screen.hasText("Chargement…"))
            screen.tap(screen.nodes().single { it.config.contains(SemanticsActions.OnClick) })
            assertTrue(back)
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-television-mdpi")
    fun `TV remote reaches account and admin browser shortcuts in the server workspace`() {
        val admin = HubSource(3, "Cinema", "https://tv.example/base", "two", "alex", "ADMIN", 1)
        var opened: String? = null
        render("account-tv", width = 960, height = 540, keyboard = true) {
            ServerAccountLinks(admin, { _, url -> opened = url })
        }.use { screen ->
            screen.focus(screen.destination("Your account"))
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals("https://tv.example/base/security", opened)
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            screen.awaitFocusRing(screen.destination("Administration"))
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals("https://tv.example/base/admin", opened)
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals("https://tv.example/base/sessions", opened)
            screen.capture("account-tv-focus")
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-television-mdpi")
    fun `opening account from More leaves the QR dialog visible on TV`() {
        checkTvHandoff("Your account", "security")
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-television-mdpi")
    fun `opening administration from More leaves the QR dialog visible on TV`() {
        checkTvHandoff("Administration", "admin")
    }

    private fun checkTvHandoff(label: String, path: String) {
        val admin = HubSource(3, "Cinema", "https://tv.example", "two", "alex", "ADMIN", 1)
        render("more-tv-$path", width = 960, height = 540, keyboard = true) {
            val context = androidx.compose.ui.platform.LocalContext.current
            Shadows.shadowOf(context.packageManager).setSystemFeature("android.software.leanback", true)
            MoreMenuContent(
                onSettings = {}, onDownloads = {}, onLog = {}, hubs = listOf(admin),
                activeHubId = admin.id, openPage = rememberHubPageOpener(),
            )
        }.use { screen ->
            screen.focus(screen.destination(label))
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            screen.refresh()
            val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            assertTrue(dialog?.isShowing == true)
            val window = checkNotNull(dialog.window)
            val root = views(window.decorView).filterIsInstance<RootForTest>().single().semanticsOwner.rootSemanticsNode
            assertTrue(screen.nodes(root).any {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "https://tv.example/$path" } == true
            })
        }
    }

    @Test
    @Config(qualifiers = "fr-w320dp-h640dp-mdpi")
    fun `room requests stay above members and French controls fit narrow screens`() {
        var granted = false
        val state = WatchTogetherState(
            selfId = "host",
            members = listOf(
                RoomMemberDto("host", "Me", host = true, controller = true),
                RoomMemberDto("guest", "Alex", host = false, controller = false),
            ),
            controlRequests = listOf(PendingControlRequest("guest", "Alex")),
        )
        val actions = WatchTogetherActions(
            onClose = {}, onWatchAlone = {}, onJoin = {}, onAnswerJoin = { _, _ -> },
            onRequestControl = {}, onAnswerControl = { id, allow -> granted = id == "guest" && allow },
            onSetControl = { _, _ -> }, onKick = {}, onLeave = {},
        )
        render("room-actions-fr", width = 320, height = 640, fontScale = 1.15f) {
            RoomPreview(state, actions)
        }.use { screen ->
            val accept = screen.clickableText("Autoriser")
            val role = screen.clickableText("Spectateur")
            assertTrue(accept.boundsInRoot.bottom < role.boundsInRoot.top)
            assertFalse(screen.hasText("Retirer"))
            screen.tap(role)
            screen.capture("room-manage-fr")
            val manage = screen.clickableText("Donner le contrôle")
            val allow = screen.clickableText("Autoriser")
            assertTrue("${allow.boundsInRoot} / ${manage.boundsInRoot}", allow.boundsInRoot.bottom < manage.boundsInRoot.top)
            for (target in listOf(allow, screen.clickableText("Spectateur"), manage, screen.clickableText("Retirer"), screen.clickableText("Refuser"))) {
                assertTrue(target.boundsInRoot.width >= 48f && target.boundsInRoot.height >= 48f)
                assertTrue(target.boundsInRoot.left >= 0f && target.boundsInRoot.right <= 320f)
            }
            screen.tap(allow)
            assertTrue(granted)
        }
        render("room-phone-fr", width = 390, height = 560) {
            RoomPreview(state.copy(members = state.members + RoomMemberDto("three", "Camille", false, true)), actions)
        }.use { screen ->
            assertTrue(screen.hasText("Camille"))
            screen.tap(screen.clickableText("Contrôle"))
            assertTrue(screen.hasText("Retirer le contrôle"))
        }
        render("room-viewer-fr", width = 390, height = 440, dark = false) {
            RoomPreview(state.copy(selfId = "guest", controlRequests = emptyList(),
                members = listOf(state.members.first().copy(name = "Camille"), state.members.last())), actions)
        }.use { screen ->
            assertTrue(screen.hasText("Hôte"))
            assertFalse(screen.hasText("Retirer"))
        }
    }

    @Test
    fun `join and join-request actions stay readable in both themes`() {
        val actions = WatchTogetherActions(
            onClose = {}, onWatchAlone = {}, onJoin = {}, onAnswerJoin = { _, _ -> },
            onRequestControl = {}, onAnswerControl = { _, _ -> },
            onSetControl = { _, _ -> }, onKick = {}, onLeave = {},
        )
        val offer = WatchTogetherState(peers = listOf(WatchIntentPeer("tv", "Alex")), choosing = true)
        val request = WatchTogetherState(
            selfId = "host",
            members = listOf(RoomMemberDto("host", "Me", host = true, controller = true)),
            joinRequests = listOf(PendingJoinRequest("guest", "Alex", "request", quiet = false)),
        )
        for (dark in listOf(true, false)) {
            val theme = if (dark) "dark" else "light"
            render("room-join-$theme", height = 480, dark = dark) { RoomPreview(offer, actions) }.use { screen ->
                screen.assertReadable("Join")
                screen.assertReadable("Watch alone")
            }
            render("room-join-request-$theme", height = 480, dark = dark) { RoomPreview(request, actions) }.use { screen ->
                screen.assertReadable("Accept")
                screen.assertReadable("Decline")
            }
        }
    }

    @Test
    fun `sheet windows inherit the opt-out from forced dark mode`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).get()
        // Material3 layers its sheet window over the activity theme in the same way.
        val sheet = ContextThemeWrapper(
            ContextThemeWrapper(activity, R.style.Theme_OpenTV),
            android.R.style.Theme_DeviceDefault_Dialog,
        )
        val value = android.util.TypedValue()
        assertTrue(sheet.theme.resolveAttribute(android.R.attr.forceDarkAllowed, value, true))
        assertEquals(0, value.data)
    }

    @Test
    @Config(qualifiers = "fr-w960dp-h540dp-television-mdpi")
    fun `TV room role menu is reachable without focusing remove first`() {
        var granted = false
        val state = WatchTogetherState(
            selfId = "host",
            members = listOf(
                RoomMemberDto("host", "Me", host = true, controller = true),
                RoomMemberDto("guest", "Alex", host = false, controller = false),
            ),
        )
        val actions = WatchTogetherActions(
            onClose = {}, onWatchAlone = {}, onJoin = {}, onAnswerJoin = { _, _ -> },
            onRequestControl = {}, onAnswerControl = { _, _ -> },
            onSetControl = { id, grant -> granted = id == "guest" && grant }, onKick = {}, onLeave = {},
        )
        render("room-tv-fr", width = 960, height = 540, keyboard = true) {
            RoomPreview(state, actions)
        }.use { screen ->
            screen.awaitFocusRing(screen.clickableText("Spectateur"))
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            assertTrue(screen.hasText("Donner le contrôle"))
            screen.capture("room-tv-role-fr")
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            screen.awaitFocusRing(screen.clickableText("Donner le contrôle"))
            screen.capture("room-tv-open-fr")
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            assertTrue(granted)
            assertFalse(screen.hasText("Retirer"))
            screen.awaitFocusRing(screen.clickableText("Spectateur"))
        }
    }

    @Test
    @Config(qualifiers = "fr-w320dp-h640dp-mdpi")
    fun `detail metadata wraps below the artwork on small screens`() {
        val tags = listOf("Science-fiction", "28 épisodes", "3 saisons", "★ 8.6")
        render("series-header-fr", width = 320, height = 460, fontScale = 1.15f) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.padding(20.dp)) {
                    DetailHeader(
                        artwork = { Poster(null, Icons.Outlined.VideoLibrary) },
                    ) {
                        Text("Les horizons", style = MaterialTheme.typography.headlineMedium)
                        Spacer(Modifier.height(10.dp))
                        com.buco7854.opentv.ui.details.DetailTags {
                            tags.forEach { Pill(it) }
                        }
                    }
                }
            }
        }.use { screen ->
            val bounds = tags.map { tag ->
                screen.nodes().single {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == tag } == true
                }.boundsInRoot
            }
            assertTrue(bounds.all { it.left >= 20f && it.right <= 300f && it.width > 0 })
            assertTrue(bounds.last().top > bounds.first().bottom)
        }
        render("series-pending-fr", width = 320, height = 460) {
            Surface(Modifier.fillMaxSize()) {
                DetailPending(Modifier.padding(top = 16.dp))
            }
        }.use { screen ->
            assertTrue(screen.nodes().any { it.config.contains(SemanticsProperties.ProgressBarRangeInfo) })
        }
    }

    @Test
    fun `audio options reserve a full touch target and show a single selected language`() {
        var picked = -1
        render("audio-options", width = 390, height = 360) {
            SheetPreview {
                Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
                    ScreenTitle("Audio", Modifier.padding(bottom = 12.dp))
                    listOf("English · Dolby Digital 5.1", "Français · AAC", "Español · AAC", "日本語 · AAC").forEachIndexed { index, name ->
                        TrackOption(name, selected = index == 1) { picked = index }
                    }
                }
            }
        }.use { screen ->
            val selected = screen.clickableText("Français · AAC")
            assertTrue(selected.config[SemanticsProperties.Selected])
            assertTrue(selected.boundsInRoot.height >= 48f)
            screen.tap(screen.clickableText("Español · AAC"))
            assertEquals(2, picked)
        }
    }

    @Composable
    private fun RoomPreview(state: WatchTogetherState, actions: WatchTogetherActions) =
        SheetPreview { WatchTogetherContent(state, actions) }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Composable
    private fun SheetPreview(content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Surface(
                modifier = Modifier.widthIn(max = 520.dp),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    BottomSheetDefaults.DragHandle()
                    content()
                }
            }
        }
    }

    @Test
    fun `global masthead exposes source switching and brand home on a source-less page`() {
        var chose = false
        var home = false
        render("nav-header-light", dark = false) {
            Scene(onChoose = { chose = true }, onHome = { home = true })
        }.use { screen ->
            val source = screen.nodes().single {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { label -> label.contains("Family library") && label.contains("Switch playlist") } == true
            }
            assertTrue(source.config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(chose)
            val brand = screen.nodes().single {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("OpenTV · Home") == true
            }
            assertTrue(brand.config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(home)
        }
    }

    @Test
    fun `disabled source-dependent destinations remain unavailable while Home Favorites and More work`() {
        render("nav-empty", content = { Scene(hasPlaylist = false) }).use { screen ->
            assertTrue(screen.destination("Browse").config.contains(SemanticsProperties.Disabled))
            assertTrue(screen.destination("Search").config.contains(SemanticsProperties.Disabled))
            assertFalse(screen.destination("Home").config.contains(SemanticsProperties.Disabled))
            assertFalse(screen.destination("Favorites").config.contains(SemanticsProperties.Disabled))
            assertFalse(screen.destination("More").config.contains(SemanticsProperties.Disabled))
        }
    }

    @Test
    @Config(qualifiers = "fr-w384dp-h800dp-mdpi")
    fun `category filter follows the totals directly on French phones`() {
        render("browse-categories-fr-phone", width = 384, height = 800) {
            Scaffold(
                topBar = { OpenTvMasthead("Maestro", true, {}, {}) },
                bottomBar = { OpenTvDock(true, DockSection.BROWSE, {}) },
            ) { padding ->
                Box(Modifier.padding(padding).fillMaxSize()) {
                    BrowseCategories(listOf(CatalogGroup("FR | GÉNÉRALISTE", 153), CatalogGroup("FR | CULTURE", 154)), null,
                        header = {
                            BrowseChrome("Parcourir", ChannelKind.LIVE,
                                mapOf(ChannelKind.LIVE to 13641, ChannelKind.MOVIE to 35233, ChannelKind.SERIES to 5663),
                                null, false, "", true, null, {}, null, {}, true)
                        }, onSelect = {})
                }
            }
        }.use { screen ->
            val tabs = screen.destination("Direct").boundsInRoot
            assertTrue(screen.field().boundsInRoot.top - tabs.bottom in 0f..24f)
            assertTrue(screen.destination("Séries").boundsInRoot.right <= 384f)
        }
    }

    @Test
    fun `Browse tabs retain zero and unknown counts and stay separated under focus`() {
        var chosen: Int? = null
        render("browse-tabs", keyboard = true) {
            BrowseTabs(ChannelKind.LIVE, mapOf(ChannelKind.LIVE to 20, ChannelKind.MOVIE to 0)) { chosen = it }
        }.use { screen ->
            assertTrue(screen.hasText("0"))
            assertTrue(screen.hasText("—"))
            val live = screen.destination("Live")
            val movies = screen.destination("Movies")
            assertTrue(movies.boundsInRoot.left - live.boundsInRoot.right >= 24f)
            screen.focus(movies)
            screen.awaitFocusRing(screen.destination("Movies"))
            screen.capture("browse-tabs-focus")
            assertTrue(screen.destination("Movies").boundsInRoot.left - screen.destination("Live").boundsInRoot.right >= 24f)
            assertTrue(screen.destination("Movies").config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(ChannelKind.MOVIE, chosen)
        }
    }

    @Test
    fun `Browse categories use the same two-column phone cards and open the selected category`() {
        var selected: String? = null
        render("browse-categories") {
            BrowseCategories(listOf(CatalogGroup("News", 20), CatalogGroup("Sports", 8), CatalogGroup("Documentaries", 12)), null) { selected = it }
        }.use { screen ->
            val news = screen.clickableText("News")
            val sports = screen.clickableText("Sports")
            assertEquals(news.boundsInRoot.top, sports.boundsInRoot.top)
            assertTrue(sports.boundsInRoot.left - news.boundsInRoot.right >= 8f)
            assertTrue(sports.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals("Sports", selected)
        }
    }

    @Test
    @Config(qualifiers = "fr-w320dp-h844dp-mdpi")
    fun `long French category has a separate reachable toolbar on the narrowest phone`() {
        val title = "Films et documentaires · Histoire, sciences et civilisations"
        var backed = false
        var grid by mutableStateOf(false)
        render("category-header-fr-320", width = 320) {
            BrowseScene(title, grid = grid, onBack = { backed = true }, onToggle = { grid = !grid })
        }.use { screen ->
            screen.assertCategoryToolbar(title, "Vue grille")
            screen.tap(screen.button("Vue grille"))
            assertTrue(grid)
            assertTrue(screen.button("Vue liste").boundsInRoot.width >= 48f)
            screen.tap(screen.button("Retour"))
            assertTrue(backed)
        }
    }

    @Test
    fun `long phone category title does not share space with view controls`() {
        val title = "International cinema · Independent films and documentaries"
        render("category-header-390") { BrowseScene(title) }.use { screen ->
            screen.assertCategoryToolbar(title, "Grid view")
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-television-mdpi")
    fun `wide category toolbar supports independent D-pad focus and activation`() {
        val title = "Cinema, documentaries and international series for the whole family"
        var grid = false
        render("category-header-tv", width = 1280, height = 720, keyboard = true) {
            BrowseScene(title, wide = true, onToggle = { grid = true })
        }.use { screen ->
            screen.assertCategoryToolbar(title, "Grid view")
            val before = screen.button("Grid view").boundsInRoot
            screen.focus(screen.button("Grid view"))
            screen.awaitFocusRing(screen.button("Grid view"))
            screen.capture("category-header-tv-focus")
            assertEquals(before, screen.button("Grid view").boundsInRoot)
            screen.key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            assertTrue(grid)
        }
    }

    @Test
    fun `double sized category text keeps actions visible and separate`() {
        val title = "Independent cinema and documentaries from around the world"
        render("category-header-font-200", fontScale = 2f) { BrowseScene(title) }.use { screen ->
            screen.assertCategoryToolbar(title, "Grid view")
            assertTrue(screen.button("Grid view").boundsInRoot.bottom < 844f)
        }
    }

    @Test
    fun `compact utility header grows for long translated titles and keeps its back action reachable`() {
        val title = "Paramètres du serveur et des téléchargements"
        listOf(1f, 2f).forEach { scale ->
            var backed = false
            render(if (scale == 1f) "utility-header" else "utility-header-font-200", fontScale = scale) {
                ScreenHeader(title, onBack = { backed = true }, supportingText = listOf("Home server · Family library"))
            }.use { screen ->
                val heading = screen.nodes().single { it.config.contains(SemanticsProperties.Heading) }
                val back = screen.button("Back")
                assertTrue(heading.boundsInRoot.left >= back.boundsInRoot.right + 8f)
                val layouts = mutableListOf<TextLayoutResult>()
                assertTrue(heading.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
                assertEquals(20f, layouts.single().layoutInput.style.fontSize.value, .01f)
                assertEquals(Color(0xFFF5F5F5), layouts.single().layoutInput.style.color)
                assertTrue(back.boundsInRoot.width >= 48f && back.boundsInRoot.height >= 48f)
                screen.tap(back)
                assertTrue(backed)
            }
        }
    }

    @Test
    fun `all Browse containers scroll the complete header out and return it with its filter`() {
        ScrollLayout.entries.forEach { layout ->
            var filter by mutableStateOf("")
            render("scroll-${layout.name.lowercase()}-top") { ScrollScene(layout, filter = filter, onFilter = { filter = it }) }.use { screen ->
                assertTrue(screen.hasText("Scrollable catalog"))
                screen.setText("Title")
                assertEquals("Title", filter)
                screen.swipeUp()
                screen.swipeUp()
                screen.capture("scroll-${layout.name.lowercase()}-away")
                assertFalse("Pinned header in $layout", screen.hasText("Scrollable catalog"))
                assertFalse("Pinned filter in $layout", screen.nodes().any { it.config.contains(SemanticsActions.SetText) })
                assertTrue(screen.hasText("OpenTV"))
                assertTrue(screen.hasText("More"))
                screen.scrollTo(0)
                assertTrue(screen.hasText("Scrollable catalog"))
                assertEquals("Title", screen.field().config[SemanticsProperties.EditableText].text)
            }
        }
    }

    @Test
    fun `loading empty and failed results retain the same focused filter in every Browse host`() {
        ScrollLayout.entries.forEach { layout ->
            var phase by mutableStateOf(0)
            var filter by mutableStateOf("")
            render("scroll-${layout.name.lowercase()}-states") { ScrollScene(layout, phase = phase, filter = filter, onFilter = { filter = it }) }.use { screen ->
                screen.focus(screen.field())
                screen.setText("Title")
                val fieldId = screen.field().id
                listOf(1, 2, 3, 4, 5, 0).forEach { next ->
                    phase = next
                    screen.refresh()
                    val field = screen.field()
                    assertEquals("Header was replaced for $layout/$next", fieldId, field.id)
                    assertEquals("Title", field.config[SemanticsProperties.EditableText].text)
                    assertTrue("Filter focus was lost for $layout/$next", field.config[SemanticsProperties.Focused])
                }
                screen.setText("Title 2")
                assertEquals("Title 2", filter)
            }
        }
    }

    @Test
    fun `poster and row pagination only starts when the footer enters the viewport and keeps appended rows`() {
        listOf(ScrollLayout.POSTERS, ScrollLayout.LIVE).forEach { layout ->
            var count by mutableStateOf(40)
            var hasMore by mutableStateOf(true)
            var requests = 0
            render("scroll-${layout.name.lowercase()}-paging") {
                ScrollScene(layout, count = count, hasMore = hasMore, onLoadMore = { requests++; count = 80; hasMore = false })
            }.use { screen ->
                assertEquals(0, requests)
                screen.scrollTo(41) // Header + 40 content items + the full-span page sentinel.
                assertEquals(1, requests)
                assertFalse(screen.hasText("Scrollable catalog"))
                screen.scrollTo(80)
                assertTrue(screen.hasText("Title 79"))
                assertEquals(1, requests)
            }
        }
    }

    @Test
    fun `source category and view changes restore their own saved Browse position`() {
        var source by mutableStateOf<SourceId>(SourceId.LocalPlaylist(1))
        var group by mutableStateOf("Cinema")
        var layout by mutableStateOf(ScrollLayout.POSTERS)
        render("scroll-restoration") { ScrollScene(layout, source = source, group = group) }.use { screen ->
            screen.scrollTo(25)
            val position = screen.scrollPosition()
            source = SourceId.LocalPlaylist(2)
            screen.refresh()
            assertTrue(screen.hasText("Scrollable catalog"))
            screen.scrollTo(9)
            source = SourceId.LocalPlaylist(1)
            screen.refresh()
            assertEquals(position, screen.scrollPosition(), .1f)
            group = "Family"
            screen.refresh()
            assertTrue(screen.hasText("Scrollable catalog"))
            group = "Cinema"
            screen.refresh()
            assertEquals(position, screen.scrollPosition(), .1f)
            layout = ScrollLayout.MOVIES
            screen.refresh()
            assertTrue(screen.hasText("Scrollable catalog"))
            layout = ScrollLayout.POSTERS
            screen.refresh()
            assertEquals(position, screen.scrollPosition(), .1f)
        }
    }

    private enum class ScrollLayout { CATEGORIES, POSTERS, LIVE, MOVIES, SERIES, XTREAM }

    @Composable
    private fun ScrollScene(
        layout: ScrollLayout,
        phase: Int = 0,
        filter: String = "",
        onFilter: (String) -> Unit = {},
        count: Int = 80,
        hasMore: Boolean = false,
        onLoadMore: () -> Unit = {},
        source: SourceId = SourceId.LocalPlaylist(1),
        group: String = "Cinema",
    ) {
        val kind = when (layout) {
            ScrollLayout.LIVE -> ChannelKind.LIVE
            ScrollLayout.SERIES, ScrollLayout.XTREAM -> ChannelKind.SERIES
            else -> ChannelKind.MOVIE
        }
        val status: (@Composable () -> Unit)? = when (phase) {
            1 -> ({ CircularProgressIndicator() })
            3 -> ({ SourceUnreachable(onRetry = {}) })
            4 -> ({ SourceLoadFailed(null, {}) })
            5 -> ({ SourceSignedOut(onSignIn = {}) })
            else -> null
        }
        val header: @Composable () -> Unit = {
            BrowseChrome("Scrollable catalog", kind, mapOf(kind to count), "$count titles", layout == ScrollLayout.POSTERS,
                filter, true, {}, {}, {}, onFilter, layout == ScrollLayout.CATEGORIES)
        }
        val rows = if (phase == 0) List(count) { index ->
            CatalogItem(ContentRef.LocalUrl("https://test.invalid/$index", index.toLong() + 1), "Title $index", null, kind, group)
        } else emptyList()
        val wide = useLibraryRail(LocalConfiguration.current)
        Scaffold(
            topBar = { if (!wide) OpenTvMasthead("Family library", true, {}, {}) },
            bottomBar = { if (!wide) OpenTvDock(true, DockSection.BROWSE, {}) },
        ) { padding ->
            Row(Modifier.padding(padding).fillMaxSize()) {
                if (wide) TestRail(DockSection.BROWSE)
                BrowseScrollPosition(source, kind, if (layout == ScrollLayout.CATEGORIES) null else group, layout == ScrollLayout.POSTERS) {
                    when (layout) {
                        ScrollLayout.CATEGORIES -> BrowseCategories(rows.map { CatalogGroup(it.title, 1) }, null, header, status) {}
                        ScrollLayout.POSTERS -> PosterGrid(rows, kindIcon(kind), {},
                            keyOf = { it.ref.toString() }, poster = { PosterItem(it.ref.toString(), null, it.title, null) },
                            hasMore = hasMore, onLoadMore = onLoadMore, header = header, status = status)
                        ScrollLayout.LIVE, ScrollLayout.MOVIES -> ChannelList(source, rows, emptyMap(), emptySet(), emptyMap(), emptySet(), {}, {}, null, null,
                            hasMore, false, onLoadMore, header, status)
                        ScrollLayout.SERIES -> SeriesList(rows, emptySet(), {}, {}, hasMore, false, onLoadMore, header, status)
                        ScrollLayout.XTREAM -> XtreamSeriesList(rows, emptySet(), {}, {}, hasMore, false, onLoadMore, header, status)
                    }
                }
            }
        }
    }

    @Composable
    private fun BrowseScene(
        title: String,
        wide: Boolean = false,
        grid: Boolean = false,
        onBack: () -> Unit = {},
        onToggle: () -> Unit = {},
    ) {
        Scaffold(
            topBar = { if (!wide) OpenTvMasthead("Family library", true, {}, {}) },
            bottomBar = { if (!wide) OpenTvDock(true, DockSection.BROWSE, {}) },
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 1180.dp).fillMaxSize()) {
                    BrowseCategories(listOf(CatalogGroup("International cinema", 120), CatalogGroup("Documentaries", 80)), null,
                        header = { BrowseChrome(title, ChannelKind.MOVIE,
                            mapOf(ChannelKind.LIVE to 20, ChannelKind.MOVIE to 120, ChannelKind.SERIES to 80),
                            "120 films", grid, "", true, onBack, {}, onToggle, {}, false) }, onSelect = {})
                }
            }
        }
    }

    @Composable
    private fun Scene(
        hasPlaylist: Boolean = true,
        onSection: (DockSection) -> Unit = {},
        onChoose: () -> Unit = {},
        onHome: () -> Unit = {},
        showcase: (@Composable () -> Unit)? = null,
    ) {
        val wide = useLibraryRail(LocalConfiguration.current)
        Scaffold(
            topBar = { if (!wide) OpenTvMasthead("Family library", hasPlaylist, onHome, onChoose) },
            bottomBar = { if (!wide) OpenTvDock(hasPlaylist, DockSection.HOME, onSection) },
        ) { padding ->
            Row(Modifier.padding(padding).fillMaxSize()) {
                if (wide) TestRail(DockSection.HOME, hasPlaylist, onChoose, onSection)
                HomeLibrary(listOf(CatalogSourceEntry(SourceId.LocalPlaylist(1), "Family library", itemCount = 240)), false, 0, false, {}, {}, {}, {}, showcase)
            }
        }
    }

    @Composable
    private fun TestRail(
        active: DockSection,
        hasPlaylist: Boolean = true,
        onChoose: () -> Unit = {},
        onSection: (DockSection) -> Unit = {},
    ) {
        LibraryRail("Family library", hasPlaylist, hasPlaylist, active, onChoose,
            onSection, {}, {}, {}, downloadsActive = false, settingsActive = false)
    }

    private fun render(
        name: String,
        width: Int = 390,
        height: Int = 844,
        dark: Boolean = true,
        keyboard: Boolean = false,
        fontScale: Float = 1f,
        content: @Composable () -> Unit,
    ): Screen {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        // Drive recomposition explicitly: manual measure/layout alone does not deliver frames.
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(Dispatchers.Main.immediate + clock)
        val recomposer = Recomposer(scope.coroutineContext)
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        activity.setContent(parent = recomposer) {
            if (keyboard) {
                val inputMode = LocalInputModeManager.current
                SideEffect { inputMode.requestInputMode(InputMode.Keyboard) }
            }
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                OpenTvDesign(dark, content)
            }
        }
        controller.visible().windowFocusChanged(true)
        val decor = activity.window.decorView
        val settle = {
            Snapshot.sendApplyNotifications()
            repeat(6) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(80))
                Snapshot.sendApplyNotifications()
                clock.sendFrame(SystemClock.uptimeMillis() * 1_000_000)
                decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                decor.layout(0, 0, width, height)
            }
        }
        settle()
        val owner = views(decor).filterIsInstance<RootForTest>().single()
        return Screen({ owner.semanticsOwner.rootSemanticsNode }, owner, owner as View, decor, settle) {
            controller.pause().stop().destroy()
            recomposer.cancel()
            scope.cancel()
        }
            .also { it.capture(name) }
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) repeat(view.childCount) { yieldAll(views(view.getChildAt(it))) }
    }

    private class Screen(
        private val root: () -> SemanticsNode,
        private val owner: RootForTest,
        private val view: View,
        private val decor: View,
        private val settle: () -> Unit,
        private val dispose: () -> Unit,
    ) : AutoCloseable {
        fun nodes(node: SemanticsNode = root()): Sequence<SemanticsNode> = walk(node)
        private fun walk(node: SemanticsNode): Sequence<SemanticsNode> = sequence {
            yield(node)
            node.children.forEach { yieldAll(walk(it)) }
        }
        fun hasText(label: String) = nodes().any { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true }
        fun clickableText(label: String) = nodes().single {
            it.config.contains(SemanticsActions.OnClick) && it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
        }
        fun button(description: String) = nodes().single {
            it.config.contains(SemanticsActions.OnClick) && it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(description) == true
        }
        fun assertCategoryToolbar(title: String, view: String) {
            val heading = nodes().single {
                it.config.contains(SemanticsProperties.Heading) && it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == title } == true
            }
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(heading.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
            assertFalse("Category title was truncated", layouts.any { result -> (0 until result.lineCount).any(result::isLineEllipsized) })
            button(view).let { action ->
                assertTrue(action.boundsInRoot.top >= heading.boundsInRoot.bottom)
                assertTrue(action.boundsInRoot.width >= 48f && action.boundsInRoot.height >= 48f)
                assertTrue(action.boundsInRoot.left >= 0 && action.boundsInRoot.right <= decor.width)
            }
        }
        fun refresh() = settle()
        fun field() = nodes().single { it.config.contains(SemanticsActions.SetText) }
        fun setText(text: String) {
            assertTrue(field().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text)))
            settle()
        }
        private fun scroller() = nodes().single {
            it.config.contains(SemanticsProperties.VerticalScrollAxisRange) && it.config.contains(SemanticsActions.ScrollToIndex)
        }
        fun scrollPosition() = scroller().config[SemanticsProperties.VerticalScrollAxisRange].value()
        fun scrollTo(index: Int) {
            assertTrue(scroller().config[SemanticsActions.ScrollToIndex].action!!.invoke(index))
            settle()
        }
        fun swipeUp() {
            val start = SystemClock.uptimeMillis()
            val x = decor.width / 2f
            fun send(action: Int, y: Float) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0)
                view.dispatchTouchEvent(event)
                event.recycle()
                settle()
            }
            send(MotionEvent.ACTION_DOWN, 700f)
            repeat(10) { send(MotionEvent.ACTION_MOVE, 700f - (it + 1) * 50f) }
            send(MotionEvent.ACTION_UP, 200f)
        }
        fun destination(label: String) = nodes().single {
            it.config.contains(SemanticsActions.OnClick) &&
                it.config.getOrNull(SemanticsProperties.Role) in setOf(Role.Tab, Role.Button) &&
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
        }
        fun assertSpacedTargets(labels: List<String>, gap: Float, vertical: Boolean = false) {
            val targets = labels.map(::destination)
            targets.forEach { assertTrue(it.boundsInRoot.width >= 48f && it.boundsInRoot.height >= 48f) }
            targets.zipWithNext().forEach { (first, second) ->
                val distance = if (vertical) second.boundsInRoot.top - first.boundsInRoot.bottom
                    else second.boundsInRoot.left - first.boundsInRoot.right
                assertTrue("Crowded $first / $second", distance >= gap - .1f)
            }
        }
        fun focus(node: SemanticsNode) {
            view.requestFocus()
            assertTrue(node.config[SemanticsActions.RequestFocus].action!!.invoke())
            settle()
        }
        fun key(keyCode: Int) {
            owner.sendKeyEvent(KeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, keyCode)))
            owner.sendKeyEvent(KeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, keyCode)))
            settle()
        }
        fun hover(node: SemanticsNode) {
            val point = node.boundsInRoot.center
            val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
            val coordinates = MotionEvent.PointerCoords().apply { x = point.x; y = point.y }
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_ENTER, 1, arrayOf(properties), arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
            // AndroidComposeView exposes this override publicly; View declares it protected.
            view.javaClass.getMethod("dispatchHoverEvent", MotionEvent::class.java).invoke(view, event)
            event.recycle()
            settle()
        }
        fun tap(node: SemanticsNode) {
            val point = node.boundsInRoot.center
            val now = SystemClock.uptimeMillis()
            listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { action ->
                val event = MotionEvent.obtain(now, now + action, action, point.x, point.y, 0)
                view.dispatchTouchEvent(event)
                event.recycle()
            }
            settle()
        }
        private inline fun <T> withFrame(read: (Bitmap) -> T): T {
            val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
            return try {
                decor.draw(Canvas(bitmap))
                read(bitmap)
            } finally {
                bitmap.recycle()
            }
        }
        // Drawing commits Compose placement after a menu expands. Only saving the PNG
        // is optional, so CI sees the same bounds and D-pad targets as preview runs.
        fun capture(name: String) = withFrame { bitmap ->
            System.getenv("OPENTV_SCREENSHOT_DIR")?.let { directory ->
                File(directory).mkdirs()
                File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            Unit
        }
        /** The label's strongest rendered contrast with its own button, at the WCAG AA text level. */
        fun assertReadable(label: String) {
            val contrast = withFrame { bitmap ->
                val bounds = clickableText(label).boundsInRoot
                val rows = bounds.top.toInt() + 8 until bounds.bottom.toInt() - 8
                val columns = bounds.left.toInt() + 8 until bounds.right.toInt() - 8
                val background = bitmap.getPixel(columns.first, bounds.center.y.toInt())
                rows.maxOf { y -> columns.maxOf { x -> ColorUtils.calculateContrast(bitmap.getPixel(x, y), background) } }
            }
            assertTrue("$label contrast is $contrast", contrast >= 4.5)
        }
        fun backgroundAt(node: SemanticsNode): Int = pixel(node, 6)
        fun awaitBackground(node: SemanticsNode, expected: Int) = awaitPixel(node, 6, expected)
        fun awaitFocusRing(node: SemanticsNode) = awaitPixel(node, 1, 0xff8fa8ff.toInt())
        private fun awaitPixel(node: SemanticsNode, inset: Int, expected: Int) {
            val deadline = System.nanoTime() + 1_000_000_000L
            while (pixel(node, inset) != expected && System.nanoTime() < deadline) {
                settle()
                Thread.yield()
            }
            assertEquals("Rendered control at ${node.boundsInRoot}", expected, pixel(node, inset))
        }
        private fun pixel(node: SemanticsNode, inset: Int): Int = withFrame { bitmap ->
            // D-pad scrolling can move the target during draw. Sample the position of this frame.
            val bounds = node.boundsInRoot
            bitmap.getPixel(bounds.center.x.toInt(), bounds.top.toInt() + inset)
        }
        override fun close() = dispose()
    }
}
