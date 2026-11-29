package com.dndbypass.urgentring.locationshare.family

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import com.dndbypass.urgentring.MainActivity
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.FamilyPairing
import com.dndbypass.urgentring.locationshare.channel.LocationFix
import java.util.Date
import java.util.Locale

/** Notifications on the receiving phone, plus the listener service's ongoing notification. */
object FamilyAlertNotifier {
    private const val ALERT_CHANNEL = "family_alerts"
    // v2: LOW importance (was MIN) so the ongoing notification stays visible in the shade; a
    // channel's importance can't be raised after creation, hence the new id.
    private const val LISTENER_CHANNEL = "family_listener_v2"
    private const val LEGACY_LISTENER_CHANNEL = "family_listener"
    private const val REQUESTS_CHANNEL = "family_requests"
    private const val UNKNOWN_CHANNEL = "family_unknown"
    const val LISTENER_NOTIFICATION_ID = 4999

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching {
            manager.createNotificationChannel(
                NotificationChannel(
                    ALERT_CHANNEL,
                    context.getString(R.string.family_alert_channel_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply { description = context.getString(R.string.family_alert_channel_desc) }
            )
            manager.createNotificationChannel(
                NotificationChannel(
                    LISTENER_CHANNEL,
                    context.getString(R.string.family_listener_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.family_listener_channel_desc)
                    setShowBadge(false)
                }
            )
            manager.createNotificationChannel(
                NotificationChannel(
                    REQUESTS_CHANNEL,
                    context.getString(R.string.family_requests_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply { description = context.getString(R.string.family_requests_channel_desc) }
            )
            manager.createNotificationChannel(
                NotificationChannel(
                    UNKNOWN_CHANNEL,
                    context.getString(R.string.family_unknown_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply { description = context.getString(R.string.family_unknown_channel_desc) }
            )
            manager.deleteNotificationChannel(LEGACY_LISTENER_CHANNEL)
        }
    }

    /** Family v2 (verified numbers): "<Name> missed your call" with their location. */
    fun showLocationV2(context: Context, name: String, number: String, location: LocationFix, whatsAppCall: Boolean) {
        ensureChannels(context)
        val id = v2Id(number)
        val notification = locationBuilder(context, ALERT_CHANNEL, id, name, number, location)
            .setContentTitle(
                context.getString(if (whatsAppCall) R.string.family_alert_title_whatsapp else R.string.family_alert_title, name)
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        notify(context, id, notification)
    }

    /**
     * Family v2, a verified sender who isn't in contacts, the Location sharing list or a request:
     * a quiet notification with Show on map / Block, never an alert.
     */
    fun showUnknownSenderLocation(context: Context, name: String, number: String, location: LocationFix) {
        ensureChannels(context)
        val id = v2Id(number)
        val block = PendingIntent.getBroadcast(
            context,
            id + 2,
            FamilyRequestActionReceiver.blockNumberIntent(context, number, id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = locationBuilder(context, UNKNOWN_CHANNEL, id, name, number, location)
            .setContentTitle(context.getString(R.string.family_unknown_sender_title, name))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, context.getString(R.string.family_block), block)
            .build()
        notify(context, id, notification)
    }

    private fun locationBuilder(
        context: Context,
        channel: String,
        id: Int,
        name: String,
        number: String,
        location: LocationFix
    ): NotificationCompat.Builder {
        val time = DateFormat.getTimeFormat(context).format(Date(location.timeMillis))
        val detail = location.accuracyMeters?.let {
            context.getString(R.string.family_alert_detail, it.toInt(), time)
        } ?: context.getString(R.string.family_alert_detail_no_accuracy, time)
        val mapIntent = PendingIntent.getActivity(
            context,
            id,
            mapIntent(context, name, location),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val callIntent = PendingIntent.getActivity(
            context,
            id + 1,
            Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val publicVersion = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.family_alert_public_title))
            .build()
        return NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setWhen(location.timeMillis)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(mapIntent)
            .addAction(0, context.getString(R.string.family_alert_action_map), mapIntent)
            .addAction(0, context.getString(R.string.family_alert_action_call), callIntent)
    }

    /** "<Name> (<number>) asks to get your location when you miss their call" with Accept / Decline / Block. */
    fun showRequest(context: Context, requestId: String, name: String?, number: String, message: String?) {
        ensureChannels(context)
        val id = requestNotificationId(requestId)
        fun action(action: String, offset: Int): PendingIntent = PendingIntent.getBroadcast(
            context,
            id + offset,
            FamilyRequestActionReceiver.intent(context, action, requestId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = context.getString(R.string.family_request_title, name ?: number, number)
        val text = message?.let { context.getString(R.string.family_request_text_with_note, it) }
            ?: context.getString(R.string.family_request_text)
        val publicVersion = NotificationCompat.Builder(context, REQUESTS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.family_request_public_title))
            .build()
        val notification = NotificationCompat.Builder(context, REQUESTS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            // Plain text only: the note comes from another person (no links, no autoLink).
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setAutoCancel(true)
            .setContentIntent(openFamilyScreen(context, id + 4))
            // Accept opens the Family screen: accepting starts sharing this phone's location with
            // them, so it is confirmed in the app (where the location disclosure and background
            // location can be completed too), never from the notification shade alone.
            .addAction(0, context.getString(R.string.family_request_accept), openFamilyScreen(context, id + 1))
            .addAction(0, context.getString(R.string.family_request_decline), action(FamilyRequestActionReceiver.ACTION_DECLINE, 2))
            .addAction(0, context.getString(R.string.family_block), action(FamilyRequestActionReceiver.ACTION_BLOCK, 3))
            .build()
        notify(context, id, notification)
    }

    /** "<Name> added you": my request was accepted. */
    fun showRequestAccepted(context: Context, name: String, requestId: String) {
        ensureChannels(context)
        val id = requestNotificationId(requestId)
        val notification = NotificationCompat.Builder(context, REQUESTS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.family_request_accepted, name))
            .setContentText(context.getString(R.string.family_request_accepted_text))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(openFamilyScreen(context, id + 4))
            .build()
        notify(context, id, notification)
    }

    /**
     * "<Name>'s security key changed": automatic in-app sends to them are paused until the user
     * confirms on the Family screen. Shown at once, so a number takeover can't go unnoticed.
     */
    fun showKeyChanged(context: Context, number: String) {
        ensureChannels(context)
        val name = com.dndbypass.urgentring.data.ContactLookup.displayNameFor(context, number) ?: number
        val id = v2Id(number) + 5
        val notification = NotificationCompat.Builder(context, REQUESTS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.family_key_changed_notification_title, name))
            .setContentText(context.getString(R.string.family_key_changed_notification_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.family_key_changed_notification_text)))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(openFamilyScreen(context, id))
            .build()
        notify(context, id, notification)
    }

    fun cancelRequest(context: Context, requestId: String) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { manager.cancel(requestNotificationId(requestId)) }
    }

    fun cancelId(context: Context, id: Int) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { manager.cancel(id) }
    }

    /** "<Name> couldn't answer your call" / "Tap to see their location ...", opening a map app. */
    fun showLocation(context: Context, pairing: FamilyPairing, location: LocationFix) {
        ensureChannels(context)
        val id = alertId(pairing.topic)
        val time = DateFormat.getTimeFormat(context).format(Date(location.timeMillis))
        val detail = location.accuracyMeters?.let {
            context.getString(R.string.family_alert_detail, it.toInt(), time)
        } ?: context.getString(R.string.family_alert_detail_no_accuracy, time)

        val mapIntent = PendingIntent.getActivity(
            context,
            id,
            mapIntent(context, pairing.peerName, location),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val callIntent = PendingIntent.getActivity(
            context,
            id + 1,
            Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", pairing.peerNormalizedNumber, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = context.getString(R.string.family_alert_title, pairing.peerName)
        // On a locked screen only "Family location alert" shows, not who it is from.
        val publicVersion = NotificationCompat.Builder(context, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.family_alert_public_title))
            .build()
        val notification = NotificationCompat.Builder(context, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setWhen(location.timeMillis)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(mapIntent)
            .addAction(0, context.getString(R.string.family_alert_action_map), mapIntent)
            .addAction(0, context.getString(R.string.family_alert_action_call), callIntent)
            .build()
        notify(context, id, notification)
    }

    /** The other phone unpaired: say so, so the user knows alerts from them have stopped. */
    fun showUnpaired(context: Context, pairing: FamilyPairing) {
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.family_unpaired_title, pairing.peerName))
            .setContentText(context.getString(R.string.family_unpaired_text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(openFamilyScreen(context, alertId(pairing.topic) + 2))
            .build()
        notify(context, alertId(pairing.topic) + 1, notification)
    }

    fun listenerNotification(context: Context, count: Int): Notification {
        ensureChannels(context)
        return NotificationCompat.Builder(context, LISTENER_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.family_listener_title))
            .setContentText(context.resources.getQuantityString(R.plurals.family_listener_text, count, count))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(openFamilyScreen(context, LISTENER_NOTIFICATION_ID))
            .build()
    }

    fun cancel(context: Context, topic: String) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { manager.cancel(alertId(topic)) }
    }

    /** geo: opens any map app; without one, falls back to the same place on Google Maps on the web. */
    internal fun mapIntent(context: Context, label: String, location: LocationFix): Intent {
        val coords = String.format(Locale.US, "%.6f,%.6f", location.latitude, location.longitude)
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$coords?q=$coords(${Uri.encode(label)})"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (geo.resolveActivity(context.packageManager) != null) return geo
        return Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com/?q=$coords"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun openFamilyScreen(context: Context, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            MainActivity.openFamilyIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun notify(context: Context, id: Int, notification: Notification) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { manager.notify(id, notification) }
            .onFailure { DebugLogger.log(context, "Family: notification FAILED ${it.javaClass.simpleName}") }
    }

    // Steps of 4 per pairing (alert, unpaired notice, request codes) from 100000 up, far above
    // the missed-call prompt ids (2000..~34800, see LocationShareManager.notificationId).
    private fun alertId(topic: String) = 100_000 + (topic.hashCode() and 0x3FFF) * 4

    // Family v2: 200000.. for locations (per number), 300000.. for requests, steps of 8.
    private fun v2Id(number: String) = 200_000 + (number.hashCode() and 0x3FFF) * 8
    private fun requestNotificationId(requestId: String) = 300_000 + (requestId.hashCode() and 0x3FFF) * 8
}
