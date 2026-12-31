package dev.rikumi.flymemod;

/**
 * Pure state-transition rules for {@link ShadeCloseTouchReleaseHooks}.
 * Prevents releasing touch ownership while the sibling panel in separate shade mode remains open.
 */
final class ShadeCloseTouchReleasePolicy {
    static final int TARGET_NONE = 0;
    static final int TARGET_PANEL = 1;
    static final int TARGET_CENTER = 2;
    static final int TARGET_ANY = 3;

    private ShadeCloseTouchReleasePolicy() {}

    static boolean shouldAllowPassThrough(int target, boolean panelOpen, boolean centerOpen, boolean blockedByState) {
        if (blockedByState) return false;
        if (target == TARGET_CENTER) return !panelOpen;
        if (target == TARGET_PANEL) return !centerOpen;
        return target == TARGET_ANY;
    }

    static boolean shouldClearOnVisibilityChange(int closingTarget, boolean isPanel, boolean visible,
                                                 boolean otherPanelOpen) {
        if (visible || otherPanelOpen) return true;
        if (isPanel && closingTarget == TARGET_PANEL) return true;
        return !isPanel && closingTarget == TARGET_CENTER;
    }

    static boolean shouldClearInApply(int closingTarget, boolean blockedByState, boolean windowExpanded,
                                      boolean panelVisible, boolean centerVisible) {
        if (blockedByState || !windowExpanded) return true;
        if (closingTarget == TARGET_CENTER && !centerVisible && panelVisible) return true;
        return closingTarget == TARGET_PANEL && !panelVisible && centerVisible;
    }
}
