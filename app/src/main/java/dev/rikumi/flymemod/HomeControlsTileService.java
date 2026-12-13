package dev.rikumi.flymemod;

import android.content.ComponentName;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

public final class HomeControlsTileService extends TileService {
    @Override public void onStartListening() {
        super.onStartListening();
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel(getString(R.string.ui_home_controls_tile));
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_home_controls_tile));
        tile.setState(Tile.STATE_INACTIVE);
        tile.updateTile();
    }

    @Override public void onClick() {
        super.onClick();
        List<Intent> candidates = new ArrayList<>();
        candidates.add(new Intent().setComponent(new ComponentName(
                "com.android.systemui", "com.android.systemui.controls.ui.ControlsActivity")));
        candidates.addAll(HomeControlsLaunchIntents.apps(this));
        if (!FocusModeSupport.launchActivityAndCollapse(this, candidates)) {
            Toast.makeText(this, R.string.ui_home_controls_no_app, Toast.LENGTH_SHORT).show();
        }
    }
}
