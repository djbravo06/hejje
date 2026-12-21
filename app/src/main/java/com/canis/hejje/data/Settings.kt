package com.canis.hejje.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking

data class SettingsData(
    val carAddress: String? = null,
    val carName: String? = null,
    val autoRecord: Boolean = true,
    /** Start drives when Android detects you are in a vehicle or on a bicycle, or leave the parking spot (needs "Physical activity"). */
    val motionStart: Boolean = false,
    val mergeGapMin: Int = 90,
    val minTripM: Int = 0,
    val miles: Boolean = false,
    /** 0 = best accuracy (1 s charging / 2 s battery), 1 = battery saver (2 s / 5 s). */
    val gpsMode: Int = 0,
    /** 0 = low, 1 = normal, 2 = high. */
    val brakeSensitivity: Int = 1,
    val placeLookup: Boolean = true,
    val tileCacheMb: Int = 200,
    /** 0 = right away, 1 = after 5 minutes, 2 = when the trip can no longer continue, 3 = off. */
    val summaryTiming: Int = 0,
    val widgetLastTrip: Boolean = true,
    /** Offer to turn Location on when a drive starts with it off, and off again afterwards. */
    val locationPrompts: Boolean = true,
    /** 0 = follow system, 1 = light, 2 = dark. */
    val theme: Int = 0,
    val backupUri: String? = null,
    val lastBackup: Long = 0,
    val backupKeep: Int = 4,
    /** The folder backup: [BackupEvery.DAILY], [BackupEvery.WEEKLY], [BackupEvery.MONTHLY] or [BackupEvery.MANUAL]. */
    val backupEvery: Int = BackupEvery.WEEKLY,
    val zonesInApp: Boolean = false,
    /** The engine rests at the end of trip pages and Insights (OBD drives only). */
    val showEngine: Boolean = true,
    val routeBySpeed: Boolean = true,
    /** Colour trip routes by fuel economy (trips with OBD fuel figures); wins over [routeBySpeed]. */
    val routeByFuel: Boolean = false,
    /** Fuel colours auto-adjust to this car's own driving (a learned scale) instead of [fuelGreen] and [fuelRed]. */
    val fuelLearned: Boolean = false,
    /** Fuel colours: green at this many km per unit of fuel and better, when not auto-adjusting. */
    val fuelGreen: Int = com.canis.hejje.obd.FuelScale.GREEN,
    /** Fuel colours: red at this many km per unit of fuel and worse, when not auto-adjusting. */
    val fuelRed: Int = com.canis.hejje.obd.FuelScale.RED,
    val onboardingDone: Boolean = false,
    val lastAutoStart: Long = 0,
    val lastProblem: String? = null,
    val lastProblemAt: Long = 0,
    val parkedLat: Double? = null,
    val parkedLon: Double? = null,
    val parkedAt: Long = 0,
    /** Ask about food and coffee stops, and say when a liked one is coming up at meal times. */
    /** Stop reminders: [StopReminders.OFF], [StopReminders.NOTIFY] or [StopReminders.VOICE]. */
    val stopReminders: Int = StopReminders.VOICE,
    /** When you last stopped for food, and for coffee (so it is not suggested again too soon). */
    val lastFoodAt: Long = 0,
    val lastCoffeeAt: Long = 0,
    /** OBD adapter: off by default; when off nothing about it shows or runs. */
    val obdEnabled: Boolean = false,
    /** Connect to the saved adapter whenever a recording starts. */
    val obdAuto: Boolean = true,
    val obdAddress: String? = null,
    val obdName: String? = null,
    /** "classic" or "ble": how the saved adapter talks. */
    val obdTransport: String? = null,
    /** The checked adapter's [com.canis.hejje.obd.ObdProfile], as JSON. */
    val obdProfile: String? = null,
    val obdCheckedAt: Long = 0,
    /** [com.canis.hejje.obd.FuelType] ordinal. */
    val fuelType: Int = 0,
    /** Engine size, cc: only for fuel estimates on cars without an air flow sensor. */
    val engineCc: Int = 1200,
    /** Cylinders the car screen's engine is drawn with. */
    val cylinders: Int = 4,
    /** The engine's highest RPM (0: not set); readings above it are adapter errors, see [com.canis.hejje.obd.RpmLimit]. */
    val maxRpm: Int = 0,
    /** The car screen map's skin: a [com.canis.hejje.auto.CarSkin] key ("auto" follows the car's day and night). */
    val carSkin: String = "auto",
    /** The car map keeps north up instead of turning with the vehicle. */
    val carNorthUp: Boolean = false,
    /** The car map's zoom, as the driver left it (it does not change by itself). */
    val carZoom: Float = 16.5f,
    /** Raised buildings on the car map. */
    val car3d: Boolean = true,
    /** Places left off the car map (their ids). */
    val carHiddenPlaces: Set<Long> = emptySet(),
    /** The car map's tilt, degrees (0 flat), as the driver left it. */
    val carTilt: Float = 50f,
    /** Spoken directions while following an old trip. */
    val carVoice: Boolean = true,
    /** Trip lines follow the roads (and distances are measured along them); off: raw GPS. */
    val followRoads: Boolean = true,
    /** The one-time Insights note that distances now follow the roads: 0 not needed, 1 show, 2 seen. */
    val roadsNote: Int = 0,
    /** Wheel speed correction learned from GPS, and from how many readings. */
    val obdScale: Float = 1f,
    val obdScaleCount: Int = 0,
    /** The garage ([com.canis.hejje.domain.Garage] JSON); null until first edited (then built from the car settings above). */
    val vehiclesJson: String? = null,
    /** The vehicle used last: a manual start uses it. */
    val lastVehicleId: Long = com.canis.hejje.domain.Vehicle.FIRST_ID,
    /** The adapters ([com.canis.hejje.obd.ObdAdapters] JSON); null until first edited (then the one above). */
    val obdAdaptersJson: String? = null,
) {
    /** Every OBD adapter set up (empty: none). */
    val adapters: List<com.canis.hejje.obd.ObdAdapter> by lazy {
        com.canis.hejje.obd.ObdAdapters.decode(obdAdaptersJson)
            ?: obdAddress?.let { listOf(com.canis.hejje.obd.ObdAdapter(1, it, obdName ?: it, obdTransport, obdProfile, obdCheckedAt)) }
            ?: emptyList()
    }

    fun withAdapters(list: List<com.canis.hejje.obd.ObdAdapter>): SettingsData =
        copy(obdAdaptersJson = com.canis.hejje.obd.ObdAdapters.encode(list))

    /**
     * The adapter used on [vehicleId]'s drives: its own choice, or for a car that has not chosen,
     * the first adapter; null for bicycles, OBD off, a bike with none chosen, or one since removed.
     */
    fun adapterFor(vehicleId: Long?): com.canis.hejje.obd.ObdAdapter? {
        val v = vehicle(vehicleId)
        if (!v.usesObd) return null
        return when {
            v.adapterId != null -> adapters.firstOrNull { it.id == v.adapterId }
            v.kind == com.canis.hejje.domain.VehicleKind.CAR -> adapters.firstOrNull()
            else -> null
        }
    }

    /**
     * [vehicleId]'s engine settings. A car's unset values are the ones set for the whole app
     * before cars had their own; a bike's are typical of a small petrol motorbike.
     */
    fun car(vehicleId: Long?): com.canis.hejje.obd.CarSetup {
        val v = vehicle(vehicleId)
        if (v.kind.twoWheeler) return com.canis.hejje.obd.CarSetup(
            fuel = com.canis.hejje.obd.FuelType.entries.getOrElse(v.fuelType ?: 0) { com.canis.hejje.obd.FuelType.PETROL },
            engineCc = v.engineCc ?: com.canis.hejje.obd.CarSetup.BIKE_CC,
            cylinders = v.cylinders ?: 1,
            maxRpm = v.maxRpm ?: 0,
            fuelLearned = v.fuelLearned ?: true,
            fuelGreen = v.fuelGreen ?: com.canis.hejje.obd.FuelScale.BIKE_GREEN,
            fuelRed = v.fuelRed ?: com.canis.hejje.obd.FuelScale.BIKE_RED,
            speedScale = v.speedScale ?: 1f,
            speedScaleCount = v.speedScaleCount ?: 0,
            twoWheeler = true,
        )
        return com.canis.hejje.obd.CarSetup(
            fuel = com.canis.hejje.obd.FuelType.entries.getOrElse(v.fuelType ?: fuelType) { com.canis.hejje.obd.FuelType.PETROL },
            engineCc = v.engineCc ?: engineCc,
            cylinders = v.cylinders ?: cylinders,
            maxRpm = v.maxRpm ?: maxRpm,
            fuelLearned = v.fuelLearned ?: fuelLearned,
            fuelGreen = v.fuelGreen ?: fuelGreen,
            fuelRed = v.fuelRed ?: fuelRed,
            speedScale = v.speedScale ?: obdScale,
            speedScaleCount = v.speedScaleCount ?: obdScaleCount,
        )
    }

    /** The garage with [id]'s vehicle changed by [change]. */
    fun withVehicle(id: Long, change: (com.canis.hejje.domain.Vehicle) -> com.canis.hejje.domain.Vehicle): SettingsData =
        withVehicle(change(vehicle(id)))

    /** Every vehicle in the garage (never empty). */
    val vehicles: List<com.canis.hejje.domain.Vehicle> by lazy {
        com.canis.hejje.domain.Garage.decode(vehiclesJson)
            ?: com.canis.hejje.domain.Garage.legacy(carAddress, carName, autoRecord, brakeSensitivity)
    }

    fun vehicle(id: Long?): com.canis.hejje.domain.Vehicle = com.canis.hejje.domain.Garage.of(vehicles, id)

    /** The garage with [v] added or replaced. */
    fun withVehicle(v: com.canis.hejje.domain.Vehicle): SettingsData {
        val list = vehicles.toMutableList()
        val i = list.indexOfFirst { it.id == v.id }
        if (i >= 0) list[i] = v else list += v
        return copy(vehiclesJson = com.canis.hejje.domain.Garage.encode(list))
    }

    /** With OBD on, the unit [vehicleId]'s fuel is counted in ("L" or "kg"); null with OBD off (nothing about fuel shows). */
    fun fuelUnit(vehicleId: Long? = lastVehicleId): String? = if (obdEnabled) car(vehicleId).fuel.unit else null
    val mergeGapMs: Long get() = mergeGapMin * 60_000L
    val brakeThreshold: Float get() = floatArrayOf(3.6f, 3.0f, 2.5f)[brakeSensitivity.coerceIn(0, 2)]
    val accelThreshold: Float get() = floatArrayOf(3.2f, 2.7f, 2.3f)[brakeSensitivity.coerceIn(0, 2)]
}

