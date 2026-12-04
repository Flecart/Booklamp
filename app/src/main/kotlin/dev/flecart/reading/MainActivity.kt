package dev.flecart.reading

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import kotlinx.coroutines.async
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import dev.flecart.reading.ui.LocalAppGraph
import dev.flecart.reading.ui.ShudengTheme
import androidx.activity.ComponentActivity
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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val graph = (application as ReadingApp).graph
        // Only on a fresh launch: after rotation/recreation the same intent must not import the book again.
        val openUri: Uri? = if (savedInstanceState == null) intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data else null
        setContent {
            ShudengTheme {
                CompositionLocalProvider(LocalAppGraph provides graph) { AppNav(openUri) }
            }
        }
    }
}

private val tabs = listOf("library" to "书架", "review" to "复习", "stats" to "统计", "settings" to "设置")

@Composable
fun AppNav(openUri: Uri? = null) {
    val nav = rememberNavController()
    val graph = LocalAppGraph.current
    val context = LocalContext.current
    // "Open with 书灯" on an .epub file: import it, then jump to the reader.
    LaunchedEffect(openUri) {
        if (openUri == null) return@LaunchedEffect
        // Import in the app-lifetime scope so leaving/recomposing cannot cancel it half-way.
        val job = graph.appScope.async {
            context.contentResolver.openInputStream(openUri)!!.use {
                graph.library.importEpub(it, openUri.lastPathSegment ?: "book.epub")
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
                ReaderScreen(
                    bookId = it.arguments!!.getLong("bookId"),
                    onBack = { nav.popBackStack() },
                    onChapterTalk = { b, c -> nav.navigate("tutor/$b/$c") },
                )
            }
            composable("tutor/{bookId}/{chapter}") { Text("Chapter talk (Wave 3)") }
            composable("review") { ReviewScreen(onDone = { nav.popBackStack() }) }
            composable("stats") { StatsScreen() }
            composable("settings") { SettingsScreen() }
        }
    }
}
