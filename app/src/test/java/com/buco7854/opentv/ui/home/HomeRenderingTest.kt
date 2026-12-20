package com.buco7854.opentv.ui.home

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import com.buco7854.opentv.core.model.HubSource
import com.buco7854.opentv.core.model.ChannelKind
import com.buco7854.opentv.source.CatalogItem
import com.buco7854.opentv.source.ContentRef
import com.buco7854.opentv.ui.shell.ConnectedServerCard
import com.buco7854.opentv.ui.hub.HubWorkspaceState
import com.buco7854.opentv.ui.hub.ServerWorkspaceHeader
import com.buco7854.opentv.ui.hub.ServerPlaylistSection
import androidx.compose.material3.Text
import com.buco7854.opentv.hub.HubSignInState
import com.buco7854.opentv.ui.hub.SignInIntroduction
import com.buco7854.opentv.ui.hub.UrlEntryStep
import com.buco7854.opentv.ui.hub.PasswordStep
import com.buco7854.opentv.source.SourceId
import com.buco7854.opentv.ui.shell.DockSection
import com.buco7854.opentv.ui.shell.LibraryRail
import com.buco7854.opentv.ui.shell.OpenTvDock
import com.buco7854.opentv.ui.shell.OpenTvMasthead
import com.buco7854.opentv.ui.shell.PlaylistPickerContent
import com.buco7854.opentv.ui.shell.PlaylistSelector
import com.buco7854.opentv.ui.theme.OpenTvDesign
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real Compose layout catches Android saveable-key errors which pure state tests cannot. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeRenderingTest {
    @Test
    @Config(qualifiers = "fr-w320dp-h844dp-mdpi")
    fun `narrow French Home separates headings actions and cards`() {
        val source = SourceId.Hub(1, 2)
        val title = CatalogItem(ContentRef.HubContent("film"), "Le voyage", null, ChannelKind.MOVIE, "Drame")
        val feed = HomeFeed(
            source, loading = false, favorites = emptySet(),
            recent = listOf(HomeTitle(title, 23 * 60_000L), HomeTitle(title.copy(ref = ContentRef.HubContent("next"), title = "Suite"))),
            live = listOf(CatalogItem(ContentRef.HubContent("live"), "France UHD", null, ChannelKind.LIVE, "Direct")),
        )
        render("home-compact-fr", dark = true, width = 320) {
            Surface(Modifier.fillMaxSize()) {
                HomeLibrary(listOf(CatalogSourceEntry(source, "Famille")), false, 0, false, {}, {}, {}, {}) {
                    HomeShowcase(feed, {}, {}, {}, {}, { _, _ -> }, {}, {})
                }
            }
        }.use { screen ->
            fun bounds(text: String) = screen.nodes().single { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
            }.boundsInRoot
            val resume = bounds("Reprendre")
            val details = bounds("Détails")
            assertEquals(resume.top, details.top, 1f)
            assertTrue(details.left - resume.right >= 8f)
            assertTrue(bounds("Tout voir").left - bounds("Reprendre la lecture").right >= 12f)
            assertTrue(bounds("Guide TV").left - bounds("En ce moment").right >= 12f)
            assertTrue(bounds("France UHD").top - bounds("Guide TV").bottom >= 8f)
        }
    }

    @Test
    fun `phone showcase leaves search to the dock and offers resume details and live`() {
        val source = SourceId.Hub(1, 2)
        val episode = CatalogItem(
            ContentRef.HubContent("episode"), "The long way home", null, ChannelKind.SERIES, "Drama",
            season = 1, episode = 3, progress = .55f,
        )
        val film = CatalogItem(ContentRef.HubContent("film"), "The crossing", null, ChannelKind.MOVIE, "Cinema", progress = .25f)
        val live = CatalogItem(ContentRef.HubContent("station"), "Summit", null, ChannelKind.LIVE, "Sports")
        val feed = HomeFeed(
            source, recent = listOf(HomeTitle(episode, 21 * 60_000L), HomeTitle(film, 44 * 60_000L)),
            live = listOf(live), favorites = setOf("station"), loading = false,
        )
        var played: CatalogItem? = null
        var opened: CatalogItem? = null
        render("home-showcase", dark = true) {
            Surface(Modifier.fillMaxSize()) {
                HomeLibrary(listOf(CatalogSourceEntry(source, "My library")), false, 0, false, {}, {}, {}, {}) {
                    HomeShowcase(feed, {}, {}, { played = it }, { opened = it }, { _, _ -> }, {}, {})
                }
            }
        }.use { screen ->
            assertNull(played)
            assertFalse(screen.hasText("Search your library"))
            for (label in listOf("Continue watching", "On now", "TV guide")) {
                assertTrue("Missing $label", screen.hasText(label))
            }
            fun click(label: String) {
                val control = screen.nodes().first { node ->
                    node.config.contains(SemanticsActions.OnClick) &&
                        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
                }
                assertTrue(control.config[SemanticsActions.OnClick].action!!.invoke())
            }
            click("Resume")
            assertEquals(episode, played)
            click("Details")
            assertEquals(episode, opened)
            click("Summit")
            assertEquals(live, played)
        }
    }

    @Test
    fun `rendered Home stays put until the user explicitly opens a source`() {
        var opened: SourceId? = null
        render("home-dark", dark = true) { wide ->
            Library(wide, onOpenSource = { opened = it })
        }.use { screen ->
            assertNull(opened)
            val source = screen.nodes().single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "Family library" } == true &&
                    it.config.contains(SemanticsActions.OnClick) &&
                    !it.config.contains(SemanticsProperties.ContentDescription)
            }
            assertTrue(source.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(SourceId.LocalPlaylist(1), opened)
            listOf("Home", "Browse", "Favorites", "Search", "More").forEach { label ->
                assertTrue("Missing navigation: $label", screen.hasText(label))
            }
        }
    }

    @Test
    fun `light Home renders the same source choices`() {
        render("home-light", dark = false) { Library(it) {} }.use { screen ->
            assertTrue(screen.hasText("Weekend cinema"))
            assertTrue(screen.hasText("Your playlists"))
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-mdpi")
    fun `wide navigation keeps the same five destinations`() {
        render("home-wide", dark = true, width = 1280, height = 720) { Library(it) {} }.use { screen ->
            listOf("Home", "Browse", "Favorites", "Search", "More").forEach { label ->
                assertTrue("Missing wide navigation: $label", screen.hasText(label))
            }
            assertTrue(screen.hasText("Family library"))
        }
    }

    @Test
    fun `pending discovery never presents an existing library as first run`() {
        render("home-loading", dark = true) {
            HomeLibrary(emptyList(), loading = true, unreachableHubs = 0, busy = false, {}, {}, {}, {})
        }.use { screen ->
            assertTrue(screen.nodes().any { it.config.contains(SemanticsProperties.ProgressBarRangeInfo) })
            assertFalse(screen.hasText("Loading…"))
            assertFalse(screen.hasText("Connect a server"))
            assertFalse(screen.hasText("Add your first playlist"))
        }
    }

    @Test
    fun `adding a playlist is a separate labeled action from opening an existing source`() {
        var opened: SourceId? = null
        var added = false
        render("home-create-actions", dark = true) {
            Surface(Modifier.fillMaxSize()) {
                HomeLibrary(
                    listOf(CatalogSourceEntry(SourceId.LocalPlaylist(1), "Family library", itemCount = 240)),
                    loading = false, unreachableHubs = 0, busy = false,
                    onOpenSource = { opened = it }, onConnectHub = {}, onAddPlaylist = { added = true }, onRetry = {},
                )
            }
        }.use { screen ->
            val create = screen.nodes().single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "Add playlist on this device" } == true &&
                    it.config.contains(SemanticsActions.OnClick)
            }
            assertTrue(create.config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(added)
            assertNull(opened)
        }
    }

    @Test
    fun `playlist chooser identifies the current source and only selects existing sources`() {
        var chosen: SourceId? = null
        val current = SourceId.LocalPlaylist(1)
        val remote = SourceId.Hub(2, 8)
        render("playlist-picker-dark", dark = true) {
            Surface(Modifier.fillMaxSize()) {
                PlaylistPickerContent(
                    sources = listOf(
                        CatalogSourceEntry(current, "Family library", itemCount = 240),
                        CatalogSourceEntry(remote, "Weekend cinema", "Home server", 1280),
                    ),
                    selectedSource = current, loading = false, unreachableHubs = 0,
                    onChoose = { chosen = it }, onDismiss = {}, onManage = {}, onRetry = {},
                )
            }
        }.use { screen ->
            assertTrue(screen.hasText("Manage playlists and servers"))
            val checked = screen.nodes().single { it.config.getOrNull(SemanticsProperties.Selected) == true }
            assertTrue(checked.config[SemanticsProperties.Text].any { it.text == "Family library" })
            assertNull(chosen)
            assertFalse(screen.hasText("Add playlist"))
            assertFalse(screen.hasText("Connect a server"))
            assertFalse(screen.hasText("Settings"))
            val remoteRow = screen.nodes().single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "Weekend cinema" } == true &&
                    it.config.contains(SemanticsActions.OnClick)
            }
            assertTrue(remoteRow.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(remote, chosen)
        }
    }

    @Test
    fun `pending chooser stays manageable and never offers a placeholder playlist`() {
        render("playlist-picker-pending", dark = false) {
            Surface(Modifier.fillMaxSize()) {
                PlaylistPickerContent(emptyList(), selectedSource = null, loading = true, unreachableHubs = 0,
                    onChoose = {}, onDismiss = {}, onManage = {}, onRetry = {})
            }
        }.use { screen ->
            assertTrue(screen.hasText("Manage playlists and servers"))
            assertTrue(screen.nodes().any { it.config.contains(SemanticsProperties.ProgressBarRangeInfo) })
            assertFalse(screen.hasText("Loading…"))
            assertFalse(screen.hasText("No playlists are available."))
            assertFalse(screen.nodes().any { it.config.contains(SemanticsProperties.Selected) })
        }
    }

    @Test
    fun `server refresh keeps existing playlists visible without placeholders`() {
        val existing = CatalogSourceEntry(SourceId.Hub(4, 8), "Cinema", itemCount = 120)
        render("server-refresh", dark = true) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.padding(24.dp)) {
                    ServerPlaylistSection(
                        HubWorkspaceState(playlists = listOf(existing), loading = true),
                        onRetry = {}, onManage = null,
                    ) { Text(it.title, modifier = Modifier.padding(16.dp)) }
                }
            }
        }.use { screen ->
            assertTrue(screen.hasText("Cinema"))
            assertFalse(screen.nodes().any { it.config.contains(SemanticsProperties.ProgressBarRangeInfo) })
            assertFalse(screen.hasText("Loading…"))
        }
    }

    @Test
    fun `unreachable chooser offers retry without offering account creation`() {
        var retried = false
        render("playlist-picker-offline", dark = false) {
            Surface(Modifier.fillMaxSize()) {
                PlaylistPickerContent(emptyList(), selectedSource = null, loading = false, unreachableHubs = 1,
                    onChoose = {}, onDismiss = {}, onManage = {}, onRetry = { retried = true })
            }
        }.use { screen ->
            assertFalse(screen.hasText("Add playlist"))
            assertFalse(screen.hasText("Connect a server"))
            val retry = screen.nodes().single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "Retry" } == true &&
                    it.config.contains(SemanticsActions.OnClick)
            }
            assertTrue(retry.config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(retried)
        }
    }

    @Test
    fun `playlist selector names the current playlist and opens only its chooser`() {
        var opened = false
        render("playlist-selector-light", dark = false) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.padding(24.dp)) {
                    PlaylistSelector("Family library") { opened = true }
                }
            }
        }.use { screen ->
            val selector = screen.nodes().single {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { name -> name.contains("Family library") && name.contains("Switch playlist") } == true &&
                    it.config.contains(SemanticsActions.OnClick)
            }
            assertFalse(opened)
            assertTrue(selector.config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(opened)
        }
    }

    @Test
    fun `server entry waits for explicit continue and submits the entered address`() {
        var submitted: String? = null
        render("signin-address-dark", dark = true) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    SignInIntroduction(serverStep = true, reauthenticating = false)
                    UrlEntryStep(HubSignInState.UrlEntry("https://tv.example.com")) { submitted = it }
                }
            }
        }.use { screen ->
            assertNull(submitted)
            val connect = screen.nodes().single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text in setOf("Continue on phone", "Continue in browser") } == true &&
                    it.config.contains(SemanticsActions.OnClick)
            }
            assertTrue(connect.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals("https://tv.example.com", submitted)
        }
    }

    @Test
    fun `password form renders a protected field and an accessible reveal action`() {
        render("signin-password-light", dark = false) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    SignInIntroduction(serverStep = false, reauthenticating = false)
                    PasswordStep(HubSignInState.Password(username = "alex")) { _, _ -> }
                }
            }
        }.use { screen ->
            assertTrue(screen.nodes().any {
                it.config.contains(SemanticsProperties.Password) && it.config.contains(SemanticsActions.SetText)
            })
            assertTrue(screen.nodes().any {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Show password") == true &&
                    it.config.contains(SemanticsActions.OnClick)
            })
            assertTrue(screen.nodes().any {
                it.config.getOrNull(SemanticsProperties.EditableText)?.text == "alex"
            })
        }
    }

    @Test
    fun `Source management keeps server controls separate from playlist actions`() {
        var managed = false
        val hub = HubSource(4, "Living room server", "https://tv.example", "one", "alex", "ADMIN", 1)
        render("more-server-card", dark = true) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Connected servers")
                    ConnectedServerCard(hub, 3, { managed = true }, {})
                }
            }
        }.use { screen ->
            assertTrue(screen.hasText("Living room server"))
            assertTrue(screen.hasText("3 playlists"))
            val manage = screen.nodes().single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "Manage server" } == true &&
                    it.config.contains(SemanticsActions.OnClick)
            }
            assertTrue(manage.config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(managed)
            assertFalse(screen.hasText("Cinema"))
        }
    }

    @Test
    fun `server workspace keeps remote playlist management distinct from local creation`() {
        var opened = false
        val hub = HubSource(4, "Living room server", "https://tv.example", "one", "alex", "ADMIN", 1)
        render("server-workspace", dark = true) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    ServerWorkspaceHeader(hub, {})
                    ServerPlaylistSection(
                        HubWorkspaceState(hub, true, listOf(CatalogSourceEntry(SourceId.Hub(4, 8), "Cinema", itemCount = 120)), loading = false),
                        onRetry = {}, onManage = { opened = true },
                    ) { Text(it.title, modifier = Modifier.padding(16.dp)) }
                }
            }
        }.use { screen ->
            assertTrue(screen.hasText("Playlists on this server"))
            assertTrue(screen.hasText("Cinema"))
            assertFalse(screen.hasText("Add playlist on this device"))
            val manage = screen.nodes().single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "Manage playlists in browser" } == true &&
                    it.config.contains(SemanticsActions.OnClick)
            }
            assertTrue(manage.config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(opened)
        }
    }

    @Composable
    private fun Library(wide: Boolean, onOpenSource: (SourceId) -> Unit) {
        Scaffold(
            topBar = { if (!wide) OpenTvMasthead("Family library", true, {}, {}) },
            bottomBar = { if (!wide) OpenTvDock(true, DockSection.HOME, {}) },
        ) { padding ->
            Row(Modifier.padding(padding).fillMaxSize()) {
                if (wide) LibraryRail(
                    "Family library", true, true, DockSection.HOME, {}, {}, {}, {}, {}, false, false,
                )
                HomeLibrary(
                    sources = listOf(
                        CatalogSourceEntry(SourceId.LocalPlaylist(1), "Family library", itemCount = 240),
                        CatalogSourceEntry(SourceId.Hub(2, 8), "Weekend cinema", "Home server", 1280),
                        CatalogSourceEntry(SourceId.Hub(2, 9), "Live television", "Home server", 360),
                    ),
                    loading = false,
                    unreachableHubs = 0,
                    busy = false,
                    onOpenSource = onOpenSource,
                    onConnectHub = {}, onAddPlaylist = {}, onRetry = {},
                )
            }
        }
    }

    private fun render(
        name: String,
        dark: Boolean,
        width: Int = 390,
        height: Int = 844,
        content: @Composable (Boolean) -> Unit,
    ): RenderedScreen {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setContent { OpenTvDesign(dark) { content(width >= 960) } }
        val decor = activity.window.decorView
        val settle = {
            Snapshot.sendApplyNotifications()
            repeat(6) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(80))
                decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                decor.layout(0, 0, width, height)
            }
        }
        settle()
        // Screenshots are opt-in artifacts for manual review, never a pixel-perfect assertion.
        System.getenv("OPENTV_SCREENSHOT_DIR")?.let { directory ->
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            decor.draw(Canvas(bitmap))
            val output = File(directory).apply { mkdirs() }
            File(output, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        val root = views(decor).filterIsInstance<RootForTest>().single()
        return RenderedScreen({ root.semanticsOwner.rootSemanticsNode }, settle) { controller.pause().stop().destroy() }
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) repeat(view.childCount) { yieldAll(views(view.getChildAt(it))) }
    }

    private class RenderedScreen(
        private val root: () -> SemanticsNode,
        private val refresh: () -> Unit,
        private val dispose: () -> Unit,
    ) : AutoCloseable {
        fun nodes(): Sequence<SemanticsNode> = walk(root())
        fun settle() = refresh()
        fun hasText(text: String): Boolean = nodes().any {
            it.config.getOrNull(SemanticsProperties.Text)?.any { value -> value.text == text } == true
        }
        private fun walk(node: SemanticsNode): Sequence<SemanticsNode> = sequence {
            yield(node)
            node.children.forEach { yieldAll(walk(it)) }
        }
        override fun close() = dispose()
    }
}
