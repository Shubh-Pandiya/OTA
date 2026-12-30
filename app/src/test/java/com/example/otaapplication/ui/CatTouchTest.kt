package com.example.otaapplication.ui

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatTouchTest {
    private fun stroke() = CatStroke(slop = 8f, strokeDistance = 60f).apply { down(Offset(50f, 40f)) }

    @Test
    fun aQuickTouchIsATapEvenWithFingerJitter() {
        val s = stroke()
        assertEquals(CatStroke.Step.NONE, s.move(Offset(53f, 42f)))
        assertEquals(CatTouch.TAP, s.up())
    }

    @Test
    fun holdingStillPetsAndLiftingThenIsNoExtraTap() {
        val s = stroke()
        assertTrue(s.held())
        assertFalse("a hold only starts one pet", s.held())
        assertNull(s.up())
    }

    @Test
    fun strokingSidewaysAcrossTheCatPets() {
        val s = stroke()
        assertEquals(CatStroke.Step.NONE, s.move(Offset(75f, 42f)))
        assertEquals(CatStroke.Step.NONE, s.move(Offset(50f, 41f)))
        assertEquals(CatStroke.Step.PET, s.move(Offset(70f, 40f)))
        assertTrue(s.petting)
        assertNull(s.up())
    }

    @Test
    fun aVerticalDragIsLetGoAndNeverPetsOrTaps() {
        val s = stroke()
        assertEquals(CatStroke.Step.LET_GO, s.move(Offset(52f, 10f)))
        assertFalse(s.held())
        assertEquals(CatStroke.Step.NONE, s.move(Offset(140f, 10f)))
        assertFalse(s.petting)
        assertNull(s.up())
    }

    @Test
    fun aShortSlideThatIsNotAStrokeIsNothing() {
        val s = stroke()
        s.move(Offset(70f, 40f))
        assertFalse(s.held())
        assertNull(s.up())
    }

    @Test
    fun reactionsFollowTheTouchAndWhatTheCatIsDoing() {
        assertEquals(CatReaction.PERK, reactionFor(CatTouch.TAP, CatPose.WALK, quickTaps = 1))
        assertEquals(CatReaction.PERK, reactionFor(CatTouch.TAP, CatPose.GROOM, quickTaps = 2))
        assertEquals(CatReaction.PLAY, reactionFor(CatTouch.TAP, CatPose.STAND, quickTaps = 3))
        assertEquals(CatReaction.WAKE, reactionFor(CatTouch.TAP, CatPose.SLEEP, quickTaps = 3))
        assertEquals(CatReaction.PURR, reactionFor(CatTouch.PET, CatPose.SLEEP, quickTaps = 0))
        assertEquals(CatReaction.PURR, reactionFor(CatTouch.PET, CatPose.WALK, quickTaps = 5))
    }
}
