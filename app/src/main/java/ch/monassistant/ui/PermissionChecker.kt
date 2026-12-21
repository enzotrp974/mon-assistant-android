package ch.monassistant.ui

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import ch.monassistant.core.model.PermissionSnapshot

object PermissionChecker {

    private const val ACCESSIBILITY_SERVICE_CLASS = "ch.monassistant.accessibility.AssistantAccessibilityService"
    private const val OVERLAY_SERVICE_CLASS = "ch.monassistant.overlay.FloatingOverlayService"

    fun checkAll(context: Context): PermissionSnapshot {
        return PermissionSnapshot(
            hasMic = hasMic(context),
            hasContacts = hasContacts(context),
            hasOverlay = hasOverlay(context),
            hasAccessibility = isAccessibilityEnabled(context),
            hasNotifications = hasNotifications(context),
            isBatteryUnrestricted = isBatteryUnrestricted(context)
        )
    }

    fun hasMic(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasContacts(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasOverlay(context: Context): Boolean {
        return Settings.canDrawOverlays(context)
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val enabledServices = am
            ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .orEmpty()
        val expectedComponent = ComponentName(context.packageName, ACCESSIBILITY_SERVICE_CLASS)
        val matchedViaManager = enabledServices.any { info ->
            val serviceInfo = info.resolveInfo?.serviceInfo
            if (serviceInfo != null) {
                serviceInfo.packageName == context.packageName &&
                    serviceInfo.name == ACCESSIBILITY_SERVICE_CLASS
            } else {
                info.id == expectedComponent.flattenToString() ||
                    info.id == expectedComponent.flattenToShortString()
            }
        }
        if (matchedViaManager) return true

        val enabledSetting = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabledSetting.split(':').any { entry ->
            val parsed = ComponentName.unflattenFromString(entry.trim())
            parsed == expectedComponent
        }
    }

    fun hasPostNotifications(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        return NotificationManagerCompat
            .getEnabledListenerPackages(context)
            .contains(context.packageName)
    }

    fun hasNotifications(context: Context): Boolean {
        return hasPostNotifications(context) && isNotificationListenerEnabled(context)
    }

    fun isBatteryUnrestricted(context: Context): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
    }

    fun overlaySettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
    }

    fun accessibilitySettingsIntent(): Intent {
        return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    }

    fun notificationListenerSettingsIntent(): Intent {
        return Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    }

    fun batteryOptimizationIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}")
        )
    }

    fun fallbackBatterySettingsIntent(): Intent {
        return Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    }

    fun startOverlayServiceIfPermitted(context: Context): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        return runCatching {
            val intent = Intent().setClassName(context, OVERLAY_SERVICE_CLASS)
            ContextCompat.startForegroundService(context, intent)
            true
        }.getOrDefault(false)
    }
}
