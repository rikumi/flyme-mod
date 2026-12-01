package dev.rikumi.flymemod;

import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Discovery entry; SystemUI uses its native DndTile when the module is active. */
public final class DndTileService extends TileService {
    static final String SPEC = "custom(dev.rikumi.flymemod/.DndTileService)";
    static final String FULL_SPEC = "custom(dev.rikumi.flymemod/dev.rikumi.flymemod.DndTileService)";

    @Override public void onStartListening() {
        super.onStartListening();
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel(getString(R.string.dnd_tile));
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_module_dnd));
        tile.setState(Tile.STATE_UNAVAILABLE);
        tile.updateTile();
    }
}
