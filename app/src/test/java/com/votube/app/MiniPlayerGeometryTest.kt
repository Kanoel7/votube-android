package com.votube.app

import com.votube.app.ui.Box
import com.votube.app.ui.MiniPlayerGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerGeometryTest {

    private val card = Box(0f, 80f, 1080f, 2200f)
    private val video = Box(0f, 0f, 1080f, 607.5f)
    private val mini = Box(400f, 1500f, 600f, 337.5f)

    /** Where the clipped part of the card ends up on screen. */
    private fun onScreen(card: Box, t: com.votube.app.ui.CardTransform) = Box(
        card.left + t.translationX + t.clip.left * t.scale,
        card.top + t.translationY + t.clip.top * t.scale,
        t.clip.width * t.scale,
        t.clip.height * t.scale
    )

    private fun assertBox(expected: Box, actual: Box) {
        assertEquals(expected.left, actual.left, 0.1f)
        assertEquals(expected.top, actual.top, 0.1f)
        assertEquals(expected.width, actual.width, 0.1f)
        assertEquals(expected.height, actual.height, 0.1f)
    }

    @Test
    fun transition_startsAsFullCard_andEndsExactlyInMiniWindow() {
        assertBox(card, onScreen(card, MiniPlayerGeometry.transition(card, video, mini, 0f)))
        assertBox(mini, onScreen(card, MiniPlayerGeometry.transition(card, video, mini, 1f)))
    }

    @Test
    fun transition_worksWhenVideoIsNotAtTheTopOfTheCard() {
        val lowVideo = Box(90f, 300f, 900f, 506.25f)
        assertBox(mini, onScreen(card, MiniPlayerGeometry.transition(card, lowVideo, mini, 1f)))
    }

    @Test
    fun fill_coversTheWholePipWindow() {
        val t = MiniPlayerGeometry.fill(card, video, 500f, 300f)
        val shown = onScreen(card, t)
        assertTrue(shown.left <= 0.1f && shown.top <= 0.1f)
        assertTrue(shown.right >= 499.9f && shown.bottom >= 299.9f)
    }

    @Test
    fun constrain_keepsWindowOnScreen_andProportional() {
        val bounds = Box(20f, 100f, 1040f, 2000f)
        for (wild in listOf(Box(-900f, -900f, 5f, 5f), Box(9000f, 9000f, 9000f, 9000f), mini)) {
            for (ratio in listOf(9f / 16f, 16f / 9f, 1f)) {
                val box = MiniPlayerGeometry.constrain(wild, bounds, ratio)
                assertTrue(box.left >= bounds.left - 0.1f && box.right <= bounds.right + 0.1f)
                assertTrue(box.top >= bounds.top - 0.1f && box.bottom <= bounds.bottom + 0.1f)
                assertEquals(ratio, box.height / box.width, 0.001f)
            }
        }
    }

    @Test
    fun scaleAround_keepsTheFocusPointInPlace() {
        val focusX = mini.left + mini.width * 0.25f
        val focusY = mini.top + mini.height * 0.5f
        val big = MiniPlayerGeometry.scaleAround(mini, 1.4f, focusX, focusY)
        assertEquals(focusX, big.left + big.width * 0.25f, 0.1f)
        assertEquals(focusY, big.top + big.height * 0.5f, 0.1f)
        assertEquals(mini.width * 1.4f, big.width, 0.1f)
    }

    @Test
    fun looksLikePip_ignoresRotationAndSplitScreen() {
        assertTrue(MiniPlayerGeometry.looksLikePip(1080, 2400, 560, 315))
        assertFalse(MiniPlayerGeometry.looksLikePip(1080, 2400, 2400, 1080))
        assertFalse(MiniPlayerGeometry.looksLikePip(1080, 2400, 1080, 1190))
        assertFalse(MiniPlayerGeometry.looksLikePip(0, 0, 560, 315))
    }
}