private val Context.store: DataStore<Preferences> by preferencesDataStore("settings")

class SettingsStore(context: Context, scope: CoroutineScope) {
    private val store = context.applicationContext.store

    private object K {
        val carAddress = stringPreferencesKey("carAddress")
        val carName = stringPreferencesKey("carName")
        val autoRecord = booleanPreferencesKey("autoRecord")
        val motionStart = booleanPreferencesKey("motionStart")
        val mergeGapMin = intPreferencesKey("mergeGapMin")
        val minTripM = intPreferencesKey("minTripM")
        val miles = booleanPreferencesKey("miles")
        val gpsMode = intPreferencesKey("gpsMode")
        val brakeSensitivity = intPreferencesKey("brakeSensitivity")
        val placeLookup = booleanPreferencesKey("placeLookup")
        val tileCacheMb = intPreferencesKey("tileCacheMb")
        val summaryTiming = intPreferencesKey("summaryTiming")
        val widgetLastTrip = booleanPreferencesKey("widgetLastTrip")
        val locationPrompts = booleanPreferencesKey("locationPrompts")
        val theme = intPreferencesKey("theme")
        val backupUri = stringPreferencesKey("backupUri")
        val lastBackup = longPreferencesKey("lastBackup")
        val backupKeep = intPreferencesKey("backupKeep")
        val backupEvery = intPreferencesKey("backupEvery")
        val zonesInApp = booleanPreferencesKey("zonesInApp")
        val showEngine = booleanPreferencesKey("showEngine")
        val routeBySpeed = booleanPreferencesKey("routeBySpeed")
        val routeByFuel = booleanPreferencesKey("routeByFuel")
        val fuelLearned = booleanPreferencesKey("fuelLearned")
        val fuelGreen = intPreferencesKey("fuelGreen")
        val fuelRed = intPreferencesKey("fuelRed")
        val onboardingDone = booleanPreferencesKey("onboardingDone")
        val lastAutoStart = longPreferencesKey("lastAutoStart")
        val lastProblem = stringPreferencesKey("lastProblem")
        val lastProblemAt = longPreferencesKey("lastProblemAt")
        val parkedLat = doublePreferencesKey("parkedLat")
        val parkedLon = doublePreferencesKey("parkedLon")
        val parkedAt = longPreferencesKey("parkedAt")
        val foodStops = booleanPreferencesKey("foodStops")
        val stopReminders = intPreferencesKey("stopReminders")
        val lastFoodAt = longPreferencesKey("lastFoodAt")
        val lastCoffeeAt = longPreferencesKey("lastCoffeeAt")
        val obdEnabled = booleanPreferencesKey("obdEnabled")
        val obdAuto = booleanPreferencesKey("obdAuto")
        val obdAddress = stringPreferencesKey("obdAddress")
        val obdName = stringPreferencesKey("obdName")
        val obdTransport = stringPreferencesKey("obdTransport")
        val obdProfile = stringPreferencesKey("obdProfile")
        val obdCheckedAt = longPreferencesKey("obdCheckedAt")
        val fuelType = intPreferencesKey("fuelType")
        val engineCc = intPreferencesKey("engineCc")
        val cylinders = intPreferencesKey("cylinders")
        val maxRpm = intPreferencesKey("maxRpm")
        val carSkin = stringPreferencesKey("carSkin")
        val carNorthUp = booleanPreferencesKey("carNorthUp")
        val car3d = booleanPreferencesKey("car3d")
        val carZoom = floatPreferencesKey("carZoom")
        val carHiddenPlaces = stringSetPreferencesKey("carHiddenPlaces")
        val carTilt = floatPreferencesKey("carTilt")
        val carVoice = booleanPreferencesKey("carVoice")
        val followRoads = booleanPreferencesKey("followRoads")
        val roadsNote = intPreferencesKey("roadsNote")
        val obdScale = floatPreferencesKey("obdScale")
        val obdScaleCount = intPreferencesKey("obdScaleCount")
        val vehicles = stringPreferencesKey("vehicles")
        val lastVehicleId = longPreferencesKey("lastVehicleId")
        val obdAdapters = stringPreferencesKey("obdAdapters")
    }

