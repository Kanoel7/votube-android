package com.votube.app

import com.votube.app.ui.VotSettingsBottomSheet
import org.junit.Assert.assertEquals
import org.junit.Test

class VotSettingsSliderTest {

    /** The slider throws, and the app crashed, when it is given a value between its steps. */
    @Test
    fun everyStoredVolume_becomesAValueTheSliderAccepts() {
        for (percent in -5..150) {
            val value = VotSettingsBottomSheet.snapToStep(percent)
            assertEquals(0f, value % 5f, 0f)
            assertEquals(value, value.coerceIn(0f, 100f), 0f)
        }
        assertEquals(35f, VotSettingsBottomSheet.snapToStep(37), 0f)
        assertEquals(40f, VotSettingsBottomSheet.snapToStep(38), 0f)
    }
}
