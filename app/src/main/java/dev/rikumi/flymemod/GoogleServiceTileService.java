package dev.rikumi.flymemod;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.database.ContentObserver;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class GoogleServiceTileService extends TileService {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ContentObserver observer = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { refresh(); }
    };
    private boolean listening, pending, pendingToggle, notInstalled;
    private int request;
    private String unavailable;

    @Override public void onStartListening() {
        super.onStartListening();
        if (!listening) {
            listening = true;
            try {
                getContentResolver().registerContentObserver(
                        Settings.Global.getUriFor(GoogleServiceTile.SETTING), false, observer);
            } catch (RuntimeException ignored) {}
        }
        refresh();
        send(false);
    }

    @Override public void onStopListening() {
        if (listening) {
            try { getContentResolver().unregisterContentObserver(observer); }
            catch (RuntimeException ignored) {}
        }
        listening = false;
        // Collapsing the shade ends listening before the toggle result may arrive.
        if (!pendingToggle) {
            pending = false;
            request++;
        }
        super.onStopListening();
    }

    @Override public void onDestroy() {
        if (listening) {
            try { getContentResolver().unregisterContentObserver(observer); }
            catch (RuntimeException ignored) {}
        }
        listening = false;
        request++;
        main.removeCallbacksAndMessages(null);
        io.shutdownNow();
        super.onDestroy();
    }

    @Override public void onClick() {
        super.onClick();
        if (pending) return;
        if (isLocked()) unlockAndRun(() -> send(true));
        else send(true);
    }

    private void send(boolean toggle) {
        if (pending) return;
        pending = true;
        pendingToggle = toggle;
        int currentRequest = ++request;
        if (toggle) refresh();
        Intent intent = new Intent(GoogleServiceTile.ACTION).setPackage(GoogleServiceTile.SYSTEM_UI)
                .putExtra(GoogleServiceTile.TOGGLE, toggle);
        // The final result is canceled when no hooked SystemUI receiver is present.
        try {
            sendOrderedBroadcast(intent, null, new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (currentRequest == request) complete(getResultCode(), toggle);
                }
            }, main, Activity.RESULT_CANCELED, null, null);
        } catch (RuntimeException error) {
            complete(Activity.RESULT_CANCELED, toggle);
        }
    }

    private void complete(int result, boolean toggle) {
        if (result == Activity.RESULT_CANCELED) {
            notInstalled = false;
            unavailable = null;
            if (toggle) {
                fallbackToggle();
            } else {
                pending = false;
                pendingToggle = false;
                refresh();
            }
            return;
        }
        pending = false;
        pendingToggle = false;
        notInstalled = result == GoogleServiceTile.NOT_INSTALLED;
        unavailable = result == Activity.RESULT_OK ? null : getString(switch (result) {
            case GoogleServiceTile.NOT_INSTALLED -> R.string.google_service_not_installed;
            case GoogleServiceTile.WRITE_FAILED -> R.string.google_service_write_failed;
            case GoogleServiceTile.LOCKED -> R.string.google_service_locked;
            default -> R.string.google_service_bridge_unavailable;
        });
        refresh();
        if (toggle && result == Activity.RESULT_OK) {
            boolean enabled = readEnabled();
            Toast.makeText(this, getString(enabled ? R.string.google_service_enabled : R.string.google_service_disabled),
                    Toast.LENGTH_SHORT).show();
        } else if (toggle && unavailable != null) {
            Toast.makeText(this, unavailable, Toast.LENGTH_LONG).show();
        }
    }

    private void fallbackToggle() {
        io.execute(() -> {
            boolean target = !readEnabled();
            boolean switched = tryWriteSetting(target) || tryRootWriteSetting(target);
            main.post(() -> {
                pending = false;
                pendingToggle = false;
                if (switched) {
                    refresh();
                } else {
                    openGoogleSettingsFallback();
                }
            });
        });
    }

    private boolean tryWriteSetting(boolean target) {
        try {
            return Settings.Global.putInt(getContentResolver(), GoogleServiceTile.SETTING, target ? 1 : 0);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private boolean tryRootWriteSetting(boolean target) {
        return SystemSettingsKt.runRoot("settings put global " + GoogleServiceTile.SETTING + " " + (target ? 1 : 0)) != null;
    }

    private void openGoogleSettingsFallback() {
        FocusModeSupport.launchActivityAndCollapse(this, List.of(
                new Intent().setComponent(new ComponentName(
                        "com.android.settings", "com.android.settings.Settings$AccountDashboardActivity")),
                new Intent(Settings.ACTION_SYNC_SETTINGS),
                new Intent(Settings.ACTION_SETTINGS)
        ));
    }

    private boolean readEnabled() {
        try {
            return Settings.Global.getInt(getContentResolver(), GoogleServiceTile.SETTING, 0) == 1;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private void refresh() {
        if (!listening) return;
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean enabled = readEnabled();
        String status = pending && pendingToggle ? getString(R.string.google_service_pending)
                : notInstalled && unavailable != null ? unavailable
                : getString(enabled ? R.string.google_service_enabled : R.string.google_service_disabled);
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_google_service_tile));
        tile.setLabel(getString(R.string.google_service_tile));
        tile.setState(notInstalled ? Tile.STATE_UNAVAILABLE
                : (enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE));
        if (Build.VERSION.SDK_INT >= 29) tile.setSubtitle(status);
        tile.setContentDescription(getString(R.string.google_service_tile) + "，" + status);
        tile.updateTile();
    }
}