    private fun read(p: Preferences): SettingsData {
        val d = SettingsData()
        return SettingsData(
            carAddress = p[K.carAddress], carName = p[K.carName],
            autoRecord = p[K.autoRecord] ?: d.autoRecord,
            motionStart = p[K.motionStart] ?: d.motionStart,
            mergeGapMin = p[K.mergeGapMin] ?: d.mergeGapMin,
            minTripM = p[K.minTripM] ?: d.minTripM,
            miles = p[K.miles] ?: d.miles,
            gpsMode = p[K.gpsMode] ?: d.gpsMode,
            brakeSensitivity = p[K.brakeSensitivity] ?: d.brakeSensitivity,
            placeLookup = p[K.placeLookup] ?: d.placeLookup,
            tileCacheMb = p[K.tileCacheMb] ?: d.tileCacheMb,
            summaryTiming = p[K.summaryTiming] ?: d.summaryTiming,
            widgetLastTrip = p[K.widgetLastTrip] ?: d.widgetLastTrip,
            locationPrompts = p[K.locationPrompts] ?: d.locationPrompts,
            theme = p[K.theme] ?: d.theme,
            backupUri = p[K.backupUri], lastBackup = p[K.lastBackup] ?: 0,
            backupKeep = p[K.backupKeep] ?: d.backupKeep, backupEvery = p[K.backupEvery] ?: d.backupEvery,
            zonesInApp = p[K.zonesInApp] ?: d.zonesInApp,
            showEngine = p[K.showEngine] ?: d.showEngine,
            routeBySpeed = p[K.routeBySpeed] ?: d.routeBySpeed,
            routeByFuel = p[K.routeByFuel] ?: d.routeByFuel,
            fuelLearned = p[K.fuelLearned] ?: d.fuelLearned,
            fuelGreen = p[K.fuelGreen] ?: d.fuelGreen,
            fuelRed = p[K.fuelRed] ?: d.fuelRed,
            onboardingDone = p[K.onboardingDone] ?: d.onboardingDone,
            lastAutoStart = p[K.lastAutoStart] ?: 0,
            lastProblem = p[K.lastProblem], lastProblemAt = p[K.lastProblemAt] ?: 0,
            parkedLat = p[K.parkedLat], parkedLon = p[K.parkedLon], parkedAt = p[K.parkedAt] ?: 0,
            stopReminders = p[K.stopReminders] ?: if (p[K.foodStops] == false) StopReminders.OFF else d.stopReminders, lastFoodAt = p[K.lastFoodAt] ?: 0, lastCoffeeAt = p[K.lastCoffeeAt] ?: 0,
            obdEnabled = p[K.obdEnabled] ?: d.obdEnabled, obdAuto = p[K.obdAuto] ?: d.obdAuto,
            obdAddress = p[K.obdAddress], obdName = p[K.obdName], obdTransport = p[K.obdTransport],
            obdProfile = p[K.obdProfile], obdCheckedAt = p[K.obdCheckedAt] ?: 0,
            fuelType = p[K.fuelType] ?: d.fuelType, engineCc = p[K.engineCc] ?: d.engineCc, cylinders = p[K.cylinders] ?: d.cylinders, maxRpm = p[K.maxRpm] ?: d.maxRpm,
            carSkin = p[K.carSkin] ?: d.carSkin, carNorthUp = p[K.carNorthUp] ?: d.carNorthUp, car3d = p[K.car3d] ?: d.car3d, carZoom = p[K.carZoom] ?: d.carZoom,
            carHiddenPlaces = p[K.carHiddenPlaces]?.mapNotNull(String::toLongOrNull)?.toSet() ?: emptySet(),
            carTilt = p[K.carTilt] ?: d.carTilt, carVoice = p[K.carVoice] ?: d.carVoice,
            followRoads = p[K.followRoads] ?: d.followRoads, roadsNote = p[K.roadsNote] ?: d.roadsNote,
            obdScale = p[K.obdScale] ?: d.obdScale, obdScaleCount = p[K.obdScaleCount] ?: 0,
            vehiclesJson = p[K.vehicles], lastVehicleId = p[K.lastVehicleId] ?: d.lastVehicleId, obdAdaptersJson = p[K.obdAdapters],
        )
    }

