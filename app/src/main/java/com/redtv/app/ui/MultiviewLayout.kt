package com.redtv.app.ui

import kotlin.math.min

/** Multiview layouts. Pure math so it can be unit tested without a device. */
enum class MultiviewLayout(val slots: Int, val title: String) {
    MAIN(4, "Main + 3 small"),
    WIDE(2, "2 side by side (widescreen)"),
    GRID4(4, "4 grid"),
    TALL(2, "2 side by side (full height)");

    /** Pane rectangles as [left, top, right, bottom] inside a stage of [w] x [h] pixels. Slot 0 is the main view. */
    fun rects(w: Int, h: Int): List<IntArray> = when (this) {
        MAIN -> {
            val mainW = w * 3 / 4
            val mainH = min(h, mainW * 9 / 16)
            val top = (h - mainH) / 2
            val smallH = mainH / 3
            listOf(intArrayOf(0, top, mainW, top + mainH)) +
                (0 until 3).map { intArrayOf(mainW, top + it * smallH, w, top + (it + 1) * smallH) }
        }
        WIDE -> {
            val paneW = w / 2
            val paneH = min(h, paneW * 9 / 16)
            val top = (h - paneH) / 2
            listOf(intArrayOf(0, top, paneW, top + paneH), intArrayOf(paneW, top, w, top + paneH))
        }
        GRID4 -> listOf(intArrayOf(0, 0, w / 2, h / 2), intArrayOf(w / 2, 0, w, h / 2),
            intArrayOf(0, h / 2, w / 2, h), intArrayOf(w / 2, h / 2, w, h))
        TALL -> listOf(intArrayOf(0, 0, w / 2, h), intArrayOf(w / 2, 0, w, h))
    }

    companion object {
        fun named(name: String?): MultiviewLayout? = values().firstOrNull { it.name == name }
        /** Saved choice if it fits the channel count; otherwise widescreen for two, main + small for more. */
        fun pick(saved: MultiviewLayout?, channelCount: Int): MultiviewLayout = when {
            saved != null && channelCount <= saved.slots -> saved
            channelCount <= 2 -> WIDE
            else -> MAIN
        }
    }
}
