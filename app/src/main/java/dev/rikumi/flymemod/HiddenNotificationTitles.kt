package dev.rikumi.flymemod

import android.content.Context
import android.content.res.Resources

internal fun isSelectInputMethodEntry(entry: HiddenNotificationEntry): Boolean =
    entry.key == HiddenNotificationsService.SELECT_INPUT_METHOD_KEY ||
        (entry.packageName == "android" && entry.notificationId == "8")

internal fun selectInputMethodTitle(context: Context): String {
    val systemRes = Resources.getSystem()
    val id = systemRes.getIdentifier("select_input_method", "string", "android")
    if (id != 0) {
        val value = runCatching { systemRes.getString(id) }.getOrNull()
        if (!value.isNullOrBlank()) return value
    }
    return context.getString(R.string.hidden_notifications_fallback_select_ime)
}

internal fun hiddenNotificationChannelIds(entry: HiddenNotificationEntry): List<String> =
    if (isSelectInputMethodEntry(entry)) listOf(HiddenNotificationsService.SELECT_INPUT_METHOD_CHANNEL)
    else emptyList()

internal fun hiddenNotificationFallbackTitle(context: Context, entry: HiddenNotificationEntry): String =
    if (isSelectInputMethodEntry(entry)) selectInputMethodTitle(context)
    else entry.channelName