    private fun write(p: androidx.datastore.preferences.core.MutablePreferences, s: SettingsData) {
        fun <T> set(key: Preferences.Key<T>, value: T?) { if (value == null) p.remove(key) else p[key] = value }
        set(K.carAddress, s.carAddress); set(K.carName, s.carName); set(K.autoRecord, s.autoRecord); set(K.motionStart, s.motionStart)
        set(K.mergeGapMin, s.mergeGapMin); set(K.minTripM, s.minTripM); set(K.miles, s.miles)
        set(K.gpsMode, s.gpsMode); set(K.brakeSensitivity, s.brakeSensitivity); set(K.placeLookup, s.placeLookup)
        set(K.tileCacheMb, s.tileCacheMb); set(K.summaryTiming, s.summaryTiming); set(K.widgetLastTrip, s.widgetLastTrip)
        set(K.locationPrompts, s.locationPrompts)
        set(K.theme, s.theme); set(K.backupUri, s.backupUri); set(K.lastBackup, s.lastBackup); set(K.backupKeep, s.backupKeep); set(K.backupEvery, s.backupEvery)
        set(K.zonesInApp, s.zonesInApp)
        set(K.showEngine, s.showEngine)
        set(K.routeBySpeed, s.routeBySpeed); set(K.routeByFuel, s.routeByFuel); set(K.fuelLearned, s.fuelLearned); set(K.fuelGreen, s.fuelGreen); set(K.fuelRed, s.fuelRed); set(K.onboardingDone, s.onboardingDone); set(K.lastAutoStart, s.lastAutoStart)
        set(K.lastProblem, s.lastProblem); set(K.lastProblemAt, s.lastProblemAt)
        set(K.parkedLat, s.parkedLat); set(K.parkedLon, s.parkedLon); set(K.parkedAt, s.parkedAt)
        set(K.stopReminders, s.stopReminders); set(K.lastFoodAt, s.lastFoodAt); set(K.lastCoffeeAt, s.lastCoffeeAt)
        set(K.obdEnabled, s.obdEnabled); set(K.obdAuto, s.obdAuto); set(K.obdAddress, s.obdAddress); set(K.obdName, s.obdName)
        set(K.obdTransport, s.obdTransport); set(K.obdProfile, s.obdProfile); set(K.obdCheckedAt, s.obdCheckedAt)
        set(K.fuelType, s.fuelType); set(K.engineCc, s.engineCc); set(K.cylinders, s.cylinders); set(K.maxRpm, s.maxRpm); set(K.obdScale, s.obdScale); set(K.obdScaleCount, s.obdScaleCount)
        set(K.carSkin, s.carSkin); set(K.carNorthUp, s.carNorthUp); set(K.car3d, s.car3d); set(K.carZoom, s.carZoom)
        set(K.carHiddenPlaces, s.carHiddenPlaces.takeIf { it.isNotEmpty() }?.map(Long::toString)?.toSet())
        set(K.carTilt, s.carTilt); set(K.carVoice, s.carVoice); set(K.followRoads, s.followRoads); set(K.roadsNote, s.roadsNote)
        set(K.vehicles, s.vehiclesJson); set(K.lastVehicleId, s.lastVehicleId); set(K.obdAdapters, s.obdAdaptersJson)
    }

