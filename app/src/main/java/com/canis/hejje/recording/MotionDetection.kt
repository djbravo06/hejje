package com.canis.hejje.recording

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.canis.hejje.HejjeApp
import com.canis.hejje.data.DriveLog
import com.canis.hejje.data.SettingsData
import com.canis.hejje.domain.MotionCheck
import com.canis.hejje.domain.VehicleKind
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Start by motion": Android's low-power activity detection (in a vehicle, on a bicycle, walking)
 * and an invisible circle around the parking spot. Neither uses GPS until movement is seen; the
 * drive they start is kept only once GPS shows real travel (see [MotionCheck]).
 */
@SuppressLint("MissingPermission") // every entry point checks the permissions first
object MotionDetection {
    private const val FENCE_ID = "parked"
    /** The circle around the parking spot, metres. */
    const val FENCE_M = 150f

    /** Google Play services is there (the detection comes from it); without it the setting is not offered. */
    fun available(context: Context): Boolean = runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    }.getOrDefault(false)

    /** "Physical activity" (Android 10+; granted with the app before that). */
    fun hasPermission(context: Context): Boolean = Build.VERSION.SDK_INT < 29 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    private fun hasLocation(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            (Build.VERSION.SDK_INT < 29 || ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED)

    private fun intent(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
        context, action.hashCode(),
        Intent(context, MotionReceiver::class.java).setAction(action),
        // Play services adds the result to it.
        PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0),
    )

    /** Switches the detection on or off to match the settings; safe to call often. Never throws. */
    fun sync(context: Context, s: SettingsData) {
        val on = s.motionStart && available(context) && hasPermission(context)
        runCatching { if (on) watchActivity(context) else stopActivity(context) }
        runCatching {
            if (on && hasLocation(context) && s.parkedLat != null && s.parkedLon != null) watchParking(context, s.parkedLat, s.parkedLon)
            else stopParking(context)
        }
    }

    private fun watchActivity(context: Context) {
        fun t(activity: Int, enter: Boolean) = ActivityTransition.Builder().setActivityType(activity)
            .setActivityTransition(if (enter) ActivityTransition.ACTIVITY_TRANSITION_ENTER else ActivityTransition.ACTIVITY_TRANSITION_EXIT).build()
        val request = ActivityTransitionRequest(
            listOf(
                t(DetectedActivity.IN_VEHICLE, true), t(DetectedActivity.ON_BICYCLE, true),
                t(DetectedActivity.WALKING, true), t(DetectedActivity.ON_FOOT, true), t(DetectedActivity.STILL, true),
            ),
        )
        ActivityRecognition.getClient(context).requestActivityTransitionUpdates(request, intent(context, ACTION_ACTIVITY))
    }

    private fun stopActivity(context: Context) {
        ActivityRecognition.getClient(context).removeActivityTransitionUpdates(intent(context, ACTION_ACTIVITY))
    }

    private fun watchParking(context: Context, lat: Double, lon: Double) {
        val fence = Geofence.Builder().setRequestId(FENCE_ID).setCircularRegion(lat, lon, FENCE_M)
            .setExpirationDuration(Geofence.NEVER_EXPIRE).setTransitionTypes(Geofence.GEOFENCE_TRANSITION_EXIT)
            .setNotificationResponsiveness(0).build()
        // No alert for already being outside it when it is set up: only for leaving.
        val request = GeofencingRequest.Builder().setInitialTrigger(0).addGeofence(fence).build()
        LocationServices.getGeofencingClient(context).addGeofences(request, intent(context, ACTION_PARKING))
    }

    private fun stopParking(context: Context) {
        LocationServices.getGeofencingClient(context).removeGeofences(listOf(FENCE_ID))
    }

    /**
     * Left the parking spot: on foot (walking away from the car) or driving off? One fresh GPS
     * position says: only faster than walking starts a drive, so a walk shows no notification at all.
     */
    suspend fun leftParking(context: Context, bicycle: Boolean): Boolean {
        if (!hasLocation(context)) return false
        val client = LocationServices.getFusedLocationProviderClient(context)
        val request = CurrentLocationRequest.Builder().setPriority(Priority.PRIORITY_HIGH_ACCURACY).setMaxUpdateAgeMillis(15_000).build()
        val fix = withTimeoutOrNull(6_000) { runCatching { client.getCurrentLocation(request, null).await() }.getOrNull() } ?: return false
        if (!fix.hasSpeed()) return false
        return fix.speed * 3.6f >= MotionCheck.fastKmh(if (bicycle) VehicleKind.BICYCLE else null)
    }

    const val ACTION_ACTIVITY = "com.canis.hejje.action.ACTIVITY"
    const val ACTION_PARKING = "com.canis.hejje.action.PARKING"
}

/** Activity changes and leaving the parking spot, from Google Play services. */
class MotionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = (context.applicationContext as HejjeApp).container
        when (intent.action) {
            MotionDetection.ACTION_ACTIVITY -> {
                if (!ActivityTransitionResult.hasResult(intent)) return
                val result = ActivityTransitionResult.extractResult(intent) ?: return
                // The newest change says where you are now.
                val e = result.transitionEvents.lastOrNull { it.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER } ?: return
                when (e.activityType) {
                    DetectedActivity.IN_VEHICLE -> {
                        c.controller.ridingDetected()
                        c.controller.motionDetected(DriveLog.MOTION_VEHICLE)
                    }
                    DetectedActivity.ON_BICYCLE -> {
                        c.controller.ridingDetected()
                        c.controller.motionDetected(DriveLog.MOTION_BICYCLE, bicycle = true)
                    }
                    DetectedActivity.WALKING, DetectedActivity.ON_FOOT -> c.controller.walkingDetected()
                }
                // A device that is connected while Android missed telling us: start its drive now.
                c.controller.catchUp()
            }
            MotionDetection.ACTION_PARKING -> {
                val event = GeofencingEvent.fromIntent(intent) ?: return
                if (event.hasError() || event.geofenceTransition != Geofence.GEOFENCE_TRANSITION_EXIT) return
                if (c.controller.isRecording) return
                val s = c.settings.current
                val bicycle = s.vehicle(s.lastVehicleId).kind == VehicleKind.BICYCLE
                val done = goAsync()
                CoroutineScope(Dispatchers.Main).launch {
                    try {
                        if (MotionDetection.leftParking(context, bicycle)) c.controller.motionDetected(DriveLog.MOTION_PARKING, bicycle)
                    } finally {
                        done.finish()
                    }
                }
            }
        }
    }
}
