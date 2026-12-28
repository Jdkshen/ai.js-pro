package com.stardust.autojs.core.accessibility

import android.accessibilityservice.AccessibilityServiceInfo
import com.stardust.autojs.core.pref.Pref
import com.stardust.view.accessibility.AccessibilityService

open class AccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        val serviceInfo = serviceInfo
        if (Pref.isStableModeEnabled) {
            serviceInfo.flags = serviceInfo.flags and AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS.inv()
        } else {
            serviceInfo.flags = serviceInfo.flags or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        }
        // Touch exploration belongs to one confirmed script and must never survive a reconnect.
        serviceInfo.flags = serviceInfo.flags and AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE.inv()
        setServiceInfo(serviceInfo)
        super.onServiceConnected()
        notifyConnectionChanged()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        GestureObservation.disconnect(this)
        val result = super.onUnbind(intent)
        notifyConnectionChanged()
        return result
    }

    override fun onDestroy() {
        GestureObservation.disconnect(this)
        super.onDestroy()
        notifyConnectionChanged()
    }

    private fun notifyConnectionChanged() {
        // The setting can remain selected throughout an Android service rebind.
        runCatching {
            val uri = android.net.Uri.parse("content://$packageName.automation.state/connection")
            contentResolver.notifyChange(uri, null, false)
        }
    }
}
