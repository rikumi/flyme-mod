package dev.rikumi.flymemod;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import java.util.Calendar;
import org.json.JSONObject;

final class LockscreenWeatherSupport {
    static final Uri OUTSIDE_WEATHER_URI = Uri.parse("content://com.meizu.flyme.weather.outsideprovider");
    static final Uri STEPOS_OUTSIDE_WEATHER_URI = Uri.parse("content://com.stepos.weather.outsideprovider");
    static final String METHOD_PUT_WEATHER = "put_lockscreen_weather";
    static final String METHOD_GET_WEATHER = "get_lockscreen_weather";
    static final String KEY_TEMP = "temp";
    static final String KEY_GLYPH = "glyph";

    private LockscreenWeatherSupport() {}

    static String resolveSystemWeatherPackage(Context context) {
        if (context == null) return null;
        PackageManager pm = context.getPackageManager();
        for (String pkg : new String[]{"com.meizu.flyme.weather", "com.stepos.weather", "com.hy.weather.mz"}) {
            try {
                pm.getPackageInfo(pkg, 0);
                return pkg;
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        return null;
    }

    static WeatherSnapshot queryOutsideProvider(Context ctx) {
        if (ctx == null) return null;
        for (Uri uri : new Uri[]{OUTSIDE_WEATHER_URI, STEPOS_OUTSIDE_WEATHER_URI}) {
            for (String method : new String[]{"GET_REAL_WEATHER", "GET_WIDGET_WEATHER"}) {
                try {
                    Bundle result = ctx.getContentResolver().call(uri, method, null, null);
                    if (result == null) continue;
                    String json = result.getString("weather");
                    if (TextUtils.isEmpty(json)) continue;
                    WeatherSnapshot snapshot = parseJson(json);
                    if (snapshot != null) return snapshot;
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    static void publishCachedSnapshot(Context ctx, WeatherSnapshot snapshot) {
        if (ctx == null || snapshot == null || TextUtils.isEmpty(snapshot.tempDisplay)) return;
        try {
            Bundle extras = new Bundle();
            extras.putString(KEY_TEMP, snapshot.tempDisplay);
            extras.putInt(KEY_GLYPH, snapshot.glyphType);
            ctx.getContentResolver().call(ModuleSettings.URI, METHOD_PUT_WEATHER, null, extras);
        } catch (Throwable ignored) {
        }
    }

    static WeatherSnapshot queryCachedSnapshot(Context ctx) {
        if (ctx == null) return null;
        try {
            Bundle result = ctx.getContentResolver().call(ModuleSettings.URI, METHOD_GET_WEATHER, null, null);
            if (result == null) return null;
            String temp = result.getString(KEY_TEMP);
            if (TextUtils.isEmpty(temp)) return null;
            int glyph = result.getInt(KEY_GLYPH, WeatherGlyphDrawable.SUN);
            return new WeatherSnapshot(temp, glyph);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static WeatherSnapshot parseJson(String json) {
        try {
            JSONObject root = new JSONObject(json);
            JSONObject src = null;
            JSONObject value = root.optJSONObject("value");
            if (value != null) {
                JSONObject realtime = value.optJSONObject("realtime");
                src = realtime != null ? realtime : value;
            }
            if (src == null) {
                JSONObject widget = root.optJSONObject("widget");
                src = widget != null ? widget : root;
            }
            String temp = src.optString("temp", "");
            String weather = src.optString("weather", "");
            String img = src.optString("img", "");
            return buildSnapshot(temp, weather, img);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static WeatherSnapshot parseBean(Object bean) {
        if (bean == null) return null;
        try {
            String temp = stringGetter(bean, "getTemp");
            String weather = stringGetter(bean, "getWeather");
            String img = stringGetter(bean, "getImg");
            return buildSnapshot(temp, weather, img);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String stringGetter(Object target, String name) {
        try {
            Object val = target.getClass().getMethod(name).invoke(target);
            return val != null ? String.valueOf(val) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    static WeatherSnapshot buildSnapshot(String rawTemp, String weather, String img) {
        if (TextUtils.isEmpty(rawTemp)) return null;
        String clean = rawTemp.trim().replace("℃", "").replace("°C", "").replace("°", "").trim();
        if (clean.isEmpty() || "--".equals(clean)) return null;
        int glyph = resolveGlyphType(img, weather);
        return new WeatherSnapshot(clean + "°", glyph);
    }

    private static int resolveGlyphType(String img, String weather) {
        boolean night = isNightHour();
        if (!TextUtils.isEmpty(img)) {
            String code = img.trim();
            switch (code) {
                case "0": return night ? WeatherGlyphDrawable.MOON : WeatherGlyphDrawable.SUN;
                case "1": return night ? WeatherGlyphDrawable.PARTLY_CLOUDY_NIGHT : WeatherGlyphDrawable.PARTLY_CLOUDY;
                case "2": return WeatherGlyphDrawable.CLOUDY;
                case "4": case "5": return WeatherGlyphDrawable.THUNDER;
                case "3": case "7": case "8": case "9": case "10": case "11": case "12":
                case "19": case "21": case "22": case "23": case "24": case "25":
                    return WeatherGlyphDrawable.RAIN;
                case "6": case "13": case "14": case "15": case "16": case "17":
                case "26": case "27": case "28":
                    return WeatherGlyphDrawable.SNOW;
                case "18": case "32": case "49": case "53": case "54": case "55": case "56": case "57": case "58":
                    return WeatherGlyphDrawable.FOG;
                case "20": case "29": case "30": case "31":
                    return WeatherGlyphDrawable.WIND;
                default: break;
            }
        }
        String desc = weather != null ? weather : "";
        if (desc.contains("雷")) return WeatherGlyphDrawable.THUNDER;
        if (desc.contains("雪") || desc.contains("冰雹")) return WeatherGlyphDrawable.SNOW;
        if (desc.contains("雨")) return WeatherGlyphDrawable.RAIN;
        if (desc.contains("雾") || desc.contains("霾")) return WeatherGlyphDrawable.FOG;
        if (desc.contains("风") || desc.contains("沙") || desc.contains("尘")) return WeatherGlyphDrawable.WIND;
        if (desc.contains("阴")) return WeatherGlyphDrawable.CLOUDY;
        if (desc.contains("云")) return night ? WeatherGlyphDrawable.PARTLY_CLOUDY_NIGHT : WeatherGlyphDrawable.PARTLY_CLOUDY;
        return night ? WeatherGlyphDrawable.MOON : WeatherGlyphDrawable.SUN;
    }

    private static boolean isNightHour() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return hour < 6 || hour >= 18;
    }

    static final class WeatherSnapshot {
        final String tempDisplay;
        final int glyphType;

        WeatherSnapshot(String tempDisplay, int glyphType) {
            this.tempDisplay = tempDisplay;
            this.glyphType = glyphType;
        }
    }

    static final class WeatherGlyphDrawable extends Drawable {
        static final int SUN = 0;
        static final int MOON = 1;
        static final int PARTLY_CLOUDY = 2;
        static final int PARTLY_CLOUDY_NIGHT = 3;
        static final int CLOUDY = 4;
        static final int RAIN = 5;
        static final int THUNDER = 6;
        static final int SNOW = 7;
        static final int FOG = 8;
        static final int WIND = 9;

        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF oval = new RectF();
        private int type = SUN;
        private int color = 0xFFFFFFFF;

        WeatherGlyphDrawable() {
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
        }

        void update(int glyphType, int tintColor) {
            if (this.type == glyphType && this.color == tintColor) return;
            this.type = glyphType;
            this.color = tintColor;
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float size = Math.min(b.width(), b.height());
            if (size <= 0f) return;
            float s = size / 24f;
            stroke.setColor(color);
            fill.setColor(color);
            stroke.setStrokeWidth(Math.max(1.0f, 1.8f * s));

            int save = canvas.save();
            canvas.translate(b.left + (b.width() - size) * 0.5f, b.top + (b.height() - size) * 0.5f);
            switch (type) {
                case SUN -> drawSun(canvas, s, 12f, 12f, 4.6f, 7.6f, 10f);
                case MOON -> drawMoon(canvas, s, 12f, 12f, 7.2f);
                case PARTLY_CLOUDY -> {
                    drawSun(canvas, s, 9.2f, 8.8f, 3.0f, 5.2f, 6.8f);
                    drawCloud(canvas, s, 13.5f, 15.2f, 0.78f);
                }
                case PARTLY_CLOUDY_NIGHT -> {
                    drawMoon(canvas, s, 9.2f, 8.2f, 4.5f);
                    drawCloud(canvas, s, 13.5f, 15.2f, 0.78f);
                }
                case CLOUDY -> drawCloud(canvas, s, 12f, 13.5f, 0.96f);
                case RAIN -> {
                    drawCloud(canvas, s, 12f, 10.2f, 0.85f);
                    for (float x : new float[]{8.2f, 12.0f, 15.8f}) {
                        canvas.drawLine(x * s, 16.4f * s, (x - 1.1f) * s, 20.2f * s, stroke);
                    }
                }
                case THUNDER -> {
                    drawCloud(canvas, s, 12f, 9.8f, 0.85f);
                    path.reset();
                    path.moveTo(13.0f * s, 15.2f * s);
                    path.lineTo(10.0f * s, 19.0f * s);
                    path.lineTo(12.6f * s, 19.0f * s);
                    path.lineTo(11.0f * s, 22.2f * s);
                    canvas.drawPath(path, stroke);
                }
                case SNOW -> {
                    drawCloud(canvas, s, 12f, 10.0f, 0.85f);
                    float r = 1.25f * s;
                    canvas.drawCircle(8.4f * s, 18.0f * s, r, fill);
                    canvas.drawCircle(12.2f * s, 19.5f * s, r, fill);
                    canvas.drawCircle(15.8f * s, 18.0f * s, r, fill);
                }
                case FOG -> {
                    drawCloud(canvas, s, 12f, 9.5f, 0.8f);
                    canvas.drawLine(5.5f * s, 16.5f * s, 18.5f * s, 16.5f * s, stroke);
                    canvas.drawLine(7.0f * s, 19.8f * s, 17.0f * s, 19.8f * s, stroke);
                }
                case WIND -> {
                    canvas.drawLine(4.5f * s, 9.2f * s, 16.5f * s, 9.2f * s, stroke);
                    canvas.drawLine(4.5f * s, 13.2f * s, 19.5f * s, 13.2f * s, stroke);
                    canvas.drawLine(7.0f * s, 17.2f * s, 15.5f * s, 17.2f * s, stroke);
                }
            }
            canvas.restoreToCount(save);
        }

        private void drawSun(Canvas canvas, float s, float cx, float cy, float r, float r1, float r2) {
            canvas.drawCircle(cx * s, cy * s, r * s, fill);
            for (int i = 0; i < 8; i++) {
                double a = i * Math.PI / 4.0;
                float cos = (float) Math.cos(a);
                float sin = (float) Math.sin(a);
                canvas.drawLine((cx + cos * r1) * s, (cy + sin * r1) * s,
                        (cx + cos * r2) * s, (cy + sin * r2) * s, stroke);
            }
        }

        private void drawMoon(Canvas canvas, float s, float cx, float cy, float r) {
            path.reset();
            Path outer = new Path();
            outer.addCircle(cx * s, cy * s, r * s, Path.Direction.CW);
            Path cutout = new Path();
            cutout.addCircle((cx + r * 0.42f) * s, (cy - r * 0.25f) * s, r * 0.82f * s, Path.Direction.CW);
            path.op(outer, cutout, Path.Op.DIFFERENCE);
            canvas.drawPath(path, fill);
        }

        private void drawCloud(Canvas canvas, float s, float cx, float cy, float scale) {
            float w = 16.0f * scale * s;
            float h = 6.2f * scale * s;
            float left = cx * s - w * 0.5f;
            float bottom = cy * s + h * 0.45f;
            oval.set(left, bottom - h, left + w, bottom);
            canvas.drawRoundRect(oval, h * 0.5f, h * 0.5f, fill);
            canvas.drawCircle(cx * s - w * 0.16f, bottom - h * 0.72f, 3.8f * scale * s, fill);
            canvas.drawCircle(cx * s + w * 0.14f, bottom - h * 0.62f, 3.0f * scale * s, fill);
        }

        @Override public void setAlpha(int alpha) { stroke.setAlpha(alpha); fill.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter colorFilter) {
            stroke.setColorFilter(colorFilter);
            fill.setColorFilter(colorFilter);
        }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
