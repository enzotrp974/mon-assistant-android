package ch.monassistant.accessibility

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import ch.monassistant.core.model.NotificationSnippet
import ch.monassistant.core.runtime.MonAssistantRuntime

/**
 * Captures recent non-sensitive messaging and email notifications into
 * [MonAssistantRuntime.notificationBuffer] for conversational context.
 */
class AssistantNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching { activeNotifications }
            .getOrNull()
            ?.forEach(::recordIfRelevant)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        recordIfRelevant(sbn)
    }

    private fun recordIfRelevant(sbn: StatusBarNotification) {
        val pkg = sbn.packageName?.trim().orEmpty()
        if (pkg.isEmpty() || pkg == packageName) return
        if (SensitiveAppGuard.isSensitivePackage(pkg)) return

        val notification = sbn.notification ?: return
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val messagingStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        if (!isMessagingOrEmailNotification(pkg, notification, messagingStyle != null)) return

        val extras = notification.extras
        var sender = ""
        var body = ""

        if (messagingStyle != null && messagingStyle.messages.isNotEmpty()) {
            val latest = messagingStyle.messages.last()
            sender = latest.person?.name?.toString()?.trim()
                ?: messagingStyle.conversationTitle?.toString()?.trim()
                ?: ""
            body = latest.text?.toString()?.trim().orEmpty()
        }

        if (sender.isBlank()) {
            sender = extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
                ?: extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
                ?: ""
        }
        if (body.isBlank()) {
            body = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
                ?: extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
                ?: ""
        }

        if (sender.isBlank() && body.isBlank()) return
        if (NotificationFilter.shouldIgnoreNotification(pkg, sender, body)) return

        MonAssistantRuntime.notificationBuffer.record(
            NotificationSnippet(
                packageName = pkg,
                appLabel = resolveAppLabel(pkg),
                sender = SecretMasking.mask(sender).take(MAX_SENDER_LENGTH),
                text = SecretMasking.mask(body).take(MAX_TEXT_LENGTH),
                timestampMs = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
            )
        )
    }

    private fun isMessagingOrEmailNotification(
        pkg: String,
        notification: Notification,
        hasMessagingStyle: Boolean
    ): Boolean {
        if (hasMessagingStyle) return true
        val category = notification.category
        if (category == Notification.CATEGORY_MESSAGE ||
            category == Notification.CATEGORY_EMAIL ||
            category == Notification.CATEGORY_SOCIAL
        ) {
            return true
        }
        return pkg in messagingAndEmailPackages
    }

    private fun resolveAppLabel(pkg: String): String {
        return runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)
    }

    companion object {
        private const val MAX_SENDER_LENGTH = 120
        private const val MAX_TEXT_LENGTH = 400

        private val messagingAndEmailPackages = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.samsung.android.messaging",
            "com.google.android.apps.messaging",
            "com.android.mms",
            "com.google.android.gm",
            "com.google.android.gm.lite",
            "com.samsung.android.email.provider",
            "com.samsung.android.email.ui",
            "com.android.email",
            "com.microsoft.office.outlook",
            "com.yahoo.mobile.client.android.mail",
            "ch.protonmail.android",
            "com.infomaniak.mail",
            "com.fsck.k9",
            "net.thunderbird.android",
            "com.readdle.spark",
            "me.bluemail.mail",
            "org.thoughtcrime.securesms",
            "org.telegram.messenger"
        )
    }
}
