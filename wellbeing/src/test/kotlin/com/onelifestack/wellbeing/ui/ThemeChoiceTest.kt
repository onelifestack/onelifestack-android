package com.onelifestack.wellbeing.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "night") // the phone is in night mode: still light unless dark was chosen
class ThemeChoiceTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun lightByDefaultEvenWhenThePhoneIsInNightMode() {
        ctx.getSharedPreferences("ols_theme", Context.MODE_PRIVATE).edit().clear().commit()
        assertFalse(ThemeChoice.load(ctx))
        assertFalse(ThemeChoice.dark.value)
    }

    @Test fun darkOnlyWhenChosenAndKeptForTheNextStart() {
        ThemeChoice.set(ctx, true)
        ThemeChoice.set(ctx, false)
        ThemeChoice.set(ctx, true)
        assertTrue(ThemeChoice.load(ctx))
        ThemeChoice.set(ctx, false)
        assertFalse(ThemeChoice.load(ctx))
    }
}
