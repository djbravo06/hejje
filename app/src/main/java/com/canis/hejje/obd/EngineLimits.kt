package com.canis.hejje.obd

/** Engine readings and settings the drive card and the Garage check against. */
object EngineLimits {
    /** Coolant at or above this is overheating. */
    const val HOT_C = 105f
    /** Above this the engine has caught and is running on its own. */
    const val CAUGHT_RPM = 500f
    const val MIN_CYLINDERS = 1
    const val MAX_CYLINDERS = 6
}
