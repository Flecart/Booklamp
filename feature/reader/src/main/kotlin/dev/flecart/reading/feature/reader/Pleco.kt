package dev.flecart.reading.feature.reader

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** Pleco's documented URL scheme: search for [word]. */
private fun plecoSearch(word: String) =
    Intent(Intent.ACTION_VIEW, Uri.parse("plecoapi://x-callback-url/s?q=" + Uri.encode(word)))

private fun hasPleco(context: Context) =
    context.packageManager.queryIntentActivities(plecoSearch("字"), 0).isNotEmpty()

/**
 * A small "Pleco" button that looks [word] up in Pleco; nothing when Pleco is not installed. [before] runs
 * first (closing the sheet), so Back from Pleco returns to the page.
 */
@Composable
internal fun PlecoButton(word: String, before: () -> Unit = {}) {
    val context = LocalContext.current
    if (!remember { hasPleco(context) }) return
    TextButton(
        onClick = {
            before()
            try { context.startActivity(plecoSearch(word)) } catch (_: ActivityNotFoundException) {}
        },
        contentPadding = PaddingValues(horizontal = 8.dp),
        modifier = Modifier.heightIn(min = 32.dp).testTag(ReaderTags.PLECO),
    ) {
        Text("Pleco", style = MaterialTheme.typography.labelMedium)
    }
}
