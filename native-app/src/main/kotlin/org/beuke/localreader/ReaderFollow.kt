package org.beuke.localreader

/** A segment index is meaningful only in the active service playlist and segmentation mode. */
internal data class ReaderPlaybackAnchor(val index: Int, val generation: Long)

/** Never apply a different article's, invalid index, or incompatible plan's playback highlight. */
internal fun activeReaderAnchor(
    plan: ReadingPlan?, articleId: String?, playback: PlaybackSnapshot,
): ReaderPlaybackAnchor? {
    val compatible = plan?.takeIf {
        it.mode == playback.segmentation && playback.index in it.segments.indices
    }
    return if (compatible != null && articleId != null && articleId == playback.articleId)
        ReaderPlaybackAnchor(playback.index, playback.generation) else null
}

/** The saved position chooses an initial page without presenting it as active playback. */
internal fun savedReaderIndex(plan: ReadingPlan?, progress: Double): Int? =
    plan?.takeIf { it.segments.isNotEmpty() }?.let {
        it.seek(progress).index.coerceIn(0, it.segments.lastIndex)
    }

/** A detached view has its own page; only explicit reattachment changes the follow request. */
internal data class ReaderFollowState(
    val following: Boolean = true,
    val manualWindow: Int = 0,
    val request: Int = 0,
) {
    fun detach(window: Int) = copy(following = false, manualWindow = window)
    fun resume() = copy(following = true, request = request + 1)
    fun refresh() = if (following) resume() else this

    /** Clamp a retained page after a plan replacement, including an empty plan. */
    fun window(anchor: Int?, count: Int): Int =
        readerWindowStart((if (following) anchor ?: 0 else manualWindow)
            .coerceIn(0, (count - 1).coerceAtLeast(0)))
}

/** Late command completions must not undo newer manual gestures or other navigation. */
internal class ReaderNavigationIntent {
    private var revision = 0L
    fun next(): Long = ++revision
    fun isCurrent(token: Long) = token == revision
}

/** Exclusive UTF-16 range in the exact space-separated text assembled for a paragraph. */
internal data class ReaderSegmentRange(val start: Int, val endExclusive: Int)

internal fun readerSegmentRange(
    paragraph: List<IndexedValue<Segment>>, index: Int,
): ReaderSegmentRange? {
    var offset = 0
    for (entry in paragraph) {
        val end = offset + entry.value.text.length
        if (entry.index == index) return ReaderSegmentRange(offset, end)
        offset = end + 1
    }
    return null
}

/** Align an offscreen segment below pinned controls; avoid moving already visible text. */
internal fun readerScrollDelta(
    top: Int, bottom: Int, safeTop: Int, safeBottom: Int,
): Int = when {
    safeBottom <= safeTop -> 0
    top >= safeTop && bottom <= safeBottom -> 0
    else -> top - safeTop
}
