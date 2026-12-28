package com.example.otaapplication.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.example.otaapplication.data.PartyBook

internal class PartyTabScroll(val list: LazyListState) {
    var extraBottom by mutableIntStateOf(0)
        private set
    private data class Anchor(val tab: PartyBook.Tab, val index: Int, val offset: Int)
    private var anchor: Anchor? = null

    fun onTabClick(next: PartyBook.Tab, tabsIndex: Int) {
        anchor = when {
            list.firstVisibleItemIndex >= tabsIndex -> Anchor(next, tabsIndex, 0)
            list.firstVisibleItemScrollOffset > 0 -> Anchor(next, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
            else -> null
        }
        extraBottom = if (anchor != null) list.layoutInfo.viewportSize.height else 0
    }

    suspend fun align(tab: PartyBook.Tab, bottomPadding: Int) {
        val target = anchor?.takeIf { it.tab == tab } ?: return
        // Give a short tab enough room to reach the anchor, then keep only the gap it needs.
        list.scrollToItem(target.index, target.offset)
        val layout = list.layoutInfo
        val last = layout.visibleItemsInfo.lastOrNull { it.index == layout.totalItemsCount - 1 }
        extraBottom = if (last == null) 0 else
            (layout.viewportEndOffset - last.offset - last.size - bottomPadding).coerceAtLeast(0)
        anchor = null
    }
}

@Composable
internal fun rememberPartyTabScroll(tab: PartyBook.Tab, bottomPadding: Dp): PartyTabScroll {
    val list = rememberLazyListState()
    val scroll = remember(list) { PartyTabScroll(list) }
    val bottomPx = with(LocalDensity.current) { bottomPadding.roundToPx() }
    LaunchedEffect(scroll, tab, bottomPx) {
        scroll.align(tab, bottomPx)
    }
    return scroll
}
