package com.redtv.app.ui

import org.junit.Assert.*
import org.junit.Test

class MultiviewLayoutTest {
    private val w = 1920
    private val h = 1000

    @Test fun everyLayoutStaysOnScreenWithoutOverlap() {
        MultiviewLayout.values().forEach { layout ->
            val rects = layout.rects(w, h)
            assertEquals(layout.name, layout.slots, rects.size)
            rects.forEach { r -> assertTrue(layout.name, r[0] >= 0 && r[1] >= 0 && r[2] <= w && r[3] <= h && r[2] > r[0] && r[3] > r[1]) }
            for (a in rects.indices) for (b in a + 1 until rects.size) {
                val x = rects[a]; val y = rects[b]
                val overlap = x[0] < y[2] && y[0] < x[2] && x[1] < y[3] && y[1] < x[3]
                assertFalse("${layout.name} panes $a and $b overlap", overlap)
            }
        }
    }

    @Test fun mainViewIsLargestAndWidescreen() {
        val rects = MultiviewLayout.MAIN.rects(w, h)
        val area = rects.map { (it[2] - it[0]) * (it[3] - it[1]) }
        assertTrue(area[0] > area.drop(1).maxOrNull()!!)
        assertEquals(16.0 / 9.0, (rects[0][2] - rects[0][0]).toDouble() / (rects[0][3] - rects[0][1]), 0.02)
    }

    @Test fun widescreenPanesAre16by9() {
        MultiviewLayout.WIDE.rects(w, h).forEach { assertEquals(16.0 / 9.0, (it[2] - it[0]).toDouble() / (it[3] - it[1]), 0.02) }
    }

    @Test fun pickFallsBackWhenSavedLayoutIsTooSmall() {
        assertEquals(MultiviewLayout.MAIN, MultiviewLayout.pick(MultiviewLayout.WIDE, 4))
        assertEquals(MultiviewLayout.WIDE, MultiviewLayout.pick(null, 2))
        assertEquals(MultiviewLayout.GRID4, MultiviewLayout.pick(MultiviewLayout.GRID4, 2))
        assertEquals(MultiviewLayout.MAIN, MultiviewLayout.pick(null, 3))
    }
}
