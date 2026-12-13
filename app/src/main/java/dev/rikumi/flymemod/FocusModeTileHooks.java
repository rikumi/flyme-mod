package dev.rikumi.flymemod;

import android.app.Activity;
import android.app.Application;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.util.function.BiConsumer;

/** Bridges SystemUI's FocusModeHelper to module-provided DND/Focus Quick Settings tiles. */
final class FocusModeTileHooks {
    private final BiConsumer<String, Throwable> log;
    private final Class<?> helperClass;
    private final Method getInstance, getFocusMode, getName, getDescription, getIcon, getIconName, setFocusMode;
    private boolean registered;

    FocusModeTileHooks(ClassLoader loader, BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.log = log;
        helperClass = loader.loadClass("com.android.focusmode.FocusModeHelper");
        getInstance = helperClass.getMethod("getInstance");
        getFocusMode = helperClass.getMethod("getFocusMode");
        getName = helperClass.getMethod("getName", Context.class);
        getDescription = helperClass.getMethod("getDescription", Context.class);
        getIcon = helperClass.getMethod("getIcon", Context.class);
        getIconName = helperClass.getMethod("getIconName", Context.class);
        setFocusMode = helperClass.getMethod("setFocusMode", Context.class, boolean.class);
    }

    void install(SignalHooks.Installer installer) {
        installer.hook("com.android.systemui.SystemUIApplication", "onCreate", chain -> {
            Object result = chain.proceed();
            Context context = (Context) chain.getThisObject();
            if (!registered && "com.android.systemui".equals(Application.getProcessName())) {
                context.registerReceiver(new BroadcastReceiver() {
                    @Override public void onReceive(Context ctx, Intent intent) {
                        if (!isOrderedBroadcast() || !FocusDndTileService.ACTION.equals(intent.getAction())) return;
                        try {
                            boolean toggle = intent.getBooleanExtra("toggle", false);
                            KeyguardManager km = ctx.getSystemService(KeyguardManager.class);
                            if (toggle && (km == null || km.isDeviceLocked())) {
                                setResultData("请先解锁设备");
                                return;
                            }
                            setResultExtras(queryOrToggle(ctx, toggle));
                            setResultCode(Activity.RESULT_OK);
                        } catch (Exception error) {
                            log.accept("Cannot handle focus mode tile request", error);
                            setResultData("专注模式状态读取失败");
                        }
                    }
                }, new IntentFilter(FocusDndTileService.ACTION), FocusDndTileService.PERMISSION,
                        new Handler(Looper.getMainLooper()), Context.RECEIVER_EXPORTED);
                registered = true;
            }
            return result;
        });
    }

    private Bundle queryOrToggle(Context context, boolean toggle) throws ReflectiveOperationException {
        Object helper = getInstance.invoke(null);
        Object mode = getFocusMode.invoke(helper);
        boolean enabled = mode != null && (Boolean) mode.getClass().getMethod("isEnabled").invoke(mode);
        if (toggle) {
            setFocusMode.invoke(helper, context, !enabled);
            mode = getFocusMode.invoke(helper);
            enabled = mode != null ? (Boolean) mode.getClass().getMethod("isEnabled").invoke(mode) : !enabled;
        }
        String name = (String) getName.invoke(helper, context);
        String subtitle = (String) getDescription.invoke(helper, context);
        String iconName = (String) getIconName.invoke(helper, context);
        String ruleId = null;
        boolean driving = false;
        if (mode != null) {
            try { ruleId = (String) mode.getClass().getMethod("getRuleId").invoke(mode); }
            catch (ReflectiveOperationException ignored) {}
            try { driving = (Boolean) mode.getClass().getMethod("isDrivingMode").invoke(mode); }
            catch (ReflectiveOperationException ignored) {}
        }
        FocusModeSupport.FocusKind kind = FocusModeSupport.classify(ruleId, name, iconName, driving);
        Bundle out = new Bundle();
        out.putInt("state", enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        out.putBoolean("enabled", enabled);
        out.putString("label", name != null && !name.isBlank() ? name : FocusModeSupport.defaultLabel(context, kind));
        out.putString("subtitle", subtitle != null ? subtitle : (enabled ? "已开启" : "已关闭"));
        out.putString("kind", kind.name());
        if (ruleId != null) out.putString("rule_id", ruleId);
        if (iconName != null) out.putString("icon_name", iconName);
        Drawable drawable = null;
        if (!"dnd".equals(ruleId)) {
            drawable = (Drawable) getIcon.invoke(helper, context);
        } else {
            int dndId = context.getResources().getIdentifier("ic_control_dnd", "drawable", context.getPackageName());
            if (dndId != 0) drawable = context.getDrawable(dndId);
        }
        byte[] png = renderIconPng(drawable);
        if (png != null) out.putByteArray("icon_png", png);
        return out;
    }

    FocusModeSupport.FocusKind currentFocusKind(Context context) {
        if (context == null) return null;
        try {
            Object helper = getInstance.invoke(null);
            Object mode = getFocusMode.invoke(helper);
            String name = (String) getName.invoke(helper, context);
            String iconName = (String) getIconName.invoke(helper, context);
            String ruleId = null;
            boolean driving = false;
            if (mode != null) {
                try { ruleId = (String) mode.getClass().getMethod("getRuleId").invoke(mode); }
                catch (ReflectiveOperationException ignored) {}
                try { driving = (Boolean) mode.getClass().getMethod("isDrivingMode").invoke(mode); }
                catch (ReflectiveOperationException ignored) {}
            }
            return FocusModeSupport.classify(ruleId, name, iconName, driving);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static byte[] renderIconPng(Drawable drawable) {
        if (drawable == null) return null;
        try {
            int size = 96;
            Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            Drawable copy = drawable.getConstantState() != null ? drawable.getConstantState().newDrawable().mutate() : drawable;
            copy.setTint(android.graphics.Color.WHITE);
            copy.setBounds(0, 0, size, size);
            copy.draw(canvas);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
            bitmap.recycle();
            return out.toByteArray();
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
