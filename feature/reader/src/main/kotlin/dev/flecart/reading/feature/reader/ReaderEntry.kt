package dev.flecart.reading.feature.reader

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

/** CONTRACT (frozen entry points). Library = book list + "Import EPUB" (SAF picker, application/epub+zip). */
@Composable
fun LibraryScreen(onOpenBook: (bookId: Long) -> Unit) { Text("Library (Wave 2)") }

/** Reader for one book; resumes the saved position. [onChapterTalk] launches the AI chapter tutor (Wave 3). */
@Composable
fun ReaderScreen(bookId: Long, onBack: () -> Unit, onChapterTalk: (bookId: Long, chapterIndex: Int) -> Unit) {
    Text("Reader $bookId (Wave 2)")
}
