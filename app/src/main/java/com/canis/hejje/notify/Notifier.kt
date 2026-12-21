package com.canis.hejje.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.canis.hejje.MainActivity
import com.canis.hejje.R
import com.canis.hejje.data.db.TripEntity
import com.canis.hejje.domain.Formatter
import com.canis.hejje.food.FoodReceiver
import com.canis.hejje.recording.ControlReceiver
import com.canis.hejje.domain.StillWatch
import com.canis.hejje.ui.formatter
import com.canis.hejje.ui.components.label

class Notifier(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    fun createChannels() {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_RECORDING, context.getString(R.string.channel_recording), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_SUMMARY, context.getString(R.string.channel_summary), NotificationManager.IMPORTANCE_DEFAULT),
        )
        // Updates come from the Play Store now; remove the channel earlier versions created.
        nm.deleteNotificationChannel(CH_UPDATES_OLD)
        nm.createNotificationChannel(
            NotificationChannel(CH_LOCATION, context.getString(R.string.channel_location), NotificationManager.IMPORTANCE_HIGH),
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_FOOD, context.getString(R.string.channel_food), NotificationManager.IMPORTANCE_HIGH),
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_REPLAY, context.getString(R.string.channel_replay), NotificationManager.IMPORTANCE_DEFAULT),
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_STILL, context.getString(R.string.channel_still), NotificationManager.IMPORTANCE_HIGH),
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_BACKUP, context.getString(R.string.channel_backup), NotificationManager.IMPORTANCE_DEFAULT),
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_VEHICLE, context.getString(R.string.channel_vehicle), NotificationManager.IMPORTANCE_DEFAULT),
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_START, context.getString(R.string.channel_start), NotificationManager.IMPORTANCE_HIGH),
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_NAV, context.getString(R.string.channel_nav), NotificationManager.IMPORTANCE_HIGH)
                .apply { setShowBadge(false); setSound(null, null) },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_FOOD_FEEDBACK, context.getString(R.string.channel_food_feedback), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    fun canPost(): Boolean = manager.areNotificationsEnabled() && (
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        )

    private fun open(extra: (Intent.() -> Unit)? = null, requestCode: Int = 0): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        extra?.invoke(intent)
        return PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /**
     * Ongoing notification: the system counts the elapsed time itself, so we only update when the
     * distance changes. On Android 16 and newer it is a Live Update: it stays at the top of the
     * shade and on the lock screen, and shows [chip] (the distance) in the status bar.
     */
    fun recording(startedAt: Long, distance: String?, finishing: Boolean, chip: String? = null): Notification {
        val stop = PendingIntent.getBroadcast(
            context, 1, Intent(context, ControlReceiver::class.java).setAction(ControlReceiver.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val b = NotificationCompat.Builder(context, CH_RECORDING)
            .setSmallIcon(R.drawable.ic_stat_hejje)
            .setColor(ContextCompat.getColor(context, R.color.accent))
            .setContentTitle(context.getString(if (finishing) R.string.notif_saving else R.string.notif_recording))
            .setContentIntent(open())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setRequestPromotedOngoing(true)
        if (finishing) b.setShortCriticalText(context.getString(R.string.notif_chip_saving))
        else if (chip != null) b.setShortCriticalText(chip)
        if (!finishing) {
            b.setContentText(distance ?: context.getString(R.string.notif_waiting_gps))
                .setWhen(startedAt).setUsesChronometer(true).setShowWhen(true)
                .addAction(0, context.getString(R.string.action_stop), stop)
        }
        return b.build()
    }

    private fun foodIntent(action: String, askId: Long, mutable: Boolean = false): PendingIntent = PendingIntent.getBroadcast(
        context, (askId * 8 + action.hashCode().mod(8)).toInt(),
        Intent(context, FoodReceiver::class.java).setAction(action).putExtra(FoodReceiver.EXTRA_ASK, askId),
        PendingIntent.FLAG_UPDATE_CURRENT or if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE,
    )

    /** "What did you stop for?": Food or Coffee with the place's name, or Other with your own purpose. */
    fun foodQuestion(askId: Long) {
        if (!canPost()) return
        fun answer(action: String, label: Int, hint: Int = R.string.food_name_hint) =
            NotificationCompat.Action.Builder(0, context.getString(label), foodIntent(action, askId, mutable = true))
            .addRemoteInput(RemoteInput.Builder(FoodReceiver.KEY_NAME).setLabel(context.getString(hint)).build())
            .setAllowGeneratedReplies(false)
            .build()
        val n = NotificationCompat.Builder(context, CH_FOOD)
            .setSmallIcon(R.drawable.ic_stat_hejje)
            .setColor(ContextCompat.getColor(context, R.color.accent))
            .setContentTitle(context.getString(R.string.food_question))
            .setContentText(context.getString(R.string.food_question_text))
            .addAction(answer(FoodReceiver.ACTION_FOOD, R.string.food_action_food))
            .addAction(answer(FoodReceiver.ACTION_COFFEE, R.string.food_action_coffee))
            .addAction(answer(FoodReceiver.ACTION_OTHER, R.string.food_action_other, R.string.food_other_hint))
            .setDeleteIntent(foodIntent(FoodReceiver.ACTION_DISMISS, askId))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        notify(ID_FOOD + askId.toInt(), n)
    }

    /** Replaces the question once answered, then goes away by itself. */
    fun foodSaved(askId: Long, name: String) {
        if (!canPost()) return
        val n = NotificationCompat.Builder(context, CH_FOOD)
            .setSmallIcon(R.drawable.ic_stat_hejje)
            .setColor(ContextCompat.getColor(context, R.color.accent))
            .setContentTitle(context.getString(R.string.food_saved, name))
            .setSilent(true)
            .setTimeoutAfter(4_000)
            .build()
        notify(ID_FOOD + askId.toInt(), n)
    }

    fun cancelFoodQuestion(askId: Long) = manager.cancel(ID_FOOD + askId.toInt())

    /** "How was it?": suggest again, or not again. */
    fun foodFeedback(askId: Long, name: String) {
        if (!canPost()) return
        val n = NotificationCompat.Builder(context, CH_FOOD_FEEDBACK)
            .setSmallIcon(R.drawable.ic_stat_hejje)
            .setColor(ContextCompat.getColor(context, R.color.accent))
            .setContentTitle(context.getString(R.string.food_feedback, name))
            .addAction(0, context.getString(R.string.food_good), foodIntent(FoodReceiver.ACTION_GOOD, askId))
            .addAction(0, context.getString(R.string.food_not_again), foodIntent(FoodReceiver.ACTION_NOT_AGAIN, askId))
            .setDeleteIntent(foodIntent(FoodReceiver.ACTION_FEEDBACK_DISMISS, askId))
            .setOnlyAlertOnce(true)
            .build()
        notify(ID_FOOD_FEEDBACK + askId.toInt(), n)
    }

    fun cancelFoodFeedback(askId: Long) = manager.cancel(ID_FOOD_FEEDBACK + askId.toInt())

    fun summary(trip: TripEntity, f: Formatter = context.formatter()) {
        if (!canPost()) return
        val title = context.getString(R.string.notif_summary_title, f.distance(trip.distanceM), f.duration(trip.totalMs))
        val text = context.getString(
            R.string.notif_summary_text, f.speed(trip.avgMovingSpeed),
            context.resources.getQuantityString(R.plurals.stop_count, trip.stopCount, trip.stopCount), trip.smoothness,
        )
        val n = NotificationCompat.Builder(context, CH_SUMMARY)
            .setSmallIcon(R.drawable.ic_stat_hejje)
            .setColor(ContextCompat.getColor(context, R.color.accent))
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open({ putExtra(EXTRA_TRIP_ID, trip.id) }, requestCode = 2))
            .setAutoCancel(true)
            .build()
        notify(ID_SUMMARY, n)
    }

    /**
     * A trip saved without a vehicle (started by hand or by motion, no device answered): which was
     * it? One tap on [choices] (at most two vehicles, the passenger when there is only one); the
     * trip page for anything else. Nothing that depends on the vehicle is shown until then.
     */
    fun vehicleQuestion(trip: TripEntity, choices: List<com.canis.hejje.domain.Vehicle>, f: Formatter = context.formatter()) {
        if (!canPost()) return
        fun answer(vehicleId: Long, passenger: Boolean, code: Int) = PendingIntent.getBroadcast(
            context, ID_VEHICLE + trip.id.toInt() * 4 + code,
            Intent(context, ControlReceiver::class.java).setAction(ControlReceiver.ACTION_SET_VEHICLE)
                .putExtra(ControlReceiver.EXTRA_TRIP, trip.id).putExtra(ControlReceiver.EXTRA_VEHICLE, vehicleId)
                .putExtra(ControlReceiver.EXTRA_PASSENGER, passenger),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val page = open({ putExtra(EXTRA_TRIP_ID, trip.id) }, requestCode = ID_VEHICLE + trip.id.toInt() * 4 + 3)
        val b = NotificationCompat.Builder(context, CH_VEHICLE)
            .setSmallIcon(R.drawable.ic_stat_hejje)
            .setColor(ContextCompat.getColor(context, R.color.accent))
            .setContentTitle(context.getString(R.string.notif_vehicle_title))
            .setContentText(context.getString(R.string.notif_vehicle_text, f.distance(trip.distanceM), f.duration(trip.totalMs), f.time(trip.startTime)))
            .setContentIntent(page)
            .setAutoCancel(true)
        val picks = choices.take(2)
        picks.forEachIndexed { i, v -> b.addAction(0, v.label(context), answer(v.id, false, i)) }
        if (picks.size < 2) b.addAction(0, context.getString(R.string.passenger), answer(com.canis.hejje.domain.Vehicle.UNSET_ID, true, 2))
        b.addAction(0, context.getString(R.string.notif_vehicle_other), page)
        notify(ID_VEHICLE + trip.id.toInt(), b.build())
    }

    fun cancelVehicleQuestion(tripId: Long) = manager.cancel(ID_VEHICLE + tripId.toInt())

    /**
     * Android did not let a drive start by itself (no "Allow all the time", battery limits, a
     * phone maker's restrictions). One tap starts it, from an app screen, where it is allowed.
     */
    fun startRefused() {
        if (!canPost()) return
        val intent = Intent(context, com.canis.hejje.widget.WidgetStartActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(com.canis.hejje.widget.WidgetStartActivity.EXTRA_RETRY, true)
        val tap = PendingIntent.getActivity(context, 8, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        notify(
            ID_START,
            NotificationCompat.Builder(context, CH_START)
                .setSmallIcon(R.drawable.ic_stat_hejje)
                .setColor(ContextCompat.getColor(context, R.color.accent))
                .setContentTitle(context.getString(R.string.notif_start_refused_title))
                .setContentText(context.getString(R.string.notif_start_refused_text))
                .setContentIntent(tap)
                .addAction(0, context.getString(R.string.notif_start_refused_action), tap)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setAutoCancel(true)
                .build(),
        )
    }

    fun cancelStartRefused() = manager.cancel(ID_START)

    /** A replay video being made: progress, or paused while the app is in the background. */
    fun replayProgress(percent: Int, paused: Boolean, tripId: Long) {
        if (!canPost()) return
        val n = NotificationCompat.Builder(context, CH_REPLAY)
            .setSmallIcon(R.drawable.ic_stat_hejje)
            .setColor(ContextCompat.getColor(context, R.color.accent))
            .setContentTitle(context.getString(if (paused) R.string.replay_notif_paused else R.string.replay_notif_making))
            .setContentText(context.getString(if (paused) R.string.replay_notif_paused_text else R.string.replay_notif_percent, percent))
            .setProgress(100, percent.coerceIn(0, 100), false)
            .setOngoing(!paused)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open({ putExtra(EXTRA_TRIP_ID, tripId); putExtra(EXTRA_OPEN_REPLAY, true) }, requestCode = 5))
            .build()
        notify(ID_REPLAY, n)
    }

    /** The replay is saved: a tap plays it. */
    fun replayDone(saved: android.net.Uri?, tripId: Long) {
        if (!canPost()) return
        val tap = if (saved != null) {
            PendingIntent.getActivity(
                context, 6, Intent(Intent.ACTION_VIEW).setDataAndType(saved, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } else {
            open({ putExtra(EXTRA_TRIP_ID, tripId); putExtra(EXTRA_OPEN_REPLAY, true) }, requestCode = 6)
        }
        val n = NotificationCompat.Builder(context, CH_REPLAY)
            .setSmallIcon(R.drawable.ic_stat_hejje)
            .setColor(ContextCompat.getColor(context, R.color.accent))
            .setContentTitle(context.getString(R.string.replay_notif_done))
            .setContentText(context.getString(if (saved != null) R.string.replay_saved else R.string.replay_done))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        notify(ID_REPLAY, n)
    }

    fun cancelReplay() = manager.cancel(ID_REPLAY)

    /** Location is off as a drive starts: one tap shows Android's "Turn on location?" dialog. */
    /** The drive has not moved for a while and ends in [minutes] unless kept going. */
    fun stillWarning(minutes: Int) {
        val keep = PendingIntent.getBroadcast(
            context, 2, Intent(context, ControlReceiver::class.java).setAction(ControlReceiver.ACTION_KEEP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        notify(
            ID_STILL,
            NotificationCompat.Builder(context, CH_STILL)
                .setSmallIcon(R.drawable.ic_stat_hejje)
                .setColor(ContextCompat.getColor(context, R.color.accent))
                .setContentTitle(context.getString(R.string.notif_still_title))
                .setContentText(context.resources.getQuantityString(R.plurals.notif_still_text, minutes, minutes))
                .setContentIntent(open())
                .addAction(0, context.getString(R.string.action_keep_recording), keep)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setTimeoutAfter(StillWatch.WARN_BEFORE_MS)
                .setAutoCancel(true)
                .build(),
        )
    }

    fun cancelStillWarning() = manager.cancel(ID_STILL)

    /** The GitHub backup stopped and needs the person (a new token, the repository, privacy). */
    fun backupFailed(reason: com.canis.hejje.data.GithubBackup.Reason) {
        val text = when (reason) {
            com.canis.hejje.data.GithubBackup.Reason.BAD_TOKEN -> R.string.notif_backup_token
            com.canis.hejje.data.GithubBackup.Reason.PUBLIC -> R.string.notif_backup_public
            else -> R.string.notif_backup_repo
        }
        notify(
            ID_BACKUP,
            NotificationCompat.Builder(context, CH_BACKUP)
                .setSmallIcon(R.drawable.ic_stat_hejje)
                .setColor(ContextCompat.getColor(context, R.color.accent))
                .setContentTitle(context.getString(R.string.notif_backup_title))
                .setContentText(context.getString(text))
                .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(text)))
                .setContentIntent(open(requestCode = 9))
                .setAutoCancel(true)
                .build(),
        )
    }

    /** Another phone deleted trips or places; they wait here until the person confirms. */
    fun syncDeletes(count: Int) {
        val text = context.resources.getQuantityString(R.plurals.notif_sync_deletes, count, count)
        notify(
            ID_SYNC,
            NotificationCompat.Builder(context, CH_BACKUP)
                .setSmallIcon(R.drawable.ic_stat_hejje)
                .setColor(ContextCompat.getColor(context, R.color.accent))
                .setContentTitle(context.getString(R.string.notif_sync_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open(requestCode = 10))
                .setAutoCancel(true)
                .build(),
        )
    }

    /** Homelab sync stopped and needs attention (token refused). */
    fun homelabFailed(reason: com.canis.hejje.data.HomelabSync.Reason) {
        val text = when (reason) {
            com.canis.hejje.data.HomelabSync.Reason.BAD_TOKEN -> R.string.notif_homelab_token
            else -> R.string.notif_homelab_error
        }
        notify(
            ID_HOMELAB_BACKUP,
            NotificationCompat.Builder(context, CH_BACKUP)
                .setSmallIcon(R.drawable.ic_stat_hejje)
                .setColor(ContextCompat.getColor(context, R.color.accent))
                .setContentTitle(context.getString(R.string.notif_homelab_title))
                .setContentText(context.getString(text))
                .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(text)))
                .setContentIntent(open(requestCode = 13))
                .setAutoCancel(true)
                .build(),
        )
    }

    /** Another phone deleted trips or places on the homelab; they wait here until confirmed. */
    fun homelabSyncDeletes(count: Int) {
        val text = context.resources.getQuantityString(R.plurals.notif_sync_deletes, count, count)
        notify(
            ID_HOMELAB_SYNC,
            NotificationCompat.Builder(context, CH_BACKUP)
                .setSmallIcon(R.drawable.ic_stat_hejje)
                .setColor(ContextCompat.getColor(context, R.color.accent))
                .setContentTitle(context.getString(R.string.notif_homelab_sync_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open(requestCode = 14))
                .setAutoCancel(true)
                .build(),
        )
    }

    /** The drive was saved after standing still; recording carries on if the vehicle moves on. */
    fun watching(): Notification {
        val stop = PendingIntent.getBroadcast(
            context, 1, Intent(context, ControlReceiver::class.java).setAction(ControlReceiver.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CH_RECORDING)
            .setSmallIcon(R.drawable.ic_stat_hejje)
            .setColor(ContextCompat.getColor(context, R.color.accent))
            .setContentTitle(context.getString(R.string.notif_watch_title))
            .setContentText(context.getString(R.string.notif_watch_text))
            .setContentIntent(open())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, context.getString(R.string.action_done), stop)
            .build()
    }

    fun locationTurnOn() {
        val intent = Intent(context, com.canis.hejje.recording.LocationPromptActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val tap = PendingIntent.getActivity(context, 5, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        notify(
            ID_LOCATION,
            NotificationCompat.Builder(context, CH_LOCATION)
                .setSmallIcon(R.drawable.ic_stat_hejje)
                .setColor(ContextCompat.getColor(context, R.color.accent))
                .setContentTitle(context.getString(R.string.notif_location_on_title))
                .setContentText(context.getString(R.string.notif_location_on_text))
                .setContentIntent(tap)
                .addAction(0, context.getString(R.string.notif_location_on_action), tap)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setAutoCancel(true)
                .build(),
        )
    }

    /** The drive is saved and Location was off before it: offer a shortcut to switch it off again. */
    fun locationTurnOff() {
        val intent = Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val tap = PendingIntent.getActivity(context, 6, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        notify(
            ID_LOCATION,
            NotificationCompat.Builder(context, CH_LOCATION)
                .setSmallIcon(R.drawable.ic_stat_hejje)
                .setColor(ContextCompat.getColor(context, R.color.accent))
                .setContentTitle(context.getString(R.string.notif_location_off_title))
                .setContentText(context.getString(R.string.notif_location_off_text))
                .setContentIntent(tap)
                .addAction(0, context.getString(R.string.notif_location_off_action), tap)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setTimeoutAfter(30 * 60_000L)
                .build(),
        )
    }

    fun cancel(id: Int) = manager.cancel(id)

    fun updateRecording(n: Notification) = notify(ID_RECORDING, n)

    private fun notify(id: Int, n: Notification) {
        try {
            if (canPost()) manager.notify(id, n)
        } catch (_: SecurityException) {
            // Permission was revoked between the check and the call.
        }
    }

    companion object {
        const val CH_RECORDING = "recording"
        const val CH_STILL = "still"
        const val ID_STILL = 8
        const val CH_SUMMARY = "summary"
        private const val CH_UPDATES_OLD = "updates"
        const val CH_LOCATION = "location"
        const val CH_FOOD = "food"
        const val CH_FOOD_FEEDBACK = "food-feedback"
        const val ID_RECORDING = 1
        const val ID_SUMMARY = 2
        const val ID_LOCATION = 4
        const val ID_REPLAY = 7
        const val ID_BACKUP = 9
        const val ID_SYNC = 10
        const val ID_START = 11
        const val ID_NAV = 12
        const val ID_HOMELAB_BACKUP = 13
        const val ID_HOMELAB_SYNC = 14
        const val CH_NAV = "navigation"
        private const val ID_VEHICLE = 2_000_000
        const val CH_VEHICLE = "vehicle"
        const val CH_START = "start"
        const val CH_BACKUP = "backup"
        const val CH_REPLAY = "replay"
        const val EXTRA_OPEN_REPLAY = "open_replay"
        private const val ID_FOOD = 1_000
        private const val ID_FOOD_FEEDBACK = 500_000
        const val EXTRA_TRIP_ID = "trip_id"
    }
}