    /** Always holds the latest settings; loaded once up front so background receivers can read it at once. */
    private val state = MutableStateFlow(runBlocking { read(store.data.first()) })

    init {
        scope.launch { store.data.map(::read).collect { state.value = it } }
    }

    /** Always holds the latest settings, including a change made a moment ago by [update]. */
    val data: StateFlow<SettingsData> = state.asStateFlow()

    val current: SettingsData get() = data.value

    suspend fun update(change: (SettingsData) -> SettingsData) {
        // Publish the saved result right away, so code that reads settings next sees the change.
        state.value = read(store.edit { p -> write(p, change(read(p))) })
    }

    /** Portable settings for the backup file (nothing tied to this phone's folders or state). */
    fun export(s: SettingsData): Map<String, String> = mapOf(
        "autoRecord" to s.autoRecord.toString(), "mergeGapMin" to s.mergeGapMin.toString(),
        "minTripM" to s.minTripM.toString(), "miles" to s.miles.toString(), "gpsMode" to s.gpsMode.toString(),
        "brakeSensitivity" to s.brakeSensitivity.toString(), "placeLookup" to s.placeLookup.toString(),
        "tileCacheMb" to s.tileCacheMb.toString(), "summaryTiming" to s.summaryTiming.toString(),
        "widgetLastTrip" to s.widgetLastTrip.toString(), "theme" to s.theme.toString(),
        "locationPrompts" to s.locationPrompts.toString(),
        "zonesInApp" to s.zonesInApp.toString(),
        "showEngine" to s.showEngine.toString(),
        "routeBySpeed" to s.routeBySpeed.toString(), "routeByFuel" to s.routeByFuel.toString(), "fuelLearned" to s.fuelLearned.toString(),
        "fuelGreen" to s.fuelGreen.toString(), "fuelRed" to s.fuelRed.toString(), "backupKeep" to s.backupKeep.toString(),
        "backupEvery" to s.backupEvery.toString(),
        "vehicles" to com.canis.hejje.domain.Garage.encode(s.vehicles),
        "obdAdapters" to com.canis.hejje.obd.ObdAdapters.encode(s.adapters),
    )

