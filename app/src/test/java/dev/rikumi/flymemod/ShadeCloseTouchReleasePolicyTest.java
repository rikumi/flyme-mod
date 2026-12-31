package dev.rikumi.flymemod;

public final class ShadeCloseTouchReleasePolicyTest {
    private static int checks;

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError("check " + checks + ": " + message);
    }

    public static void main(String[] args) {
        // Issue #20 / #19: closing Control Center while Notification Shade stays open underneath
        // MUST NOT enable touch pass-through.
        check(!ShadeCloseTouchReleasePolicy.shouldAllowPassThrough(
                ShadeCloseTouchReleasePolicy.TARGET_CENTER, true, true, false),
                "center close must not pass through while notification panel is still open");
        // Closing Notification Shade while Control Center is still open underneath must also block pass-through.
        check(!ShadeCloseTouchReleasePolicy.shouldAllowPassThrough(
                ShadeCloseTouchReleasePolicy.TARGET_PANEL, true, true, false),
                "panel close must not pass through while control center is still open");

        // Closing the sole visible panel is allowed to release touch immediately.
        check(ShadeCloseTouchReleasePolicy.shouldAllowPassThrough(
                ShadeCloseTouchReleasePolicy.TARGET_CENTER, false, true, false),
                "solo control center close should pass through");
        check(ShadeCloseTouchReleasePolicy.shouldAllowPassThrough(
                ShadeCloseTouchReleasePolicy.TARGET_PANEL, true, false, false),
                "solo notification panel close should pass through");
        check(ShadeCloseTouchReleasePolicy.shouldAllowPassThrough(
                ShadeCloseTouchReleasePolicy.TARGET_ANY, true, true, false),
                "full shade collapse should pass through when unblocked");

        // Blocked states (keyguard/bouncer/dozing/heads-up/non-SHADE) never allow pass-through.
        check(!ShadeCloseTouchReleasePolicy.shouldAllowPassThrough(
                ShadeCloseTouchReleasePolicy.TARGET_PANEL, true, false, true),
                "blocked state must deny panel pass-through");
        check(!ShadeCloseTouchReleasePolicy.shouldAllowPassThrough(
                ShadeCloseTouchReleasePolicy.TARGET_CENTER, false, true, true),
                "blocked state must deny center pass-through");
        check(!ShadeCloseTouchReleasePolicy.shouldAllowPassThrough(
                ShadeCloseTouchReleasePolicy.TARGET_NONE, false, false, false),
                "TARGET_NONE must not pass through");

        // Visibility change transitions: becoming visible or leaving the sibling panel open clears pass-through.
        check(ShadeCloseTouchReleasePolicy.shouldClearOnVisibilityChange(
                ShadeCloseTouchReleasePolicy.TARGET_CENTER, false, false, true),
                "center hidden with panel still visible must clear pass-through");
        check(ShadeCloseTouchReleasePolicy.shouldClearOnVisibilityChange(
                ShadeCloseTouchReleasePolicy.TARGET_PANEL, true, false, true),
                "panel hidden with center still visible must clear pass-through");
        check(ShadeCloseTouchReleasePolicy.shouldClearOnVisibilityChange(
                ShadeCloseTouchReleasePolicy.TARGET_CENTER, false, false, false),
                "target center hidden should clear pass-through");
        check(ShadeCloseTouchReleasePolicy.shouldClearOnVisibilityChange(
                ShadeCloseTouchReleasePolicy.TARGET_PANEL, true, false, false),
                "target panel hidden should clear pass-through");
        check(ShadeCloseTouchReleasePolicy.shouldClearOnVisibilityChange(
                ShadeCloseTouchReleasePolicy.TARGET_PANEL, false, true, false),
                "any panel becoming visible must clear pass-through");
        check(!ShadeCloseTouchReleasePolicy.shouldClearOnVisibilityChange(
                ShadeCloseTouchReleasePolicy.TARGET_PANEL, false, false, false),
                "unrelated center=false while panel is closing should keep pass-through");

        // apply() safety net: if the closing target is already gone while the sibling stays visible, clear immediately.
        check(ShadeCloseTouchReleasePolicy.shouldClearInApply(
                ShadeCloseTouchReleasePolicy.TARGET_CENTER, false, true, true, false),
                "apply must clear pass-through when center is gone and panel remains visible");
        check(ShadeCloseTouchReleasePolicy.shouldClearInApply(
                ShadeCloseTouchReleasePolicy.TARGET_PANEL, false, true, false, true),
                "apply must clear pass-through when panel is gone and center remains visible");
        check(ShadeCloseTouchReleasePolicy.shouldClearInApply(
                ShadeCloseTouchReleasePolicy.TARGET_PANEL, false, false, false, false),
                "apply must clear pass-through once window is collapsed");
        check(ShadeCloseTouchReleasePolicy.shouldClearInApply(
                ShadeCloseTouchReleasePolicy.TARGET_PANEL, true, true, true, false),
                "apply must clear pass-through when state becomes blocked");
        check(!ShadeCloseTouchReleasePolicy.shouldClearInApply(
                ShadeCloseTouchReleasePolicy.TARGET_PANEL, false, true, true, false),
                "apply should keep pass-through while solo closing panel is still animating out");
        check(!ShadeCloseTouchReleasePolicy.shouldClearInApply(
                ShadeCloseTouchReleasePolicy.TARGET_CENTER, false, true, false, true),
                "apply should keep pass-through while solo closing center is still animating out");

        System.out.println("PASS: " + checks + " shade close touch release policy checks");
    }
}
