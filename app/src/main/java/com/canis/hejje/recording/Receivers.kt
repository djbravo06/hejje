package com.canis.hejje.recording

import android.bluetooth.BluetoothDevice
import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.IntentCompat
import com.canis.hejje.HejjeApp
import com.canis.hejje.data.DriveLog
import com.canis.hejje.domain.Garage

private val Context.container get() = (applicationContext as HejjeApp).container

/**
 * Standard Bluetooth connect/disconnect broadcasts. These still reach apps that are not running
 * (they are on Android's list of exempted broadcasts) and act as the fallback trigger.
 */
class BluetoothReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        val address = CarBluetooth.deviceAddress(device) ?: return
        // Only devices that belong to a vehicle in the garage.
        if (Garage.addresses(context.container.settings.current.vehicles).none { it.equals(address, ignoreCase = true) }) return
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> context.container.controller.carConnected(DriveLog.SOURCE_BLUETOOTH, address)
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> context.container.controller.carDisconnected(source = DriveLog.SOURCE_BLUETOOTH, address = address)
        }
    }
}

/**
 * Companion-device presence: Android binds this service when the linked car connects, which both
 * wakes the app and permits starting the recording service from the background.
 */
@RequiresApi(31)
class CarPresenceService : CompanionDeviceService() {
    // Android 16+: precise events.
    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        if (Build.VERSION.SDK_INT < 36) return
        val address = CarBluetooth.addressOf(this, event.associationId) ?: return
        when (event.event) {
            DevicePresenceEvent.EVENT_BT_CONNECTED -> container.controller.carConnected(DriveLog.SOURCE_COMPANION, address)
            DevicePresenceEvent.EVENT_BT_DISCONNECTED -> container.controller.carDisconnected(source = DriveLog.SOURCE_COMPANION, address = address)
        }
    }

    // Android 12-15: "appeared" can also mean "in Bluetooth LE range", so confirm the real connection.
    @Deprecated("Replaced by onDevicePresenceEvent on Android 16")
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        if (Build.VERSION.SDK_INT >= 33) appeared(associationInfo.deviceMacAddress?.toString())
    }

    @Deprecated("Replaced by onDevicePresenceEvent on Android 16")
    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        if (Build.VERSION.SDK_INT >= 33) disappeared(associationInfo.deviceMacAddress?.toString())
    }

    @Deprecated("Replaced on Android 13")
    override fun onDeviceAppeared(address: String) {
        if (Build.VERSION.SDK_INT < 33) appeared(address)
    }

    @Deprecated("Replaced on Android 13")
    override fun onDeviceDisappeared(address: String) {
        if (Build.VERSION.SDK_INT < 33) disappeared(address)
    }

    private fun appeared(address: String?) {
        if (Build.VERSION.SDK_INT >= 36 || address == null) return
        CarBluetooth.isConnected(this, address) { if (it) container.controller.carConnected(DriveLog.SOURCE_COMPANION, address) }
    }

    private fun disappeared(address: String?) {
        if (Build.VERSION.SDK_INT >= 36 || address == null) return
        CarBluetooth.isConnected(this, address) { if (!it) container.controller.carDisconnected(source = DriveLog.SOURCE_COMPANION, address = address) }
    }
}

/** After a reboot or an app update: the app process starts (which runs recovery) and re-arms its triggers. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val c = context.container
        Garage.addresses(c.settings.current.vehicles).forEach { CarBluetooth.observe(context, it) }
        c.scheduleWork()
    }
}

/** The "Stop" button on the recording notification. */
class ControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_STOP -> context.container.controller.manualStop()
            ACTION_KEEP -> context.container.controller.keepRecording()
        }
    }

    companion object {
        const val ACTION_STOP = "com.canis.hejje.action.STOP"
        const val ACTION_KEEP = "com.canis.hejje.action.KEEP"
    }
}
