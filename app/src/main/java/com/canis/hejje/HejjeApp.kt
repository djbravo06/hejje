package com.canis.hejje

import android.app.Application
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class HejjeApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.notifier.createChannels()
        // If the app was killed or the phone rebooted mid-drive, pick the recording up again.
        container.controller.recover()
        // A vehicle's device that connected while the app was not running.
        container.controller.catchUp()
        container.followMotion()
        container.scope.launch { container.log.prune() }
        container.scope.launch { container.upgradeStats() }
        container.scheduleWork()
        // Keeps the home screen widget's drive card current.
        container.scope.launch { com.canis.hejje.widget.HejjeWidget.follow(this@HejjeApp, container.controller.live) }
        // Back up to GitHub after each saved, edited or deleted trip (or daily, weekly), when set up.
        container.github.watch(
            container.scope, container.trips.trips, container.db.roadSegments().observe(),
            others = listOf(
                container.db.zones().observe(),
                // The vehicles and the other backed-up settings (not the phone's own state).
                container.settings.data.map { container.settings.export(it) },
            ),
        )
        container.github.schedulePeriodic()
        // Sync to your self-hosted homelab when connected (Device + Homelab mode).
        container.homelab.watch(
            container.scope, container.trips.trips, container.db.roadSegments().observe(),
            others = listOf(
                container.db.zones().observe(),
                container.settings.data.map { container.settings.export(it) },
            ),
        )
        container.homelab.watchLive(container.scope, container.controller.live, container.obd.live, container.settings.data)
        container.homelab.schedulePeriodic()
    }
}
