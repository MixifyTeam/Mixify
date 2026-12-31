package com.mixify.music

import com.mixify.music.data.listentogether.ListenTogether
import com.mixify.music.data.listentogether.ListenTogetherVisibility
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenTogetherIdleHealthTest {
    @Test
    fun `ordinary app launches and foreground transitions do not open Listen Together`() {
        val changes = mutableListOf<Boolean>()
        val visibility = ListenTogetherVisibility { changes.add(it) }
        visibility.app(true)
        visibility.app(false)
        visibility.app(true)
        assertTrue(changes.isEmpty())
        visibility.screen(true)
        visibility.screen(true)
        visibility.screen(false)
        assertEquals(listOf(true, false), changes)
    }

    @Test
    fun `screen restored before foreground waits and stops when backgrounded`() {
        val changes = mutableListOf<Boolean>()
        val visibility = ListenTogetherVisibility { changes.add(it) }
        visibility.screen(true)
        assertFalse(visibility.visible)
        visibility.app(true)
        visibility.app(false)
        visibility.app(true)
        visibility.screen(false)
        visibility.app(false)
        assertEquals(listOf(true, false, true, false), changes)
    }

    @Test
    fun `screen closed never probes`() {
        assertTrue(ListenTogether.shouldSkipIdleProbe(false, false, false, null))
        assertTrue(ListenTogether.shouldSkipIdleProbe(false, false, true, false))
        assertTrue(ListenTogether.shouldSkipIdleProbe(false, true, true, false))
    }

    @Test
    fun `live socket never probes idle server`() {
        assertTrue(ListenTogether.shouldSkipIdleProbe(true, true, true, false))
        assertTrue(ListenTogether.shouldSkipIdleProbe(true, true, false, null))
    }

    @Test
    fun `metered with no party skips`() {
        assertTrue(ListenTogether.shouldSkipIdleProbe(true, false, false, true))
    }

    @Test
    fun `open screen probes on wifi or unknown network`() {
        assertFalse(ListenTogether.shouldSkipIdleProbe(true, false, false, false))
        assertFalse(ListenTogether.shouldSkipIdleProbe(true, false, false, null))
    }

    @Test
    fun `in party probes even on metered when socket down`() {
        assertFalse(ListenTogether.shouldSkipIdleProbe(true, false, true, true))
    }
}
