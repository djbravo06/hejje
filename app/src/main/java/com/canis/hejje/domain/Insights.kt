package com.canis.hejje.domain

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

data class TripSummary(
    val id: Long,
    val start: Long,
    val end: Long,
    val distanceM: Double,
    val movingMs: Long,
    val maxSpeed: Float,
    val endPlace: String? = null,
    val tags: List<String> = emptyList(),
    val circuity: Double? = null,
    val twistiness: Double? = null,
    val altMax: Float? = null,
    val nightShare: Float = 0f,
    val idleMs: Long = 0,
    val bandsMs: List<Long>? = null,
    val cruising: Float? = null,
    val hardEvents: Int = 0,
    val vehicleId: Long = Vehicle.FIRST_ID,
    val kind: VehicleKind = VehicleKind.CAR,
    val passenger: Boolean = false,
)

data class Totals(val trips: Int = 0, val distanceM: Double = 0.0, val movingMs: Long = 0, val durationMs: Long = 0)

object Insights {
    /** Weeks start on Monday. */
    fun weekStart(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    fun dayOf(epochMs: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()

    fun totals(trips: List<TripSummary>): Totals = Totals(
        trips.size, trips.sumOf { it.distanceM }, trips.sumOf { it.movingMs }, trips.sumOf { it.end - it.start },
    )
}
