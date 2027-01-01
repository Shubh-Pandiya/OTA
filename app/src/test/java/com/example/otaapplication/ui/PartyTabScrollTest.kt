package com.example.otaapplication.ui

import androidx.compose.foundation.lazy.LazyListState
import com.example.otaapplication.data.PartyBook
import org.junit.Assert.assertEquals
import org.junit.Test

class PartyTabScrollTest {
    @Test fun switchingDeepInAListRequestsTheTabsBeforeAnyNewRowsAreMeasured() {
        val list = LazyListState(firstVisibleItemIndex = 340, firstVisibleItemScrollOffset = 72)
        PartyTabScroll(list).onTabClick(PartyBook.Tab.BILLS, tabsIndex = 1)

        assertEquals(1, list.firstVisibleItemIndex)
        assertEquals(0, list.firstVisibleItemScrollOffset)
    }

    @Test fun switchingWithSummaryStillVisiblePreservesItsOffset() {
        val list = LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 160)
        PartyTabScroll(list).onTabClick(PartyBook.Tab.ORDERS, tabsIndex = 1)

        assertEquals(0, list.firstVisibleItemIndex)
        assertEquals(160, list.firstVisibleItemScrollOffset)
    }
}
