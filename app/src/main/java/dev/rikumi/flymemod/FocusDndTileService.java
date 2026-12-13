package dev.rikumi.flymemod;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Module-provided 1x1 Do Not Disturb / Focus Mode Quick Settings tile with full root and non-root fallbacks. */
public class FocusDndTileService extends TileService {
    static final String SPEC = "custom(dev.rikumi.flymemod/.FocusDndTileService)";
    static final String FULL_SPEC = "custom(dev.rikumi.flymemod/dev.rikumi.flymemod.FocusDndTileService)";
    static final String ACTION = "dev.rikumi.flymemod.action.FOCUS_DND_TILE";
    static final String PERMISSION = "dev.rikumi.flymemod.permission.CONTROL_NETWORK_TILES";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ContentObserver zenObserver = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) {
            if (listening) requestState(false);
        }
    };
    private boolean listening, pending;
    private int generation;

    @Override public void onStartListening() {
        super.onStartListening();
        if (!listening) {
            listening = true;
            try {
                getContentResolver().registerContentObserver(
                        Settings.Global.getUriFor("zen_mode"), false, zenObserver);
            } catch (RuntimeException ignored) {}
        }
        // Paint immediate best-effort state before async bridge/root check finishes.
        applySnapshot(FocusModeSupport.loadLastOrDefault(this, FocusModeSupport.isSystemDndEnabled(this), false), null);
        requestState(false);
    }

    @Override public void onStopListening() {
        if (listening) {
            listening = false;
            try { getContentResolver().unregisterContentObserver(zenObserver); }
            catch (RuntimeException ignored) {}
        }
        super.onStopListening();
    }

    @Override public void onDestroy() {
        listening = false;
        generation++;
        try { getContentResolver().unregisterContentObserver(zenObserver); }
        catch (RuntimeException ignored) {}
        main.removeCallbacksAndMessages(null);
        io.shutdownNow();
        super.onDestroy();
    }

    @Override public void onClick() {
        super.onClick();
        if (pending) return;
        if (isLocked()) unlockAndRun(() -> requestState(true));
        else requestState(true);
    }

    private void requestState(boolean toggle) {
        if (pending || (!listening && !toggle)) return;
        pending = true;
        int req = ++generation;
        Intent intent = new Intent(ACTION).setPackage("com.android.systemui").putExtra("toggle", toggle);
        Runnable timeout = () -> {
            if (generation == req && pending) {
                generation++;
                fallback(toggle);
            }
        };
        main.postDelayed(timeout, 1200);
        try {
            sendOrderedBroadcast(intent, null, new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (generation != req) return;
                    main.removeCallbacks(timeout);
                    if (getResultCode() == Activity.RESULT_OK) {
                        pending = false;
                        applyBridgeResult(getResultExtras(false));
                    } else {
                        fallback(toggle);
                    }
                }
            }, main, Activity.RESULT_CANCELED, null, null);
        } catch (RuntimeException error) {
            main.removeCallbacks(timeout);
            fallback(toggle);
        }
    }

    private void applyBridgeResult(Bundle result) {
        if (result == null) return;
        boolean enabled = result.getBoolean("enabled", FocusModeSupport.isSystemDndEnabled(this));
        FocusModeSupport.FocusKind kind = FocusModeSupport.FocusKind.DND;
        String kindName = result.getString("kind");
        if (kindName != null) {
            try { kind = FocusModeSupport.FocusKind.valueOf(kindName); }
            catch (IllegalArgumentException ignored) {}
        }
        String label = result.getString("label", FocusModeSupport.defaultLabel(this, kind));
        String subtitle = result.getString("subtitle", enabled ? "已开启" : "已关闭");
        FocusModeSupport.saveLastFocus(this, kind, label);
        Icon customIcon = null;
        byte[] png = result.getByteArray("icon_png");
        if (png != null && png.length > 0) {
            Bitmap bmp = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (bmp != null) customIcon = Icon.createWithBitmap(bmp);
        }
        applySnapshot(new FocusModeSupport.FocusSnapshot(enabled, kind, label, subtitle, result.getString("rule_id")), customIcon);
    }

    private void fallback(boolean toggle) {
        io.execute(() -> {
            boolean current = FocusModeSupport.isSystemDndEnabled(this);
            boolean openedSettings = false;
            if (toggle) {
                boolean toggled = FocusModeSupport.toggleViaPolicyOrRoot(this, !current);
                if (!toggled) {
                    openedSettings = true;
                    main.post(() -> FocusModeSupport.openDndSettings(this));
                }
            }
            FocusModeSupport.FocusSnapshot rootSnapshot = FocusModeSupport.queryViaRoot(this);
            FocusModeSupport.FocusSnapshot finalSnapshot = rootSnapshot != null
                    ? rootSnapshot
                    : FocusModeSupport.loadLastOrDefault(this, FocusModeSupport.isSystemDndEnabled(this), false);
            boolean skipUi = openedSettings && !listening;
            main.post(() -> {
                pending = false;
                if (!skipUi) applySnapshot(finalSnapshot, null);
            });
        });
    }

    private void applySnapshot(FocusModeSupport.FocusSnapshot snapshot, Icon customIcon) {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel(snapshot.name());
        tile.setIcon(customIcon != null ? customIcon : Icon.createWithResource(this, FocusModeSupport.iconRes(snapshot.kind())));
        tile.setState(snapshot.enabled() ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        if (Build.VERSION.SDK_INT >= 29) tile.setSubtitle(snapshot.subtitle());
        tile.setContentDescription(snapshot.name() + "，" + snapshot.subtitle());
        tile.updateTile();
    }
}
