package com.jdkshen.aijspro.vd

import com.google.gson.JsonObject

/**
 * Main-process keepalive while a virtual display is active.
 *
 * The virtual display itself lives in the selected Shizuku / internal-ADB process, but
 * that service is attached to this app's main process (VdHost.attachHost) and the internal
 * ADB broker link also lives here. After the screen turns off the system may otherwise
 * consider this process cached and kill it, disposing the virtual display with it.
 * VdKeepAliveService is declared without android:process so it runs in the main process;
 * it shows an ongoing notification and holds a partial wake lock until every display is
 * gone. The ADB connection / authorization in the same process is consequently kept too.
 */
internal object VdKeepAlive {
    /** Whether listScreens() reports at least one live virtual display. */
    fun hasActiveScreen(inventory: JsonObject?): Boolean {
        val screens = inventory?.get("screens")?.takeIf { it.isJsonArray }?.asJsonArray ?: return false
        return screens.any { it.isJsonObject && it.asJsonObject.get("ok")?.asBoolean == true }
    }
}
