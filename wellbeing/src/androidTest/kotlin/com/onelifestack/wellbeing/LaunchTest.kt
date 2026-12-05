package com.onelifestack.wellbeing

import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LaunchTest {
    @Test fun opensAndSurvivesRecreation() {
        ActivityScenario.launch(MainActivity::class.java).use {
            it.recreate()
            assertEquals(Lifecycle.State.RESUMED, it.state)
        }
    }
}
