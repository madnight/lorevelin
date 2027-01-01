package org.beuke.localreader

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Chapter title and its first synthesized segment, shared by reader navigation. */
internal data class PlanChapter(val title: String, val segment: Int)

/** A bounded UTF-8 segment record. Text is read only when playback or the reader requests it. */
internal data class SegmentRecord(val offset: Long, val bytes: Int, val chars: Int, val paragraph: Boolean)

/** Immutable indexed segment list in a private temporary file, with no persistent open descriptor. */
internal class DiskSegments(
    private val file: File,
    private val records: List<SegmentRecord>,
) : AbstractList<Segment>(), Closeable {
    override val size get() = records.size

    /** Read only one already validated segment from disk. Call from an I/O dispatcher. */
    override fun get(index: Int): Segment {
        val record = records[index]
        return RandomAccessFile(file, "r").use { input ->
            input.seek(record.offset)
            val bytes = ByteArray(record.bytes).also(input::readFully)
            Segment(bytes.toString(Charsets.UTF_8), record.paragraph)
        }
    }

    /** Remove temporary segment text when its plan is no longer active. */
    override fun close() { file.delete() }
}

/** Build compact metadata and a disk-backed segment list using at most one section at a time. */
internal suspend fun documentPlan(
    store: LibraryStore,
    article: Article,
    cacheDir: File,
    mode: ReaderSegmentation = ReaderSegmentation.ICU,
): ReadingPlan {
    var created: File? = null
    var handedOff = false
    try {
        val plan = withContext(Dispatchers.IO) {
            if (article.sections.isEmpty())
                return@withContext ReadingPlan.create(store.text(article.id), article.language, mode)
            val file = File.createTempFile("reading-plan-", ".segments", cacheDir)
            created = file
            writeDocumentPlan(store, article, file, mode)
        }
        handedOff = true
        return plan
    } finally {
        // withContext can discard a successful result if the calling coroutine was cancelled.
        if (!handedOff) created?.delete()
    }
}

/** Produce a complete index in bounded section-sized increments. The caller owns cleanup. */
private suspend fun writeDocumentPlan(
    store: LibraryStore, article: Article, file: File, mode: ReaderSegmentation,
): ReadingPlan {
    val records = mutableListOf<SegmentRecord>()
    val chapters = mutableListOf<PlanChapter>()
    RandomAccessFile(file, "rw").use { sink ->
        for ((sectionIndex, section) in article.sections.withIndex()) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val text = store.section(article.id, sectionIndex)
            val plan = ReadingPlan.create(text, article.language, mode)
            if (plan.segments.isNotEmpty()) chapters.add(PlanChapter(section.title, records.size))
            for ((index, segment) in plan.segments.withIndex()) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val encoded = segment.text.toByteArray(Charsets.UTF_8)
                records.add(SegmentRecord(sink.filePointer, encoded.size, plan.characters(index), segment.paragraph))
                sink.write(encoded)
            }
        }
    }
    return ReadingPlan.disk(DiskSegments(file, records), records, chapters, mode, article.language)
}
