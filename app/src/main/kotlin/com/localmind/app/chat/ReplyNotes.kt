package com.localmind.app.chat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.localmind.app.Incoming
import com.localmind.app.MainActivity
import com.localmind.app.R

/** Tells about replies that were finished while the app was in the background. */
internal object ReplyNotes {
    private const val CHANNEL = "replies"

    fun show(context: Context, conversationId: Long, title: String, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.channel_replies), NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(context, MainActivity::class.java).setAction(Incoming.OPEN_CHAT).putExtra(Incoming.CHAT_ID, conversationId)
        manager.notify(
            CHANNEL, conversationId.toInt(),
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_smart_toy)
                .setContentTitle(title)
                .setContentText(text.take(200))
                .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(1_000)))
                .setContentIntent(PendingIntent.getActivity(context, conversationId.toInt(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .setAutoCancel(true)
                .build(),
        )
    }

    /** The user is looking at the app now. */
    fun clear(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.activeNotifications.filter { it.tag == CHANNEL }.forEach { manager.cancel(it.tag, it.id) }
    }
}
