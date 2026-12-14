package dev.rikumi.flymemod

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object SettingsBackup {
    private const val FORMAT = "dev.rikumi.flymemod.settings"
    private const val LIMIT = 4 * 1024 * 1024
    private const val SYSTEM_LONG_PRESS_ENABLED = "system_long_press_timeout_enabled"
    private const val SYSTEM_LONG_PRESS_VALUE = "system_long_press_timeout_ms"
    private const val SYSTEM_ANIMATION_ENABLED = "system_animation_duration_scale_enabled"
    private const val SYSTEM_ANIMATION_VALUE = "system_animation_duration_scale"

    fun encode(context: Context): String {
        val merged = LinkedHashMap<String, Any?>(ModuleSettings.preferences(context).all)
        val (longPressEnabled, longPressValue) = SystemSetting.LONG_PRESS.read(context)
        merged[SYSTEM_LONG_PRESS_ENABLED] = longPressEnabled
        merged[SYSTEM_LONG_PRESS_VALUE] = longPressValue
        val (animEnabled, animValue) = SystemSetting.ANIMATION.read(context)
        merged[SYSTEM_ANIMATION_ENABLED] = animEnabled
        merged[SYSTEM_ANIMATION_VALUE] = animValue
        return encode(merged)
    }

    fun encode(values: Map<String, *>): String {
        val entries = JSONObject()
        for ((key, value) in values.toSortedMap()) {
            if (value == null) continue
            val type = when (value) {
                is Boolean -> "boolean"
                is Int -> "int"
                is Long -> "long"
                is Float -> "float"
                is String -> "string"
                is Set<*> -> "strings"
                else -> error("Unsupported setting: $key")
            }
            entries.put(
                key,
                JSONObject().put("type", type).put(
                    "value",
                    if (value is Set<*>) JSONArray(value.filterIsInstance<String>().sorted()) else value,
                ),
            )
        }
        return JSONObject()
            .put("format", FORMAT)
            .put("version", 1)
            .put("settings", entries)
            .toString(2)
    }

    fun decode(input: InputStream): Map<String, Any> {
        val data = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(data.size() + count <= LIMIT) { "Settings backup is too large" }
            data.write(buffer, 0, count)
        }
        val document = JSONObject(data.toString(Charsets.UTF_8.name()))
        require(document.getString("format") == FORMAT && document.get("version") == 1) {
            "Unsupported settings backup"
        }
        val entries = document.getJSONObject("settings")
        require(entries.length() <= 10000) { "Too many settings" }
        return buildMap {
            for (key in entries.keys()) {
                require(key.isNotEmpty() && key.length <= 512) { "Invalid setting key" }
                val entry = entries.getJSONObject(key)
                val value = entry.get("value")
                put(
                    key,
                    when (entry.getString("type")) {
                        "boolean" -> {
                            require(value is Boolean)
                            value
                        }
                        "int" -> {
                            require(value is Int || value is Long)
                            val number = (value as Number).toLong()
                            require(number in Int.MIN_VALUE..Int.MAX_VALUE)
                            number.toInt()
                        }
                        "long" -> {
                            require(value is Int || value is Long)
                            (value as Number).toLong()
                        }
                        "float" -> {
                            require(value is Number && value.toFloat().isFinite())
                            value.toFloat()
                        }
                        "string" -> {
                            require(value is String)
                            value
                        }
                        "strings" -> {
                            require(value is JSONArray)
                            buildSet {
                                for (i in 0 until value.length()) {
                                    val item = value.get(i)
                                    require(item is String)
                                    add(item)
                                }
                            }
                        }
                        else -> error("Unsupported setting type")
                    },
                )
            }
        }
    }

    suspend fun restore(context: Context, values: Map<String, Any>) {
        val prefs = ModuleSettings.preferences(context)
        val expected = prefs.all.mapValues { (_, value) ->
            when (value) {
                is Set<*> -> Set::class.java
                else -> value!!.javaClass
            }
        }
        val systemKeys = setOf(
            SYSTEM_LONG_PRESS_ENABLED, SYSTEM_LONG_PRESS_VALUE,
            SYSTEM_ANIMATION_ENABLED, SYSTEM_ANIMATION_VALUE,
        )
        for ((key, value) in values) {
            if (key in systemKeys) continue
            expected[key]?.let { type ->
                require(type.isInstance(value)) { "Invalid setting type: $key" }
            }
        }
        val fontValues = values.filterKeys { SystemFontStore.isFont(it) || it.endsWith("_source_path") }
        val editor = prefs.edit().clear()
        for ((key, value) in values - fontValues.keys - systemKeys) {
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        check(editor.commit()) { "Cannot restore settings" }
        // Run migrations/defaults on the restored preferences.
        ModuleSettings.preferences(context)
        context.contentResolver.notifyChange(ModuleSettings.URI, null)
        HomeControlsTileSettings.sync(context)
        val app = context.applicationContext as? CameraSettingsBridge
        app?.publishNow()
        if (SYSTEM_LONG_PRESS_ENABLED in values) {
            val enabled = values[SYSTEM_LONG_PRESS_ENABLED] == true
            val value = (values[SYSTEM_LONG_PRESS_VALUE] as? Int) ?: SystemSetting.LONG_PRESS.recommended
            SystemSetting.LONG_PRESS.apply(enabled, value)
        }
        if (SYSTEM_ANIMATION_ENABLED in values) {
            val enabled = values[SYSTEM_ANIMATION_ENABLED] == true
            val value = (values[SYSTEM_ANIMATION_VALUE] as? Int) ?: SystemSetting.ANIMATION.recommended
            SystemSetting.ANIMATION.apply(enabled, value)
        }
        if (fontValues.isNotEmpty() || app != null) {
            val services = app?.xposedServices().orEmpty()
            SystemFontStore.enqueue {
                SystemFontStore.restoreBackup(context, fontValues, services)
            }.await()
        }
    }
}

@Composable
internal fun SettingsBackupRows(onImported: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun complete(success: Boolean, error: Throwable? = null) {
        busy = false
        val message = if (success) context.getString(R.string.settings_backup_success)
        else context.getString(R.string.settings_backup_failed, error?.message.orEmpty())
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) {
                    val bytes = SettingsBackup.encode(context.applicationContext).toByteArray(Charsets.UTF_8)
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                }
                complete(true)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                complete(false, error)
            } finally {
                busy = false
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) {
                    val values = checkNotNull(context.contentResolver.openInputStream(uri)).use(SettingsBackup::decode)
                    SettingsBackup.restore(context.applicationContext, values)
                }
                onImported()
                complete(true)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                complete(false, error)
            } finally {
                busy = false
            }
        }
    }
    FluixArrowRow(
        title = context.getString(R.string.settings_export),
        onClick = { if (!busy) exportLauncher.launch("flyme-mod-settings.json") },
    )
    FluixItemDivider()
    FluixArrowRow(
        title = context.getString(R.string.settings_import),
        onClick = { if (!busy) importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
    )
}
