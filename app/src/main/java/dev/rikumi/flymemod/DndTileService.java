package dev.rikumi.flymemod;

/** Discovery entry; SystemUI uses its native 2x1 DndTile when active, and falls back gracefully otherwise. */
public final class DndTileService extends FocusDndTileService {
    static final String SPEC = "custom(dev.rikumi.flymemod/.DndTileService)";
    static final String FULL_SPEC = "custom(dev.rikumi.flymemod/dev.rikumi.flymemod.DndTileService)";
}
