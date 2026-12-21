package com.canis.hejje.auto

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.car.app.model.CarIcon
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver as CarManeuver
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.notification.CarPendingIntent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import com.canis.hejje.AppContainer
import com.canis.hejje.R
import com.canis.hejje.domain.VehicleKind
import com.canis.hejje.domain.nav.Guide
import com.canis.hejje.domain.nav.GuideRoute
import com.canis.hejje.domain.nav.Maneuver
import com.canis.hejje.domain.nav.Maneuvers
import com.canis.hejje.domain.nav.Progress
import com.canis.hejje.domain.nav.Prompt
import com.canis.hejje.domain.nav.Prompter
import com.canis.hejje.domain.nav.Turn
import com.canis.hejje.domain.roads.RoadNet
import com.canis.hejje.notify.Notifier
import com.canis.hejje.ui.formatter
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Turn-by-turn directions along an old trip on the car screen: the next turn and its distance,
 * the distance and time left (as long as the old trip took), spoken prompts in English, and
 * "off the trip" with the way back. Turns come from the trip's line; road names from the map
 * tiles on the phone.
 */
internal class CarGuidance(private val context: Context, private val container: AppContainer, private val scope: CoroutineScope) {
    private var guide: Guide? = null
    private var prompter = Prompter()
    var progress: Progress? = null
        private set
    /** "Home → Office", for the screen. */
    var title: String = ""
        private set
    /** The route's line, to draw. */
    var line: List<Pair<Double, Double>> = emptyList()
        private set
    val active: Boolean get() = guide != null
    /** The route being followed. */
    val route: GuideRoute? get() = guide?.route
    /** The turn the navigation notification last showed. */
    private var notified: Maneuver? = null
    /** Called on the main thread when anything shown changed. */
    var onChanged: (() -> Unit)? = null
    var voice = true
    private var load: Job? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val audio = context.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
        ).build()

    /** Starts following trip [tripId] (the other way when [reversed]). */
    fun start(tripId: Long, reversed: Boolean, onStarted: (Boolean) -> Unit) {
        load?.cancel()
        load = scope.launch {
            val trip = container.trips.trip(tripId)
            val segments = container.trips.segments(tripId)
            val route = withContext(Dispatchers.Default) { GuideRoute.of(segments, reversed) }
            if (trip == null || route == null) { onStarted(false); return@launch }
            val from = trip.startPlace ?: context.getString(R.string.car_trip_fallback)
            val to = trip.endPlace ?: context.getString(R.string.car_trip_fallback)
            title = if (reversed) context.getString(R.string.car_trip_route, to, from) else context.getString(R.string.car_trip_route, from, to)
            line = (0 until route.size).map { route.lat[it] to route.lon[it] }
            guide = Guide(route, withContext(Dispatchers.Default) { Maneuvers.find(route) })
            prompter = Prompter()
            progress = null
            ensureTts()
            onStarted(true)
            onChanged?.invoke()
            // Road names from the map tiles (usually already on the phone from matching the trip).
            runCatching {
                val bicycle = container.trips.vehicleOf(trip.vehicleId).kind == VehicleKind.BICYCLE
                val keys = RoadNet.tilesFor(route.lat, route.lon, margin = 30.0)
                if (keys.size > 400) return@runCatching
                val tiles = container.roadTiles.get(keys)
                val named = withContext(Dispatchers.Default) {
                    val net = RoadNet.build(tiles, route.lat.average(), route.lon.average(), bicycle)
                    Maneuvers.find(route) { lat, lon -> net.nameAt(net.x(lon), net.y(lat), null) }
                }
                if (guide?.route === route) { guide = Guide(route, named); onChanged?.invoke() }
            }
        }
    }

    fun stop() {
        load?.cancel()
        notified = null
        runCatching { NotificationManagerCompat.from(context).cancel(Notifier.ID_NAV) }
        guide = null
        progress = null
        line = emptyList()
        title = ""
        tts?.stop()
        onChanged?.invoke()
    }

    fun release() {
        stop()
        tts?.shutdown()
        tts = null
    }

    fun onFix(lat: Double, lon: Double, speed: Float) {
        val g = guide ?: return
        val p = g.update(lat, lon)
        progress = p
        prompter.next(p, speed)?.let { say(it) }
        notifyTurn(p)
        onChanged?.invoke()
    }

    /**
     * The ongoing navigation notification: the next turn and its distance, shown by the car (as a
     * heads-up when the turn changes) and on the phone.
     */
    private fun notifyTurn(p: Progress) {
        val title: String
        val text: String
        var turn: Turn? = null
        when {
            p.arrived -> { title = context.getString(R.string.nav_arrived); text = this.title; turn = Turn.ARRIVE }
            p.offRoute -> {
                title = context.getString(R.string.nav_off_route)
                text = context.getString(R.string.nav_rejoin, compass(p.rejoinBearing), shortDistance(p.rejoinM))
            }
            else -> {
                val m = p.next ?: return
                title = shortDistance(p.toNext)
                text = instruction(m)
                turn = m.turn
            }
        }
        val changed = p.next != notified || p.offRoute || p.arrived
        notified = p.next
        val open = runCatching {
            CarPendingIntent.getCarApp(context, 0, Intent(Intent.ACTION_VIEW).setComponent(ComponentName(context, HejjeCarService::class.java)), 0)
        }.getOrNull()
        val icon = turn?.let { bitmap(iconRes(it)) }
        val car = CarAppExtender.Builder().setContentTitle(title).setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_hejje).setImportance(NotificationManagerCompat.IMPORTANCE_HIGH)
        icon?.let(car::setLargeIcon)
        open?.let(car::setContentIntent)
        val n = NotificationCompat.Builder(context, Notifier.CH_NAV)
            .setSmallIcon(R.drawable.ic_stat_hejje).setContentTitle(title).setContentText(text)
            .setOngoing(true).setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setOnlyAlertOnce(!changed).setSilent(!changed).extend(car.build())
        icon?.let(n::setLargeIcon)
        try {
            NotificationManagerCompat.from(context).notify(Notifier.ID_NAV, n.build())
        } catch (_: SecurityException) {
            // Notifications not allowed: the car screen still shows the turns.
        }
    }

    private fun bitmap(res: Int): Bitmap? = runCatching {
        val d = ContextCompat.getDrawable(context, res) ?: return null
        val size = (48 * context.resources.displayMetrics.density).toInt()
        createBitmap(size, size).also { b ->
            d.setTint(Color.BLACK); d.setBounds(0, 0, size, size); d.draw(Canvas(b))
        }
    }.getOrNull()

    /** What the car shows above the map: the next turn, or "off the trip". */
    fun navigationInfo(): NavigationTemplate.NavigationInfo? {
        val p = progress ?: return null
        if (p.offRoute) {
            return MessageInfo.Builder(context.getString(R.string.nav_off_route))
                .setText(context.getString(R.string.nav_rejoin, compass(p.rejoinBearing), shortDistance(p.rejoinM)))
                .build()
        }
        if (p.arrived) {
            return MessageInfo.Builder(context.getString(R.string.nav_arrived)).setImage(icon(Turn.ARRIVE)).build()
        }
        val m = p.next ?: return null
        return RoutingInfo.Builder().setCurrentStep(step(m), distance(p.toNext)).build()
    }

    /** Distance and time left, and when that is. */
    fun estimate(): TravelEstimate? {
        val p = progress ?: return null
        val arrive = System.currentTimeMillis() + (p.timeLeft * 1000).toLong()
        return TravelEstimate.Builder(distance(p.remaining), DateTimeWithZone.create(arrive, TimeZone.getDefault()))
            .setRemainingTimeSeconds(p.timeLeft.roundToInt().toLong()).build()
    }

    /** For the car's own display (instrument cluster), where it shows directions. */
    fun trip(): Trip? {
        val p = progress ?: return null
        val m = p.next ?: return null
        val e = estimate() ?: return null
        return Trip.Builder().addStep(step(m), e)
            .addDestination(androidx.car.app.navigation.model.Destination.Builder().setName(title).build(), e)
            .setLoading(false).build()
    }

    private fun step(m: Maneuver): Step {
        val type = when (m.turn) {
            Turn.LEFT -> CarManeuver.TYPE_TURN_NORMAL_LEFT
            Turn.RIGHT -> CarManeuver.TYPE_TURN_NORMAL_RIGHT
            Turn.SLIGHT_LEFT -> CarManeuver.TYPE_TURN_SLIGHT_LEFT
            Turn.SLIGHT_RIGHT -> CarManeuver.TYPE_TURN_SLIGHT_RIGHT
            Turn.SHARP_LEFT -> CarManeuver.TYPE_TURN_SHARP_LEFT
            Turn.SHARP_RIGHT -> CarManeuver.TYPE_TURN_SHARP_RIGHT
            Turn.U_TURN_LEFT -> CarManeuver.TYPE_U_TURN_LEFT
            Turn.U_TURN_RIGHT -> CarManeuver.TYPE_U_TURN_RIGHT
            Turn.ARRIVE -> CarManeuver.TYPE_DESTINATION
        }
        val b = Step.Builder(instruction(m)).setManeuver(CarManeuver.Builder(type).setIcon(icon(m.turn)).build())
        m.road?.let { b.setRoad(it) }
        return b.build()
    }

    /** "Turn left onto Hosur Road". */
    fun instruction(m: Maneuver): String {
        val verb = context.getString(
            when (m.turn) {
                Turn.LEFT -> R.string.nav_left
                Turn.RIGHT -> R.string.nav_right
                Turn.SLIGHT_LEFT -> R.string.nav_slight_left
                Turn.SLIGHT_RIGHT -> R.string.nav_slight_right
                Turn.SHARP_LEFT -> R.string.nav_sharp_left
                Turn.SHARP_RIGHT -> R.string.nav_sharp_right
                Turn.U_TURN_LEFT, Turn.U_TURN_RIGHT -> R.string.nav_u_turn
                Turn.ARRIVE -> R.string.nav_arrive
            },
        )
        return m.road?.takeIf { m.turn != Turn.ARRIVE }?.let { context.getString(R.string.nav_onto, verb, it) } ?: verb
    }

    private fun icon(t: Turn): CarIcon = CarIcon.Builder(IconCompat.createWithResource(context, iconRes(t))).build()

    private fun iconRes(t: Turn): Int =
        when (t) {
            Turn.LEFT -> R.drawable.ic_turn_left
            Turn.RIGHT -> R.drawable.ic_turn_right
            Turn.SLIGHT_LEFT -> R.drawable.ic_turn_slight_left
            Turn.SLIGHT_RIGHT -> R.drawable.ic_turn_slight_right
            Turn.SHARP_LEFT -> R.drawable.ic_turn_sharp_left
            Turn.SHARP_RIGHT -> R.drawable.ic_turn_sharp_right
            Turn.U_TURN_LEFT -> R.drawable.ic_turn_u_left
            Turn.U_TURN_RIGHT -> R.drawable.ic_turn_u_right
            Turn.ARRIVE -> R.drawable.ic_turn_arrive
        }

    private fun miles() = container.settings.current.miles

    private fun distance(m: Double): Distance = if (miles()) {
        val mi = m / 1609.344
        if (mi < 0.1) Distance.create((m * 3.28084 / 50).roundToInt() * 50.0, Distance.UNIT_FEET)
        else Distance.create(mi, if (mi < 10) Distance.UNIT_MILES_P1 else Distance.UNIT_MILES)
    } else {
        if (m < 1000) Distance.create(((m / 10).roundToInt() * 10).toDouble(), Distance.UNIT_METERS)
        else Distance.create(m / 1000, if (m < 10_000) Distance.UNIT_KILOMETERS_P1 else Distance.UNIT_KILOMETERS)
    }

    private fun shortDistance(m: Double): String = context.formatter(miles()).distance(m)

    private fun compass(bearing: Double): String {
        val names = context.resources.getStringArray(R.array.nav_compass)
        return names[(((bearing % 360) + 360 + 22.5) / 45).toInt() % 8]
    }

    /** A distance as spoken: "400 metres", "1.2 kilometres", "500 feet", "0.3 miles". */
    private fun spoken(m: Double): String = if (miles()) {
        val mi = m / 1609.344
        if (mi < 0.1) { val ft = ((m * 3.28084) / 100).roundToInt().coerceAtLeast(1) * 100; context.resources.getQuantityString(R.plurals.nav_feet, ft, ft) }
        else context.getString(R.string.nav_miles, String.format(Locale.US, "%.1f", mi))
    } else {
        if (m < 1000) { val v = m.roundToInt(); context.resources.getQuantityString(R.plurals.nav_metres, v, v) }
        else context.getString(R.string.nav_km, String.format(Locale.US, "%.1f", m / 1000))
    }

    private fun say(p: Prompt) {
        if (!voice) return
        val text = when (p) {
            is Prompt.Soon -> context.getString(R.string.nav_in, spoken(p.metres), instruction(p.m).replaceFirstChar { it.lowercase(Locale.ENGLISH) })
            is Prompt.Now -> instruction(p.m)
            is Prompt.OffRoute -> context.getString(R.string.nav_rejoin_voice, compass(p.bearing))
            Prompt.BackOn -> context.getString(R.string.nav_back_on)
            Prompt.Arrived -> context.getString(R.string.nav_arrived)
        }
        speak(text)
    }

    /** The phone's own voice, English (India where installed); other sound is lowered meanwhile. */
    private fun ensureTts() {
        if (tts != null) return
        tts = TextToSpeech(context) { status ->
            val t = tts ?: return@TextToSpeech
            if (status != TextToSpeech.SUCCESS) return@TextToSpeech
            val india = Locale("en", "IN")
            val lang = if (t.isLanguageAvailable(india) >= TextToSpeech.LANG_AVAILABLE) india else Locale.UK
            t.language = lang
            t.setAudioAttributes(focus.audioAttributes)
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) { audio?.abandonAudioFocusRequest(focus) }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) { audio?.abandonAudioFocusRequest(focus) }
            })
            ttsReady = true
        }
    }

    private fun speak(text: String) {
        val t = tts ?: return
        if (!ttsReady) return
        audio?.requestAudioFocus(focus)
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "hejje-nav")
    }
}
