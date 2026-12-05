package com.redtv.app.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MultiviewPresetsTest {
    private lateinit var context: Context
    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("multiview", 0).edit().clear().commit()
    }
    @Test fun saveReplacesSameNameAndDeleteRemoves() {
        MultiviewPresets.save(context, MultiviewPresets.Preset("NFL Sunday", listOf("a", "b"), "WIDE"))
        MultiviewPresets.save(context, MultiviewPresets.Preset("nfl sunday", listOf("a", "b", "c", "d"), "MAIN"))
        MultiviewPresets.save(context, MultiviewPresets.Preset("UFC", listOf("x", "y"), "WIDE"))
        val all = MultiviewPresets.all(context)
        assertEquals(2, all.size)
        assertEquals(listOf("a", "b", "c", "d"), all.first { it.name.equals("nfl sunday", true) }.ids)
        assertEquals("MAIN", all.first { it.name.equals("nfl sunday", true) }.layout)
        MultiviewPresets.delete(context, "UFC")
        assertEquals(listOf("nfl sunday"), MultiviewPresets.all(context).map { it.name })
    }
}
