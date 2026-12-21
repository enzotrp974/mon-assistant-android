package ch.monassistant.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings

/**
 * Restarts the floating bubble foreground service after device reboot or app update
 * whenever the overlay permission has already been granted.
 */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            if (Settings.canDrawOverlays(context)) {
                FloatingOverlayService.start(context)
            }
        }
    }
}
