package com.canis.hejje.auto

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Template
import androidx.car.app.versioning.CarAppApiLevels
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.lifecycleScope
import com.canis.hejje.HejjeApp
import com.canis.hejje.R
import com.canis.hejje.data.db.TripEntity
import com.canis.hejje.domain.Geo
import com.canis.hejje.ui.formatter
import kotlinx.coroutines.launch

/** Which old trip to follow: the latest ones, and the latest trip to each of the user's places. */
internal class DriveAgainScreen(carContext: CarContext) : Screen(carContext) {
    private val container = (carContext.applicationContext as HejjeApp).container
    private var recent: List<TripEntity>? = null
    private var toPlaces: List<Pair<String, TripEntity>> = emptyList()

    init {
        lifecycleScope.launch {
            val trips = container.trips.all().filter { !it.passenger && it.distanceM >= MIN_M }.sortedByDescending { it.startTime }
            val zones = container.db.zones().all()
            toPlaces = zones.mapNotNull { z ->
                trips.firstOrNull { Geo.distance(it.endLat, it.endLon, z.lat, z.lon) <= z.radiusM.coerceAtLeast(150.0) }?.let { z.name to it }
            }
            recent = trips
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val title = carContext.getString(R.string.car_drive_again)
        val t = ListTemplate.Builder()
        val trips = recent
        if (trips == null) {
            t.setLoading(true)
        } else if (trips.isEmpty()) {
            t.setSingleList(ItemList.Builder().setNoItemsMessage(carContext.getString(R.string.car_no_trips)).build())
        } else {
            val limit = runCatching { carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST) }.getOrDefault(6)
            val placeRows = toPlaces.take(limit / 2)
            val recentRows = trips.take((limit - placeRows.size).coerceAtLeast(1))
            fun list(rows: List<Pair<String?, TripEntity>>) = ItemList.Builder().apply {
                rows.forEach { (place, trip) -> addItem(row(place, trip)) }
            }.build()
            if (placeRows.isNotEmpty()) t.addSectionedList(SectionedItemList.create(list(placeRows.map { it.first to it.second }), carContext.getString(R.string.car_to_places)))
            t.addSectionedList(SectionedItemList.create(list(recentRows.map { null to it }), carContext.getString(R.string.car_recent)))
        }
        if (carContext.carAppApiLevel >= CarAppApiLevels.LEVEL_7) {
            t.setHeader(Header.Builder().setTitle(title).setStartHeaderAction(Action.BACK).build())
        } else {
            @Suppress("DEPRECATION")
            t.setTitle(title).setHeaderAction(Action.BACK)
        }
        return t.build()
    }

    private fun row(place: String?, trip: TripEntity): Row {
        val f = carContext.formatter()
        val name = place ?: carContext.getString(
            R.string.car_trip_route,
            trip.startPlace ?: carContext.getString(R.string.car_trip_fallback),
            trip.endPlace ?: carContext.getString(R.string.car_trip_fallback),
        )
        val day = f.relative(trip.startTime, System.currentTimeMillis())
        return Row.Builder().setTitle(name).addText("${f.distance(trip.distanceM)} · $day")
            .setBrowsable(true)
            .setOnClickListener {
                screenManager.pushForResult(DirectionScreen(carContext, trip, name)) { result ->
                    if (result != null) { setResult(result); finish() }
                }
            }.build()
    }

    private companion object {
        /** Shorter trips are not worth following. */
        const val MIN_M = 1_000.0
    }
}

/** The result of picking a trip to follow. */
internal data class FollowChoice(val tripId: Long, val reversed: Boolean)

/** Follow the trip as it was driven, or back the other way. */
internal class DirectionScreen(carContext: CarContext, private val trip: TripEntity, private val name: String) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val from = trip.startPlace ?: carContext.getString(R.string.car_trip_fallback)
        val to = trip.endPlace ?: carContext.getString(R.string.car_trip_fallback)
        val list = ItemList.Builder()
            .addItem(choice(carContext.getString(R.string.car_as_driven), carContext.getString(R.string.car_trip_route, from, to), false))
            .addItem(choice(carContext.getString(R.string.car_other_way), carContext.getString(R.string.car_trip_route, to, from), true))
            .build()
        val t = ListTemplate.Builder().setSingleList(list)
        if (carContext.carAppApiLevel >= CarAppApiLevels.LEVEL_7) {
            t.setHeader(Header.Builder().setTitle(name).setStartHeaderAction(Action.BACK).build())
        } else {
            @Suppress("DEPRECATION")
            t.setTitle(name).setHeaderAction(Action.BACK)
        }
        return t.build()
    }

    private fun choice(title: String, text: String, reversed: Boolean): Row =
        Row.Builder().setTitle(title).addText(text)
            .setImage(CarIcon.Builder(IconCompat.createWithResource(carContext, if (reversed) R.drawable.ic_turn_u_right else R.drawable.ic_car_heading)).build())
            .setOnClickListener { setResult(FollowChoice(trip.id, reversed)); finish() }
            .build()
}

/** Asked to go somewhere Hejje has no trip to: says so, and how to get one. */
internal class NoTripScreen(carContext: CarContext, private val name: String?) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val title = name?.let { carContext.getString(R.string.nav_no_trip_to, it) } ?: carContext.getString(R.string.nav_no_trip)
        return androidx.car.app.model.MessageTemplate.Builder(carContext.getString(R.string.nav_no_trip_text))
            .setTitle(title)
            .setHeaderAction(Action.BACK)
            .build()
    }
}
