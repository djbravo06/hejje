package com.canis.hejje.widget

import android.appwidget.AppWidgetManager
import com.canis.hejje.data.toPlace
import androidx.compose.runtime.getValue
import android.content.ComponentName
import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.canis.hejje.HejjeApp
import com.canis.hejje.R
import com.canis.hejje.domain.Insights
import com.canis.hejje.ui.formatter
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Home-screen widget: the Trips tab's week card with Start drive, and the dark drive card with
 * Stop drive while recording. Follows light/dark mode.
 */
class HejjeWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(WidgetSizes.all)

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val container = (context.applicationContext as HejjeApp).container
        provideContent {
            val trips by container.trips.trips.collectAsState(initial = emptyList())
            val settings by container.settings.data.collectAsState()
            val zones by container.db.zones().observe().collectAsState(initial = emptyList())
            // The drive is read, not followed: the widget is redrawn about every 30 s while recording.
            WidgetContent(data(context, container, trips, settings, zones.map { it.toPlace() }))
        }
    }

    companion object {
        fun refresh(context: Context) {
            val container = (context.applicationContext as HejjeApp).container
            container.scope.launch { runCatching { HejjeWidget().updateAll(context) } }
        }

        /** Redraws the widget when a drive starts or stops, and about every 30 s during one. */
        suspend fun follow(context: Context, live: kotlinx.coroutines.flow.StateFlow<com.canis.hejje.recording.LiveState?>) {
            var was = false
            var last = 0L
            live.collect { l ->
                val now = System.currentTimeMillis()
                if ((l != null) != was || (l != null && now - last >= 30_000)) {
                    was = l != null
                    last = now
                    runCatching { HejjeWidget().updateAll(context) }
                }
            }
        }

        internal fun data(
            context: Context,
            container: com.canis.hejje.AppContainer,
            trips: List<com.canis.hejje.data.db.TripWithTags>,
            settings: com.canis.hejje.data.SettingsData,
            places: List<com.canis.hejje.domain.NamedPlace>,
            now: Long = System.currentTimeMillis(),
        ): WidgetData {
            val f = context.formatter(settings.miles)
            val zone = ZoneId.systemDefault()
            val monday = Insights.weekStart(LocalDate.now(zone))
            val week = trips.filter { Insights.dayOf(it.trip.startTime, zone) >= monday }
            val line = if (week.isEmpty()) context.getString(R.string.week_none) else context.getString(
                R.string.week_line, context.resources.getQuantityString(R.plurals.trip_count, week.size, week.size), f.duration(week.sumOf { it.trip.movingMs }),
            )
            val lat = settings.parkedLat
            val lon = settings.parkedLon
            val parked = if (lat != null && lon != null) {
                val ago = f.relative(settings.parkedAt, now, zone)
                val mine = com.canis.hejje.domain.Places.placeAt(lat, lon, places)?.name
                val near = com.canis.hejje.ui.trips.parkedPlace(trips.maxByOrNull { it.trip.endTime }?.trip, settings)
                when {
                    mine != null -> context.getString(R.string.parked_at, mine, ago)
                    near != null -> context.getString(R.string.parked_near, near, ago)
                    else -> context.getString(R.string.parked_only, ago)
                }
            } else null
            val live = container.controller.live.value?.let { l ->
                val obd = container.obd.live.value
                val car = obd.status == com.canis.hejje.obd.ObdStatus.LIVE && obd.sample != null
                WidgetLive(
                    f.distanceValue(l.distanceM), f.distanceUnit,
                    f.duration(now - l.startedAt) + " · " + f.time(l.startedAt, zone),
                    context.getString(if (l.hasFix) R.string.drive_recording else R.string.notif_waiting_gps),
                    when {
                        car -> context.getString(R.string.drive_signal_car)
                        l.hasFix -> context.getString(R.string.drive_signal_gps)
                        else -> null
                    },
                )
            }
            val short = if (week.isEmpty()) "" else context.getString(
                R.string.week_short, context.resources.getQuantityString(R.plurals.trip_count, week.size, week.size), f.duration(week.sumOf { it.trip.movingMs }),
            )
            return WidgetData(f.distanceValue(week.sumOf { it.trip.distanceM }), f.distanceUnit, line, short, parked, live)
        }
    }
}

/** Stop drive on the widget. */
class StopDriveAction : androidx.glance.appwidget.action.ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: androidx.glance.action.ActionParameters) {
        val container = (context.applicationContext as HejjeApp).container
        container.controller.manualStop()
        runCatching { HejjeWidget().updateAll(context) }
    }
}

class HejjeWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = HejjeWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetRefresh.schedule(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetRefresh.schedule(context)
    }
}

/**
 * Redraws the widget every 15 minutes while one is on the home screen, so the parked time keeps
 * counting and the week starts again on Monday even without a new trip.
 */
object WidgetRefresh {
    private const val NAME = "widget-refresh"

    fun schedule(context: Context) {
        val wm = WorkManager.getInstance(context)
        val placed = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, HejjeWidgetReceiver::class.java)).isNotEmpty()
        if (placed) {
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<WidgetWorker>(15, TimeUnit.MINUTES).build())
        } else {
            wm.cancelUniqueWork(NAME)
        }
    }
}

class WidgetWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { HejjeWidget().updateAll(applicationContext) }
        return Result.success()
    }
}
