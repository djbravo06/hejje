package com.canis.hejje.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.app.Activity
import android.companion.CompanionDeviceManager
import android.content.IntentSender
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.canis.hejje.recording.CarBluetooth
import kotlinx.coroutines.launch

/** Starts Android's companion-device pairing for [address]. [onResult] gets true when the car is linked. */
@Composable
fun rememberCarLinker(onResult: (Boolean) -> Unit): (String) -> Unit {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val address = pending
        pending = null
        val ok = result.resultCode == Activity.RESULT_OK
        if (ok) CarBluetooth.observe(context, address)
        onResult(ok && CarBluetooth.isLinked(context, address))
    }
    return link@{ address ->
        val cdm = context.getSystemService(CompanionDeviceManager::class.java)
        if (cdm == null || !CarBluetooth.supportsLink(context)) {
            onResult(false)
            return@link
        }
        pending = address
        val callback = object : CompanionDeviceManager.Callback() {
            override fun onAssociationPending(intentSender: IntentSender) = launch(intentSender)

            @Deprecated("Used before Android 13")
            override fun onDeviceFound(intentSender: IntentSender) {
                if (Build.VERSION.SDK_INT < 33) launch(intentSender)
            }

            private fun launch(intentSender: IntentSender) {
                runCatching { launcher.launch(IntentSenderRequest.Builder(intentSender).build()) }.onFailure { onResult(false) }
            }

            override fun onFailure(error: CharSequence?) {
                pending = null
                onResult(false)
            }
        }
        runCatching { cdm.associate(CarBluetooth.associationRequest(address), callback, null) }.onFailure { onResult(false) }
    }
}
