package com.example.otaapplication.ui

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.example.otaapplication.data.PartyBook
import kotlinx.coroutines.flow.first

internal class PartyTabScroll(val list: LazyListState) {
    var extraBottom by mutableIntStateOf(0)
        private set
    private data class PendingAlignment(val tab: PartyBook.Tab, val previousLayout: LazyListLayoutInfo)
    private var pendingAlignment: PendingAlignment? = null

    fun onTabClick(next: PartyBook.Tab, tabsIndex: Int) {
        val pinned = list.firstVisibleItemIndex >= tabsIndex
        val index = if (pinned) tabsIndex else list.firstVisibleItemIndex
        val offset = if (pinned) 0 else list.firstVisibleItemScrollOffset
        val layout = list.layoutInfo
        val needsRoom = index != 0 || offset != 0
        pendingAlignment = if (needsRoom) PendingAlignment(next, layout) else null
        extraBottom = if (needsRoom) layout.viewportSize.height else 0
        // Apply the anchor on the same measure as the new rows, without inheriting the old tab's fling.
        list.requestScrollToItem(index, offset)
    }

    suspend fun trimBottomPadding(tab: PartyBook.Tab, bottomPadding: Int) {
        val pending = pendingAlignment?.takeIf { it.tab == tab } ?: return
        // Short tabs need room to reach the anchor; only trim it after the new rows are measured.
        val layout = snapshotFlow { list.layoutInfo }.first { it !== pending.previousLayout }
        val last = layout.visibleItemsInfo.lastOrNull { it.index == layout.totalItemsCount - 1 }
        extraBottom = if (last == null) 0 else
            (layout.viewportEndOffset - last.offset - last.size - bottomPadding).coerceAtLeast(0)
        pendingAlignment = null
    }
}

@Composable
internal fun rememberPartyTabScroll(tab: PartyBook.Tab, bottomPadding: Dp): PartyTabScroll {
    val list = rememberLazyListState()
    val scroll = remember(list) { PartyTabScroll(list) }
    val bottomPx = with(LocalDensity.current) { bottomPadding.roundToPx() }
    LaunchedEffect(scroll, tab, bottomPx) {
        scroll.trimBottomPadding(tab, bottomPx)
    }
    return scroll
}
