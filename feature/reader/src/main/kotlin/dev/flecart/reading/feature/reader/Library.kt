package dev.flecart.reading.feature.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flecart.reading.data.repo.AppGraph
import dev.flecart.reading.data.repo.BookSummary
import dev.flecart.reading.ui.Brand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object LibraryTags {
    const val LIST = "library_list"
    const val EMPTY = "library_empty"
    const val IMPORT = "library_import"
    const val PROGRESS = "library_import_progress"
    const val DELETE_CONFIRM = "library_delete_confirm"
    fun book(id: Long) = "library_book_$id"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryContent(graph: AppGraph, onOpenBook: (Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val books by remember(graph) { graph.library.books() }.collectAsState(initial = null)
    val snackbar = remember { SnackbarHostState() }
    val importStatus by EpubImports.status.collectAsState()
    val importing = importStatus == ImportStatus.Running
    var toDelete by remember { mutableStateOf<BookSummary?>(null) }

    // The import outlives this screen (see EpubImports); whichever Library composition is alive
    // when it ends shows the result, including one recreated after a rotation.
    LaunchedEffect(importStatus) {
        val done = importStatus as? ImportStatus.Finished ?: return@LaunchedEffect
        snackbar.showSnackbar(done.message)
        EpubImports.acknowledge(done)
    }
    val dataJob by DataJobs.status.collectAsState()
    LaunchedEffect(dataJob) {
        val done = dataJob as? DataJob.Done ?: return@LaunchedEffect
        snackbar.showSnackbar(done.message)
        DataJobs.acknowledge(done)
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val app = context.applicationContext
        EpubImports.start(
            graph.library,
            displayName = { displayName(app, uri) },
            open = { app.contentResolver.openInputStream(uri) },
        )
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0),
                title = {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("书灯", fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.width(8.dp))
                        Text("Library", style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                actions = { LibraryDataMenu(graph) },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { if (!importing) picker.launch(arrayOf("application/epub+zip")) },
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text(if (importing) "Importing…" else "Import EPUB") },
                modifier = Modifier.testTag(LibraryTags.IMPORT),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            if (importing) LinearProgressIndicator(Modifier.fillMaxWidth().testTag(LibraryTags.PROGRESS))
            DataJobProgress()
            val list = books
            when {
                list == null -> Unit
                list.isEmpty() -> EmptyLibrary()
                else -> LazyColumn(
                    Modifier.fillMaxSize().testTag(LibraryTags.LIST),
                    contentPadding = PaddingValues(bottom = 96.dp),
                ) {
                    items(list, key = { it.id }) { book ->
                        BookRow(book, onOpen = { onOpenBook(book.id) }, onLongPress = { toDelete = book })
                        HorizontalDivider(Modifier.padding(start = 88.dp), color = MaterialTheme.colorScheme.surfaceVariant)
                    }
                }
            }
        }
    }

    toDelete?.let { book ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Delete book?") },
            text = { Text("“${book.title}” and its reading position will be removed. Your cards stay.") },
            confirmButton = {
                TextButton(modifier = Modifier.testTag(LibraryTags.DELETE_CONFIRM), onClick = {
                    toDelete = null
                    scope.launch {
                        runCatching { graph.library.deleteBook(book.id) }
                            .onFailure { snackbar.showSnackbar("Delete failed: ${it.message}") }
                    }
                }) { Text("Delete 删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun EmptyLibrary() {
    Column(
        Modifier.fillMaxSize().padding(32.dp).testTag(LibraryTags.EMPTY),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("书灯", fontSize = 48.sp, color = Brand.Flame, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(12.dp))
        Text(
            "Light up the words you don't know yet.",
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Text(
            "Import an EPUB to start reading. To turn a web novel into an EPUB, run tools/jjwxc2epub on your computer, then copy the file to this phone.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookRow(book: BookSummary, onOpen: () -> Unit, onLongPress: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .testTag(LibraryTags.book(book.id))
            .combinedClickable(onClick = onOpen, onLongClick = onLongPress, onLongClickLabel = "Delete")
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(book)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            book.author?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "第${book.currentChapter + 1}章 / ${book.chapterCount}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Cover(book: BookSummary) {
    val image by produceState<ImageBitmap?>(null, book.coverPath) {
        value = book.coverPath?.let { path -> withContext(Dispatchers.IO) { decodeThumb(path)?.asImageBitmap() } }
    }
    val shape = RoundedCornerShape(4.dp)
    Box(
        Modifier.size(width = 56.dp, height = 78.dp).clip(shape).background(Brand.Ink),
        contentAlignment = Alignment.Center,
    ) {
        val img = image
        if (img != null) {
            Image(img, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(book.title.take(1), color = Brand.Paper, fontSize = 22.sp)
        }
    }
}

private fun decodeThumb(path: String, targetPx: Int = 240): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    var sample = 1
    while (bounds.outHeight / (sample * 2) >= targetPx && bounds.outWidth / (sample * 2) >= targetPx / 2) sample *= 2
    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()

private fun displayName(context: Context, uri: Uri): String {
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
    return name ?: uri.lastPathSegment ?: "book.epub"
}
