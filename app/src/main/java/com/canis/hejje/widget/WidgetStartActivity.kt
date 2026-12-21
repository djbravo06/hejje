package com.canis.hejje.widget

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.core.content.ContextCompat
import com.canis.hejje.HejjeApp
import com.canis.hejje.MainActivity

/**
 * Start drive on the widget. An invisible screen for a moment, because Android lets an app start
 * using GPS only while one of its screens is open. Without location permission, the app opens to ask.
 */
class WidgetStartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val controller = (application as HejjeApp).container.controller
        val canLocate = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        when {
            controller.live.value != null -> Unit
            // "Start recording" on the notice shown when Android refused to start a drive by itself.
            canLocate && intent.getBooleanExtra(EXTRA_RETRY, false) -> controller.retryRefusedStart()
            canLocate -> controller.manualStart()
            else -> startActivity(
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }
        HejjeWidget.refresh(this)
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    companion object {
        const val EXTRA_RETRY = "retry"
    }
}
