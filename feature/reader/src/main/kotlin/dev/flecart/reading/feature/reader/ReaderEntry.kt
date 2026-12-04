package dev.flecart.reading.feature.reader

import androidx.compose.runtime.Composable
import dev.flecart.reading.ui.LocalAppGraph

/** CONTRACT (frozen entry points). Library = book list + "Import EPUB" (SAF picker, application/epub+zip). */
@Composable
fun LibraryScreen(onOpenBook: (bookId: Long) -> Unit) {
    LibraryContent(graph = LocalAppGraph.current, onOpenBook = onOpenBook)
}

/** Reader for one book; resumes the saved position. [onChapterTalk] launches the AI chapter tutor (Wave 3). */
@Composable
fun ReaderScreen(bookId: Long, onBack: () -> Unit, onChapterTalk: (bookId: Long, chapterIndex: Int) -> Unit) {
    ReaderContent(graph = LocalAppGraph.current, bookId = bookId, onBack = onBack, onChapterTalk = onChapterTalk)
}
