package dev.rikumi.flymemod

import android.content.Context
import android.os.Build
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class XposedFramework {
    VECTOR,
    LSPOSED,
    UNKNOWN,
}

internal enum class LsposedLaunchResult {
    OPENED,
    BROADCAST_SENT,
    FAILED,
}

internal object LsposedLaunchPlan {
    const val VECTOR_HOST_COMMAND =
        "am start -W -a android.intent.action.MAIN -c org.matrix.vector.manager.LAUNCH_MANAGER -f 0x10000000 -n com.android.shell/.BugreportWarningActivity"
    const val VECTOR_MANAGER_COMMAND =
        "am start -W -n org.matrix.vector.manager/.ui.MainActivity"
    const val LSPOSED_MANAGER_COMMAND =
        "am start -W -n org.lsposed.manager/.ui.activity.MainActivity"
    const val VECTOR_DAEMON_CHECK =
        "pidof vectord 2>/dev/null || pgrep -x vectord 2>/dev/null"

    fun frameworkFromNames(names: Iterable<String>): XposedFramework {
        var sawLsposed = false
        for (raw in names) {
            val name = raw.lowercase()
            if ("vector" in name) return XposedFramework.VECTOR
            if ("lsposed" in name) sawLsposed = true
        }
        return if (sawLsposed) XposedFramework.LSPOSED else XposedFramework.UNKNOWN
    }

    fun directCommands(framework: XposedFramework): List<String> = when (framework) {
        // Never target com.android.shell/.BugreportWarningActivity unless Vector is confirmed active,
        // otherwise Android launches the real system bug-report warning dialog.
        XposedFramework.VECTOR -> listOf(
            VECTOR_MANAGER_COMMAND,
            VECTOR_HOST_COMMAND,
            LSPOSED_MANAGER_COMMAND,
        )
        XposedFramework.LSPOSED, XposedFramework.UNKNOWN -> listOf(
            LSPOSED_MANAGER_COMMAND,
            VECTOR_MANAGER_COMMAND,
        )
    }

    fun secretCodeCommand(sdkInt: Int = Build.VERSION.SDK_INT): String {
        val action = if (sdkInt >= Build.VERSION_CODES.Q)
            "android.telephony.action.SECRET_CODE" else "android.provider.Telephony.SECRET_CODE"
        return "am broadcast -a $action -d android_secret_code://5776733 android"
    }

    fun isActivityStarted(output: String?): Boolean =
        output != null && output.contains("Status: ok") && !output.contains("Error:")

    fun hasPidOutput(output: String?): Boolean =
        output != null && output.trim().split(Regex("\\s+")).any { it.isNotEmpty() && it.all(Char::isDigit) }

    fun execute(
        connectedFrameworks: Iterable<String>,
        sdkInt: Int = Build.VERSION.SDK_INT,
        runCommand: (String) -> String?,
    ): LsposedLaunchResult {
        val framework = frameworkFromNames(connectedFrameworks).let { detected ->
            if (detected != XposedFramework.UNKNOWN) detected
            else if (hasPidOutput(runCommand(VECTOR_DAEMON_CHECK))) XposedFramework.VECTOR
            else XposedFramework.UNKNOWN
        }
        val opened = directCommands(framework).any { isActivityStarted(runCommand(it)) }
        if (opened) return LsposedLaunchResult.OPENED
        val sent = runCommand(secretCodeCommand(sdkInt)) != null
        return if (sent) LsposedLaunchResult.BROADCAST_SENT else LsposedLaunchResult.FAILED
    }
}

internal suspend fun launchLsposed(context: Context) {
    val connectedFrameworks = (context.applicationContext as? CameraSettingsBridge)
        ?.xposedServices()
        ?.mapNotNull { runCatching { it.frameworkName }.getOrNull() }
        .orEmpty()
    val result = withContext(Dispatchers.IO) {
        LsposedLaunchPlan.execute(connectedFrameworks, Build.VERSION.SDK_INT, ::runRoot)
    }
    val message = when (result) {
        LsposedLaunchResult.OPENED -> "已打开 LSPosed 管理器"
        LsposedLaunchResult.BROADCAST_SENT -> "已发送意图；若未打开，请在拨号盘输入 *#*#5776733#*#*"
        LsposedLaunchResult.FAILED -> "启动失败，请检查 LSPosed 安装及 root 授权"
    }
    withContext(Dispatchers.Main) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}
