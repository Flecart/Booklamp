package dev.flecart.reading

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import dev.flecart.reading.ui.LocalAppGraph
import dev.flecart.reading.ui.ShudengTheme
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.flecart.reading.feature.reader.LibraryScreen
import dev.flecart.reading.feature.reader.ReaderScreen
import dev.flecart.reading.feature.review.ReviewScreen
import dev.flecart.reading.feature.settings.SettingsScreen
import dev.flecart.reading.feature.stats.StatsScreen
import dev.flecart.reading.feature.tutor.ChapterTalkScreen
import dev.flecart.reading.feature.tutor.PlacementScreen
import dev.flecart.reading.feature.tutor.PlacementState

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val graph = (application as ReadingApp).graph
        // Only on a fresh launch: after rotation/recreation the same intent must not import the book again.
        val freshLaunch = savedInstanceState == null
        val openUri: Uri? = if (freshLaunch) intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data else null
        setContent {
            ShudengTheme {
                CompositionLocalProvider(LocalAppGraph provides graph) { AppNav(openUri, freshLaunch) }
            }
        }
    }

    // Folder sync (if set up and on): pull the other phones' changes on opening, push ours on leaving.
    override fun onStart() {
        super.onStart()
        syncIfDue()
    }

    override fun onStop() {
        syncIfDue()
        super.onStop()
    }

    private fun syncIfDue() {
        val graph = (application as ReadingApp).graph
        graph.appScope.launch { graph.sync.syncIfDue() }
    }
}

private val tabs = listOf("library" to "书架", "review" to "复习", "stats" to "统计", "settings" to "设置")

@Composable
fun AppNav(openUri: Uri? = null, freshLaunch: Boolean = true) {
    val nav = rememberNavController()
    val graph = LocalAppGraph.current
    val context = LocalContext.current
    // "Open with 书灯" on an .epub file: import it, then jump to the reader.
    // First launch: calibrate known words before the reader paints everything as "new".
    // Only on a fresh launch: after recreation the restored back stack already has the right screen.
    // Otherwise reopen the book that was open when the app was closed (Back from it leads to the shelf).
    LaunchedEffect(Unit) {
        if (!freshLaunch || openUri != null) return@LaunchedEffect
        if (!PlacementState.isDone(context)) {
            nav.navigate("placement")
            return@LaunchedEffect
        }
        val last = LastBook.get(context) ?: return@LaunchedEffect
        // With folder sync on, let the other phones' reading position arrive before the book opens
        // (a few seconds at most; the sync itself carries on in the background).
        withTimeoutOrNull(4_000) { graph.appScope.async { graph.sync.syncIfDue() }.await() }
        if (graph.library.books().first().any { it.id == last }) nav.navigate("reader/$last") else LastBook.clear(context)
    }
    LaunchedEffect(openUri) {
        if (openUri == null) return@LaunchedEffect
        // Import in the app-lifetime scope so leaving/recomposing cannot cancel it half-way.
        val job = graph.appScope.async {
            context.contentResolver.openInputStream(openUri)!!.use {
                graph.library.importEpub(it, displayName(context, openUri))
            }
        }
        try {
            nav.navigate("reader/${job.await()}")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Toast.makeText(context, "Could not open EPUB: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    Scaffold(bottomBar = {
        if (route in tabs.map { it.first }) NavigationBar {
            tabs.forEach { (r, label) ->
                NavigationBarItem(selected = route == r, onClick = {
                    nav.navigate(r) { popUpTo("library"); launchSingleTop = true }
                }, icon = { Text(label.take(1)) }, label = { Text(label) })
            }
        }
    }) { pad ->
        NavHost(nav, startDestination = "library", modifier = Modifier.padding(pad)) {
            composable("library") { LibraryScreen(onOpenBook = { nav.navigate("reader/$it") }) }
            composable("reader/{bookId}", arguments = listOf(navArgument("bookId") { type = NavType.LongType })) {
                val bookId = it.arguments!!.getLong("bookId")
                LaunchedEffect(bookId) { LastBook.set(context, bookId) }
                val leave = {
                    LastBook.clear(context)
                    nav.popBackStack()
                }
                BackHandler { leave() }
                ReaderScreen(
                    bookId = bookId,
                    onBack = { leave() },
                    onChapterTalk = { b, c -> nav.navigate("tutor/$b/$c") },
                )
            }
            composable(
                "tutor/{bookId}/{chapter}",
                arguments = listOf(navArgument("bookId") { type = NavType.LongType }, navArgument("chapter") { type = NavType.IntType }),
            ) {
                ChapterTalkScreen(it.arguments!!.getLong("bookId"), it.arguments!!.getInt("chapter"), onBack = { nav.popBackStack() })
            }
            composable("placement") {
                PlacementScreen(onDone = {
                    PlacementState.setDone(context)
                    nav.navigate("library") { popUpTo(0); launchSingleTop = true }
                })
            }
            composable("review") { ReviewScreen(onDone = { nav.popBackStack() }) }
            composable("stats") { StatsScreen() }
            composable("settings") { SettingsScreen(onRedoPlacement = { nav.navigate("placement") }) }
        }
    }
}

/** Human file name for a content:// URI (OpenableColumns.DISPLAY_NAME), falling back to the last path segment. */
private fun displayName(context: android.content.Context, uri: Uri): String =
    runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "book.epub"
