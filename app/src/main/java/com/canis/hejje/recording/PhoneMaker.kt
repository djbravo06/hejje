package com.canis.hejje.recording

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Some phone makers stop apps in the background on top of Android's own rules, and let you exempt
 * an app on a page of their own ("Auto-start", "Never sleeping apps"). Whether an app is exempt
 * there cannot be read, so it is only offered, never reported as done.
 */
object PhoneMaker {
    private val pages: Map<String, List<ComponentName>> = mapOf(
        "xiaomi" to listOf(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
        "oppo" to listOf(
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
        ),
        "vivo" to listOf(
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
        ),
        "huawei" to listOf(
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
        ),
        "oneplus" to listOf(ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity")),
        "samsung" to listOf(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")),
        "asus" to listOf(ComponentName("com.asus.mobilemanager", "com.asus.mobilemanager.autostart.AutoStartActivity")),
    )

    /** The maker's key in [pages], from the brand Android reports (Redmi and POCO are Xiaomi, Realme is Oppo, iQOO is Vivo, Honor is Huawei). */
    fun maker(brand: String = Build.MANUFACTURER): String? = when (brand.lowercase().trim()) {
        "xiaomi", "redmi", "poco" -> "xiaomi"
        "oppo", "realme" -> "oppo"
        "vivo", "iqoo" -> "vivo"
        "huawei", "honor" -> "huawei"
        "oneplus" -> "oneplus"
        "samsung" -> "samsung"
        "asus" -> "asus"
        else -> null
    }

    /** Whether this phone's maker is known to stop background apps. */
    fun restricts(): Boolean = maker() != null

    /** Opens the maker's page (or, if none opens, the app's own Android settings). */
    fun open(context: Context) {
        val tries = pages[maker()].orEmpty().map { Intent().setComponent(it) } +
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        for (intent in tries) {
            val ok = runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            if (ok) return
        }
    }
}
