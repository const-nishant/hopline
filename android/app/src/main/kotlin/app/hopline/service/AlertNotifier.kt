package app.hopline.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.hopline.MainActivity
import app.hopline.R

/**
 * Heads-up notifications for help calls: this rider's crash countdown or active call (with an
 * "I'm OK" action), and other riders who need help. Shown only if notifications are allowed;
 * the spoken alerts work either way.
 */
class AlertNotifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.alert_channel), NotificationManager.IMPORTANCE_HIGH),
        )
    }

    fun showOwnHelp(countdownLeftS: Int?, imOk: PendingIntent) {
        val title = if (countdownLeftS != null) R.string.help_title_crash else R.string.help_title_call
        val text = countdownLeftS?.let { context.getString(R.string.help_countdown, it) }
            ?: context.getString(R.string.help_sent)
        post(OWN_HELP_ID, builder(context.getString(title)).setContentText(text)
            .addAction(0, context.getString(R.string.action_im_ok), imOk).build())
    }

    fun clearOwnHelp() = manager.cancel(OWN_HELP_ID)

    fun showRiderNeedsHelp(sender: Int, text: String) =
        post(RIDER_HELP_BASE + sender, builder(text).setContentText(context.getString(R.string.rider_help_text)).build())

    fun clearRiderNeedsHelp(sender: Int) = manager.cancel(RIDER_HELP_BASE + sender)

    private fun builder(title: String) = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_hopline)
        .setContentTitle(title)
        .setCategory(NotificationCompat.CATEGORY_ALARM)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setOnlyAlertOnce(true)
        .setContentIntent(
            PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
        )

    private fun post(id: Int, notification: Notification) {
        if (NotificationManagerCompat.from(context).areNotificationsEnabled()) manager.notify(id, notification)
    }

    private companion object {
        const val CHANNEL_ID = "help"
        const val OWN_HELP_ID = 2
        const val RIDER_HELP_BASE = 0x10000
    }
}