    suspend fun import(m: Map<String, String>) = update { s ->
        fun b(k: String, d: Boolean) = m[k]?.toBooleanStrictOrNull() ?: d
        fun i(k: String, d: Int) = m[k]?.toIntOrNull() ?: d
        s.copy(
            autoRecord = b("autoRecord", s.autoRecord), mergeGapMin = i("mergeGapMin", s.mergeGapMin),
            minTripM = i("minTripM", s.minTripM), miles = b("miles", s.miles), gpsMode = i("gpsMode", s.gpsMode),
            brakeSensitivity = i("brakeSensitivity", s.brakeSensitivity), placeLookup = b("placeLookup", s.placeLookup),
            tileCacheMb = i("tileCacheMb", s.tileCacheMb), summaryTiming = i("summaryTiming", s.summaryTiming),
            widgetLastTrip = b("widgetLastTrip", s.widgetLastTrip), theme = i("theme", s.theme),
            locationPrompts = b("locationPrompts", s.locationPrompts),
            zonesInApp = b("zonesInApp", s.zonesInApp),
            showEngine = b("showEngine", s.showEngine),
            routeBySpeed = b("routeBySpeed", s.routeBySpeed), routeByFuel = b("routeByFuel", s.routeByFuel), fuelLearned = b("fuelLearned", s.fuelLearned),
            fuelGreen = i("fuelGreen", s.fuelGreen), fuelRed = i("fuelRed", s.fuelRed), backupKeep = i("backupKeep", s.backupKeep),
            backupEvery = i("backupEvery", s.backupEvery),
            vehiclesJson = m["vehicles"]?.takeIf { com.canis.hejje.domain.Garage.decode(it) != null } ?: s.vehiclesJson,
            // The adapters the restored cars point to (kept when this phone already has some).
            obdAdaptersJson = m["obdAdapters"]?.takeIf { s.adapters.isEmpty() && com.canis.hejje.obd.ObdAdapters.decode(it) != null } ?: s.obdAdaptersJson,
        )
    }

    suspend fun reset() {
        state.value = read(store.edit { it.clear() })
    }
}

/** How often the folder backup runs. */
object BackupEvery {
    const val DAILY = 0
    const val WEEKLY = 1
    const val MANUAL = 2
    const val MONTHLY = 3
}

/** Stop reminders: nothing, notifications only, or notifications and the spoken heads-up. */
object StopReminders {
    const val OFF = 0
    const val NOTIFY = 1
    const val VOICE = 2
}

