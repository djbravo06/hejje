package com.canis.hejje.obd

import com.canis.hejje.data.SettingsData

/**
 * Finding an adapter for a drive started by hand: the saved adapters are tried in turn (the
 * vehicle's own first), [TRIES] times each, and the first that answers is used. None answering is
 * not a problem: the drive is recorded without OBD.
 */
object ObdSearch {
    const val TRIES = 3

    /** Whether a hand-started drive in [vehicleId] looks for an adapter: never on a bicycle. */
    fun searches(s: SettingsData, vehicleId: Long?): Boolean =
        s.vehicle(vehicleId).kind.motorised && s.adapters.any { it.profile() != null }

    /** The adapters to try for [vehicleId]: its own first, then every other checked one. */
    fun candidates(s: SettingsData, vehicleId: Long?): List<ObdAdapter> {
        val own = s.adapterFor(vehicleId)?.takeIf { it.profile() != null }
        return listOfNotNull(own) + s.adapters.filter { it.id != own?.id && it.profile() != null }
    }

    /**
     * The vehicle the drive is moved to when [adapterId] answered: null when [current] uses that
     * adapter (or no vehicle does), else the first vehicle that does.
     */
    fun owner(s: SettingsData, adapterId: Long, current: Long?): Long? {
        val users = s.vehicles.filter { !it.archived && s.adapterFor(it.id)?.id == adapterId }
        return if (users.isEmpty() || users.any { it.id == current }) null else users.first().id
    }
}
