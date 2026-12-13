package dev.rikumi.flymemod;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;

public final class NetworkTileSettingsActivity extends Activity {
    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ComponentName tile = getIntent().getParcelableExtra(Intent.EXTRA_COMPONENT_NAME);
        String name = tile == null ? "" : tile.getClassName();
        Intent destination;
        if (name.equals(NetworkTileService.Wifi.class.getName())) destination = new Intent(Settings.ACTION_WIFI_SETTINGS);
        else if (name.equals(NetworkTileService.Bluetooth.class.getName())) destination = new Intent(Settings.ACTION_BLUETOOTH_SETTINGS);
        else if (name.equals(NetworkTileService.Mobile.class.getName()) || name.equals(NetworkTileService.DataSim.class.getName()))
            destination = new Intent(Intent.ACTION_MAIN).setComponent(new ComponentName("com.android.settings",
                    "com.android.settings.Settings$MobileNetworkSettingsActivity"));
        else if (name.equals(DndTileService.class.getName()) || name.equals(FocusDndTileService.class.getName()))
            destination = new Intent("android.settings.ZEN_MODE_SETTINGS");
        else if (name.equals(GoogleServiceTileService.class.getName()))
            destination = new Intent(Settings.ACTION_SYNC_SETTINGS);
        else destination = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(android.net.Uri.parse("package:" + getPackageName()));
        int flags = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP;
        try { startActivity(destination.addFlags(flags)); }
        catch (android.content.ActivityNotFoundException error) {
            try {
                startActivity(new Intent(
                        (name.equals(DndTileService.class.getName()) || name.equals(FocusDndTileService.class.getName()))
                                ? Settings.ACTION_SOUND_SETTINGS : Settings.ACTION_WIRELESS_SETTINGS).addFlags(flags));
            } catch (android.content.ActivityNotFoundException ignored) {
                startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(flags));
            }
        }
        finish();
    }
}
