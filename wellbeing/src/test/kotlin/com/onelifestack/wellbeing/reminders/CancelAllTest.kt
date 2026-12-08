package com.onelifestack.wellbeing.reminders

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #40 item 5 (PR #43 review): after an erase or a delete the app clears its reminder notifications (tag `reminder`)
 * and nothing else.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CancelAllTest {
    @Test fun onlyReminderNotificationsAreCleared() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("c", "c", NotificationManager.IMPORTANCE_DEFAULT))
        fun n() = Notification.Builder(context, "c").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("t").build()
        nm.notify("reminder", 1, n())
        nm.notify("reminder", 2, n())
        nm.notify("other", 3, n())
        assertEquals(3, nm.activeNotifications.size)

        ReminderNotifier.cancelAll(context)

        assertEquals(listOf("other"), nm.activeNotifications.map { it.tag })
    }
}
