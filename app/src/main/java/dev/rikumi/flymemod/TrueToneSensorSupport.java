package dev.rikumi.flymemod;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import java.util.List;
import java.util.Locale;

public final class TrueToneSensorSupport {
    private static final String MEIZU_LIGHT_CCT_TYPE = "com.meizu.sensor.light_cct";
    private static volatile Boolean cachedHasSensor;

    private TrueToneSensorSupport() {}

    public static boolean hasColorTempSensor(Context context) {
        Boolean cached = cachedHasSensor;
        if (cached != null) return cached;
        if (context == null) return false;
        boolean present = findColorTempSensor(context) != null;
        cachedHasSensor = present;
        return present;
    }

    public static Sensor findColorTempSensor(Context context) {
        if (context == null) return null;
        SensorManager manager = context.getSystemService(SensorManager.class);
        if (manager == null) return null;
        List<Sensor> sensors = manager.getSensorList(Sensor.TYPE_ALL);
        if (sensors == null || sensors.isEmpty()) return null;

        Sensor wakeupFallback = null;
        for (Sensor sensor : sensors) {
            if (!isColorTempSensor(sensor)) continue;
            if (!sensor.isWakeUpSensor()) return sensor;
            if (wakeupFallback == null) wakeupFallback = sensor;
        }
        return wakeupFallback;
    }

    private static boolean isColorTempSensor(Sensor sensor) {
        if (sensor == null) return false;
        String rawType = sensor.getStringType();
        String type = rawType == null ? "" : rawType.toLowerCase(Locale.ROOT);
        String rawName = sensor.getName();
        String name = rawName == null ? "" : rawName.toLowerCase(Locale.ROOT);

        // 魅族部分无色温传感器机型（如 21Pro）将后置照度传感器也分配了 65541，必须按 stringType 排除。
        if (type.contains("mz_als") || type.contains("rear") || name.contains("rear")) {
            return false;
        }
        if (MEIZU_LIGHT_CCT_TYPE.equals(type)) {
            return true;
        }
        if (type.contains("light_cct")
                || type.contains("color_temp")
                || type.contains("qti.sensor.rgb")
                || type.contains(".cct")) {
            return true;
        }
        return name.contains("cct") || name.contains("color temp");
    }
}
