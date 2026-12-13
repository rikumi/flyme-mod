package dev.rikumi.flymemod;

import android.view.View;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.Consumer;

final class ConnectivitySubtitleHooks {
    private static final String CONNECTIVITY_TILE = "com.flyme.systemui.qs.tiles.ConnectivityTile";
    private static final String WIFI_TILE = "com.flyme.systemui.qs.tiles.WifiTile";
    private static final String BLUETOOTH_TILE = "com.android.systemui.qs.tiles.BluetoothTile";
    private static final String CONNECTIVITY_VIEW = "com.flyme.systemui.qs.tileimpl.ConnectivityQSTileViewImpl";
    private static final String TILE_VIEW = "com.android.systemui.qs.tileimpl.QSTileViewImpl";

    private ConnectivitySubtitleHooks() {}

    static void install(ClassLoader loader, SignalHooks.Installer installer,
                        Consumer<Method> deoptimize) throws ReflectiveOperationException {
        Class<?> stateClass = loader.loadClass("com.android.systemui.plugins.qs.QSTile$State");
        Class<?> booleanStateClass = loader.loadClass("com.android.systemui.plugins.qs.QSTile$BooleanState");
        Field stateField = stateClass.getField("state");
        Field specField = stateClass.getField("spec");
        Field secondaryLabelField = stateClass.getField("secondaryLabel");
        Field transientField = stateClass.getField("isTransient");
        Field valueField = booleanStateClass.getField("value");

        Class<?> connectivityTile = loader.loadClass(CONNECTIVITY_TILE);
        Class<?> wifiTile = loader.loadClass(WIFI_TILE);
        Class<?> bluetoothTile = loader.loadClass(BLUETOOTH_TILE);

        for (String method : new String[]{"updateWifiState", "updateBluetoothState"}) {
            Method target = connectivityTile.getDeclaredMethod(method, booleanStateClass, Object.class);
            installer.hook(CONNECTIVITY_TILE, method, chain -> {
                Object result = chain.proceed();
                clearSubtitleWhenDisabled(chain.getArg(0), stateField, valueField, transientField, secondaryLabelField);
                return result;
            }, booleanStateClass, Object.class);
            deoptimize.accept(target);
        }

        Method wifiUpdate = wifiTile.getDeclaredMethod("handleUpdateState", booleanStateClass, Object.class);
        installer.hook(WIFI_TILE, "handleUpdateState", chain -> {
            Object result = chain.proceed();
            clearSubtitleWhenDisabled(chain.getArg(0), stateField, valueField, transientField, secondaryLabelField);
            return result;
        }, booleanStateClass, Object.class);
        deoptimize.accept(wifiUpdate);

        Method btUpdate = bluetoothTile.getDeclaredMethod("mzHandleUpdateState", booleanStateClass, Object.class);
        installer.hook(BLUETOOTH_TILE, "mzHandleUpdateState", chain -> {
            Object result = chain.proceed();
            clearSubtitleWhenDisabled(chain.getArg(0), stateField, valueField, transientField, secondaryLabelField);
            return result;
        }, booleanStateClass, Object.class);
        deoptimize.accept(btUpdate);

        for (Class<?> type : new Class<?>[]{connectivityTile, wifiTile, bluetoothTile}) {
            for (Method method : type.getDeclaredMethods()) {
                if ("handleUpdateState".equals(method.getName())) {
                    deoptimize.accept(method);
                }
            }
        }

        Class<?> connectivityView = loader.loadClass(CONNECTIVITY_VIEW);
        Field wifiSubtitleField = connectivityView.getField("wifiSubtitle");
        Field bluetoothSubtitleField = connectivityView.getField("bluetoothSubtitle");
        Field lastWifiSnapshotField = connectivityView.getField("lastWifiSnapshot");
        Field lastBluetoothSnapshotField = connectivityView.getField("lastBluetoothSnapshot");
        installer.hook(CONNECTIVITY_VIEW, "handleStateChanged", chain -> {
            Object result = chain.proceed();
            Object view = chain.getThisObject();
            hideSubtitleViewIfDisabled(lastWifiSnapshotField.get(view), (TextView) wifiSubtitleField.get(view),
                    booleanStateClass, stateField, valueField, transientField);
            hideSubtitleViewIfDisabled(lastBluetoothSnapshotField.get(view), (TextView) bluetoothSubtitleField.get(view),
                    booleanStateClass, stateField, valueField, transientField);
            return result;
        }, stateClass);

        Class<?> tileView = loader.loadClass(TILE_VIEW);
        Field tileSecondaryLabelField = tileView.getField("secondaryLabel");
        installer.hook(TILE_VIEW, "handleStateChanged", chain -> {
            Object result = chain.proceed();
            Object state = chain.getArg(0);
            if (state != null && isWifiOrBluetoothSpec((String) specField.get(state))) {
                hideSubtitleViewIfDisabled(state, (TextView) tileSecondaryLabelField.get(chain.getThisObject()),
                        booleanStateClass, stateField, valueField, transientField);
            }
            return result;
        }, stateClass);
    }

    private static void clearSubtitleWhenDisabled(Object booleanState, Field stateField, Field valueField,
                                                  Field transientField, Field secondaryLabelField)
            throws IllegalAccessException {
        if (booleanState == null) return;
        if (isDisabled(booleanState, true, stateField, valueField, transientField)) {
            secondaryLabelField.set(booleanState, "");
        }
    }

    private static void hideSubtitleViewIfDisabled(Object state, TextView subtitle, Class<?> booleanStateClass,
                                                   Field stateField, Field valueField, Field transientField)
            throws IllegalAccessException {
        if (state == null || subtitle == null) return;
        if (isDisabled(state, booleanStateClass.isInstance(state), stateField, valueField, transientField)) {
            if (subtitle.getText().length() > 0) subtitle.setText("");
            if (subtitle.getVisibility() != View.GONE) subtitle.setVisibility(View.GONE);
        }
    }

    private static boolean isDisabled(Object state, boolean isBooleanState, Field stateField,
                                      Field valueField, Field transientField) throws IllegalAccessException {
        if (transientField.getBoolean(state)) return false;
        if (stateField.getInt(state) == 2) return false;
        return !isBooleanState || !valueField.getBoolean(state);
    }

    private static boolean isWifiOrBluetoothSpec(String spec) {
        return "wifi".equals(spec) || "bt".equals(spec) || "bluetooth".equals(spec);
    }
}
