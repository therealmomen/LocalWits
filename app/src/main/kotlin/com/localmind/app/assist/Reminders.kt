package com.localmind.app.assist

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.localmind.app.MainActivity
import com.localmind.app.R
import com.localmind.app.di.AppScope
import com.localmind.app.privacy.AppLock
import com.localmind.data.agent.Reminder
import com.localmind.data.agent.ReminderDao
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Tells the user something at a time. It needs neither a model nor the app to be open. */
@Singleton
class Reminders @Inject constructor(@param:ApplicationContext private val context: Context, private val dao: ReminderDao, private val appLock: AppLock) {
    val all = dao.observeAll()
    private val alarms = context.getSystemService(AlarmManager::class.java)

    /** Without the user's permission for exact alarms, Android may be some minutes late. */
    fun isExact() = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()

    suspend fun add(text: String, at: Long): Reminder {
        val reminder = Reminder(dao.insert(Reminder(text = text, at = at)), text, at)
        schedule(reminder)
        return reminder
    }

    suspend fun list() = dao.all()

    suspend fun delete(id: Long) {
        alarms.cancel(intent(id))
        dao.delete(id)
    }

    /** After a restart of the phone, Android has forgotten them. */
    suspend fun scheduleAll() = dao.all().forEach(::schedule)

    private fun schedule(reminder: Reminder) {
        if (isExact()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.at, intent(reminder.id))
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.at, intent(reminder.id))
    }

    private fun intent(id: Long) = PendingIntent.getBroadcast(
        context, id.toInt(), Intent(context, ReminderReceiver::class.java).setAction(REMIND).putExtra(ID, id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    suspend fun show(id: Long) {
        val reminder = dao.byId(id) ?: return
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.reminders), NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(
            "reminders", id.toInt(),
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_chat_bubble_monochrome).setContentTitle(context.getString(R.string.reminder))
                .setContentText(if (appLock.hidesText()) null else reminder.text).setStyle(NotificationCompat.BigTextStyle().bigText(if (appLock.hidesText()) null else reminder.text))
                .setCategory(NotificationCompat.CATEGORY_REMINDER).setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).setContentIntent(open).build(),
        )
        dao.delete(id)
    }

    companion object {
        const val REMIND = "com.localmind.app.REMIND"
        const val ID = "reminder"
        private const val CHANNEL = "reminders"
    }
}

@AndroidEntryPoint
class ReminderReceiver : BroadcastReceiver() {
    @Inject lateinit var reminders: Reminders
    @Inject @AppScope lateinit var scope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        val pending = goAsync()
        scope.launch {
            try {
                when (action) {
                    Reminders.REMIND -> reminders.show(intent.getLongExtra(Reminders.ID, 0))
                    Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIMEZONE_CHANGED -> reminders.scheduleAll()
                }
            } finally {
                pending.finish()
            }
        }
    }
}
