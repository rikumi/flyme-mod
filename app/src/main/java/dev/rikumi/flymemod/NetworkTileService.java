package dev.rikumi.flymemod;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public abstract class NetworkTileService extends TileService {
    static final String ACTION = "dev.rikumi.flymemod.action.NETWORK_TILE";
    static final String PERMISSION = "dev.rikumi.flymemod.permission.CONTROL_NETWORK_TILES";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private boolean listening, pending;
    private int generation;
    protected abstract String kind();
    protected abstract int label();
    protected abstract int icon();
    protected int icon(boolean enabled) { return icon(); }
    protected int icon(Bundle state) { return icon(state != null && state.getInt("state") == Tile.STATE_ACTIVE); }
    protected abstract Bundle fallbackState();
    protected abstract String fallbackRootCommand(boolean currentlyActive);
    protected abstract List<Intent> fallbackSettingsIntents();
    private final Runnable refresh = () -> query(false);

    @Override public void onStartListening() {
        super.onStartListening();
        listening = true;
        applyTile(fallbackState());
        query(false);
    }

    @Override public void onStopListening() {
        listening = false;
        main.removeCallbacks(refresh);
        super.onStopListening();
    }

    @Override public void onDestroy() {
        listening = false;
        generation++;
        main.removeCallbacksAndMessages(null);
        io.shutdownNow();
        super.onDestroy();
    }

    @Override public void onClick() {
        super.onClick();
        if (pending) return;
        if (isLocked()) unlockAndRun(() -> query(true));
        else query(true);
    }

    private void query(boolean toggle) {
        if (pending || (!listening && !toggle)) return;
        main.removeCallbacks(refresh);
        pending = true;
        int request = ++generation;
        Intent intent = new Intent(ACTION).setPackage("com.android.systemui")
                .putExtra("kind", kind()).putExtra("toggle", toggle);
        Runnable timeout = () -> {
            if (generation == request && pending) {
                generation++;
                finish(null, toggle, null);
            }
        };
        main.postDelayed(timeout, 1500);
        try {
            sendOrderedBroadcast(intent, null, new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (generation != request) return;
                    main.removeCallbacks(timeout);
                    finish(getResultCode() == Activity.RESULT_OK ? getResultExtras(false) : null,
                            toggle, getResultData());
                }
            }, main, Activity.RESULT_CANCELED, null, null);
        } catch (RuntimeException error) {
            main.removeCallbacks(timeout);
            finish(null, toggle, null);
        }
    }

    private void finish(Bundle result, boolean toggle, String error) {
        if (result == null) {
            if (toggle) {
                runFallbackClick();
                return;
            }
            pending = false;
            applyTile(fallbackState());
            if (listening) main.postDelayed(refresh, 2000);
            return;
        }
        pending = false;
        applyTile(result);
        if (toggle && error != null) Toast.makeText(this, error, Toast.LENGTH_SHORT).show();
        if (listening) main.postDelayed(refresh, 1500);
    }

    private void runFallbackClick() {
        Bundle current = fallbackState();
        boolean active = current.getInt("state") == Tile.STATE_ACTIVE;
        String cmd = fallbackRootCommand(active);
        io.execute(() -> {
            boolean switched = cmd != null && SystemSettingsKt.runRoot(cmd) != null;
            main.post(() -> {
                pending = false;
                if (switched) {
                    applyTile(fallbackState());
                    if (listening) main.postDelayed(refresh, 1200);
                } else {
                    FocusModeSupport.launchActivityAndCollapse(this, fallbackSettingsIntents());
                }
            });
        });
    }

    private void applyTile(Bundle stateBundle) {
        Tile tile = getQsTile();
        if (tile == null || stateBundle == null) return;
        String subtitle = stateBundle.getString("subtitle", "");
        String tileLabel = stateBundle.getString("label", getString(label()));
        int state = stateBundle.getInt("state", Tile.STATE_INACTIVE);
        tile.setLabel(tileLabel);
        tile.setIcon(Icon.createWithResource(this, icon(stateBundle)));
        tile.setState(state);
        if (Build.VERSION.SDK_INT >= 29) tile.setSubtitle(subtitle);
        tile.setContentDescription(tileLabel + "，" + subtitle);
        tile.updateTile();
    }

    protected final Bundle makeState(boolean active, String subtitle) {
        Bundle out = new Bundle();
        out.putInt("state", active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        out.putString("label", getString(label()));
        out.putString("subtitle", subtitle);
        return out;
    }

    protected final int readGlobalInt(String key, int fallback) {
        try { return Settings.Global.getInt(getContentResolver(), key, fallback); }
        catch (RuntimeException ignored) { return fallback; }
    }

    public static final class Wifi extends NetworkTileService {
        protected String kind() { return "wifi"; }
        protected int label() { return R.string.network_tile_wifi; }
        protected int icon() { return R.drawable.ic_control_wifi; }
        @Override protected Bundle fallbackState() {
            boolean on = readGlobalInt(Settings.Global.WIFI_ON, 0) != 0;
            return makeState(on, on ? "已开启" : "已关闭");
        }
        @Override protected String fallbackRootCommand(boolean currentlyActive) {
            return currentlyActive ? "svc wifi disable" : "svc wifi enable";
        }
        @Override protected List<Intent> fallbackSettingsIntents() {
            return List.of(
                    new Intent(Settings.Panel.ACTION_WIFI),
                    new Intent(Settings.ACTION_WIFI_SETTINGS),
                    new Intent(Settings.ACTION_WIRELESS_SETTINGS)
            );
        }
    }

    public static final class Bluetooth extends NetworkTileService {
        protected String kind() { return "bluetooth"; }
        protected int label() { return R.string.network_tile_bluetooth; }
        protected int icon() { return R.drawable.ic_control_bluetooth; }
        @Override protected Bundle fallbackState() {
            boolean on = readGlobalInt(Settings.Global.BLUETOOTH_ON, 0) != 0;
            return makeState(on, on ? "已开启" : "已关闭");
        }
        @Override protected String fallbackRootCommand(boolean currentlyActive) {
            return currentlyActive ? "cmd bluetooth_manager disable" : "cmd bluetooth_manager enable";
        }
        @Override protected List<Intent> fallbackSettingsIntents() {
            return List.of(
                    new Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
                    new Intent(Settings.ACTION_WIRELESS_SETTINGS)
            );
        }
    }

    public static final class Mobile extends NetworkTileService {
        protected String kind() { return "mobile"; }
        protected int label() { return R.string.network_tile_mobile; }
        protected int icon() { return R.drawable.ic_control_mobile; }
        @Override protected Bundle fallbackState() {
            boolean airplane = readGlobalInt(Settings.Global.AIRPLANE_MODE_ON, 0) != 0;
            boolean on = !airplane && readGlobalInt("mobile_data", 1) != 0;
            return makeState(on, on ? "已开启" : "已关闭");
        }
        @Override protected String fallbackRootCommand(boolean currentlyActive) {
            return currentlyActive ? "svc data disable" : "svc data enable";
        }
        @Override protected List<Intent> fallbackSettingsIntents() {
            return List.of(
                    new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY),
                    new Intent(Intent.ACTION_MAIN).setComponent(new ComponentName(
                            "com.android.settings", "com.android.settings.Settings$MobileNetworkSettingsActivity")),
                    new Intent(Settings.ACTION_DATA_ROAMING_SETTINGS),
                    new Intent(Settings.ACTION_WIRELESS_SETTINGS)
            );
        }
    }

    public static final class DataSim extends NetworkTileService {
        private int lastDataSimSlot = -1;
        protected String kind() { return "sim"; }
        protected int label() { return R.string.network_tile_sim; }
        protected int icon() { return R.drawable.ic_network_sim; }
        @Override protected Bundle fallbackState() {
            return makeState(false, "点击管理数据卡");
        }
        @Override protected String fallbackRootCommand(boolean currentlyActive) {
            return null;
        }
        @Override protected List<Intent> fallbackSettingsIntents() {
            return List.of(
                    new Intent(Intent.ACTION_MAIN).setComponent(new ComponentName(
                            "com.android.settings", "com.android.settings.Settings$MobileNetworkSettingsActivity")),
                    new Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS),
                    new Intent(Settings.ACTION_WIRELESS_SETTINGS)
            );
        }
        @Override protected int icon(Bundle state) {
            if (state == null) return icon();
            if (state.getBoolean("use_plain_mobile_icon", false)) {
                return R.drawable.ic_control_mobile;
            }
            if (state.containsKey("data_sim_slot")) {
                lastDataSimSlot = state.getInt("data_sim_slot", -1);
            } else {
                String subtitle = state.getString("subtitle", "");
                if (subtitle.startsWith("SIM 1 · ")) lastDataSimSlot = 0;
                else if (subtitle.startsWith("SIM 2 · ")) lastDataSimSlot = 1;
                else if (!"正在切换数据卡".equals(subtitle)) lastDataSimSlot = -1;
            }
            return switch (lastDataSimSlot) {
                case 0 -> R.drawable.ic_network_sim_1;
                case 1 -> R.drawable.ic_network_sim_2;
                default -> icon();
            };
        }
    }
}
