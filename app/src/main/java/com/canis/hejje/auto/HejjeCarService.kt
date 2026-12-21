package com.canis.hejje.auto

import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import com.canis.hejje.R

/** Android Auto entry point: Hejje's own map. */
class HejjeCarService : CarAppService() {
    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            // Only Android Auto and Android Automotive (Google's signed hosts) may connect.
            HostValidator.Builder(applicationContext).addAllowedHosts(R.array.car_hosts_allowlist).build()
        }

    override fun onCreateSession(): Session = object : Session() {
        private var screen: CarMapScreen? = null

        override fun onCreateScreen(intent: Intent): Screen =
            CarMapScreen(carContext).also { screen = it; it.navigateTo(intent) }

        /** "Navigate to X" while Hejje is already open. */
        override fun onNewIntent(intent: Intent) {
            screen?.navigateTo(intent)
        }

        override fun onCarConfigurationChanged(newConfiguration: Configuration) {
            super.onCarConfigurationChanged(newConfiguration)
            screen?.onCarConfigurationChanged()
        }
    }
}
