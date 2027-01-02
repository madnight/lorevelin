package org.beuke.localreader

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlin.math.ceil
import kotlin.math.floor

/** A real user gesture detaches follow, without consuming the scroll or observing our own jumps. */
@Composable
internal fun readerManualScroll(onManualScroll: () -> Unit): Modifier {
    val latest by rememberUpdatedState(onManualScroll)
    val connection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) latest()
                return Offset.Zero
            }
        }
    }
    return Modifier.nestedScroll(connection)
}

/** The active segment's exact line coordinates relative to the paragraph's Text composable. */
internal data class ReaderLineBounds(val top: Int, val bottom: Int)

internal fun readerLineBounds(layout: TextLayoutResult, range: ReaderSegmentRange): ReaderLineBounds {
    val first = layout.getLineForOffset(range.start)
    val last = layout.getLineForOffset(range.endExclusive - 1)
    return ReaderLineBounds(floor(layout.getLineTop(first)).toInt(), ceil(layout.getLineBottom(last)).toInt())
}

/** Scroll the actual highlighted line range, not merely the start of its enclosing paragraph. */
@Composable
internal fun FollowReaderScroll(
    state: LazyListState,
    paragraphs: List<List<IndexedValue<Segment>>>,
    target: ReaderPlaybackAnchor?,
    request: Int,
    prefixItems: Int,
    stickyHeight: Int,
    viewportSize: IntSize,
    layouts: Map<Int, TextLayoutResult>,
) {
    val margin = with(LocalDensity.current) { 6.dp.roundToPx() }
    val paragraphIndex = target?.let { anchor ->
        paragraphs.indexOfFirst { anchor.index in it.first().index..it.last().index }
    } ?: -1
    val paragraph = paragraphs.getOrNull(paragraphIndex)
    val range = target?.let { anchor -> paragraph?.let { readerSegmentRange(it, anchor.index) } }
    val key = paragraph?.firstOrNull()?.index
    val inset = if (stickyHeight + margin * 2 < viewportSize.height) stickyHeight + margin else margin
    LaunchedEffect(state, target, request, paragraph, range, prefixItems, inset, viewportSize) {
        if (key == null || range == null || viewportSize.height == 0) return@LaunchedEffect
        scrollToReaderRange(state, ReaderScrollTarget(key, prefixItems + paragraphIndex, range, inset, margin), layouts)
    }
}

private data class ReaderScrollTarget(
    val key: Int,
    val listIndex: Int,
    val range: ReaderSegmentRange,
    val inset: Int,
    val margin: Int,
)

/** Only use a measured paragraph whose displayed text still contains the requested range. */
private fun TextLayoutResult.containsRange(range: ReaderSegmentRange): Boolean =
    lineCount > 0 && range.start >= 0 && range.start < range.endExclusive &&
        range.endExclusive <= layoutInput.text.length

/** Wait for the target to be laid out and recheck the viewport after suspension. */
private suspend fun scrollToReaderRange(
    state: LazyListState,
    target: ReaderScrollTarget,
    layouts: Map<Int, TextLayoutResult>,
) {
    val key = target.key
    val range = target.range
    if (state.layoutInfo.visibleItemsInfo.none { it.key == key }) {
        state.scrollToItem(target.listIndex, -target.inset)
    }
    // A newly composed LazyColumn item reports its text layout on the next measure pass.
    snapshotFlow {
        layouts[key]?.takeIf { layout ->
            layout.containsRange(range) && state.layoutInfo.visibleItemsInfo.any { it.key == key }
        }
    }.filterNotNull().first()
    currentCoroutineContext().ensureActive()
    val textLayout = layouts[key]?.takeIf { it.containsRange(range) } ?: return
    val viewport = state.layoutInfo
    val item = viewport.visibleItemsInfo.firstOrNull { it.key == key } ?: return
    val bounds = readerLineBounds(textLayout, range)
    val delta = readerScrollDelta(
        item.offset + bounds.top, item.offset + bounds.bottom,
        viewport.viewportStartOffset + target.inset, viewport.viewportEndOffset - target.margin,
    )
    if (delta != 0) state.scrollBy(delta.toFloat())
}
