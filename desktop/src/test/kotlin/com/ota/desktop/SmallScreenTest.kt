package com.ota.desktop

import com.ota.desktop.accounts.Paise
import com.ota.desktop.ui.headerFitsBeside
import java.awt.Dimension
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SmallScreenTest {
    @Test
    fun minimumWindowNeverExceedsTheUsableScreen() {
        // 1366 x 768 at 125% scaling, above a 40 px taskbar.
        assertEquals(Dimension(1092, 582), minimumWindowSize(1092, 582))
        assertEquals(Dimension(1100, 700), minimumWindowSize(1920, 1040))
        assertEquals(Dimension(1100, 700), minimumWindowSize(null, null))
        assertEquals(Dimension(1100, 700), minimumWindowSize(0, 0))
    }

    @Test
    fun pageButtonsMoveUnderTheTitleWhenTheyWouldSqueezeIt() {
        // Accounts at the minimum window: about 808 px for the page and 720 px of buttons.
        assertFalse(headerFitsBeside(width = 808, actions = 720, gap = 12, titleMin = 260))
        assertTrue(headerFitsBeside(width = 1300, actions = 720, gap = 12, titleMin = 260))
        assertTrue(headerFitsBeside(width = 300, actions = 0, gap = 12, titleMin = 260))
    }

    @Test
    fun hugeTypedAmountsAreInvalidNotACrash() {
        // Typed into a voucher line; parsed while the dialog draws, so it must not throw.
        assertNull(Paise.parse("1e20"))
        assertNull(Paise.parse("99999999999999999999"))
        assertEquals(125_050L, Paise.parse("1,250.50"))
        assertEquals(100_000L, Paise.parse("1e3"))
    }
}
