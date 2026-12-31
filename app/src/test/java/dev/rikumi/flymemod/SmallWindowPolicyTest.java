package dev.rikumi.flymemod;

import java.util.ArrayList;
import java.util.List;

public final class SmallWindowPolicyTest {
    private record Task(String name, int mode, boolean home, boolean moreApps) {}

    private static int checks;

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError("check " + checks + ": " + message);
    }

    public static void main(String[] args) {
        testMoreAppsQuotaExclusion();
        testPerTaskPinPlacementMemory();
        testPinOverlapAvoidance();
        testMoreAppsComponentMatching();
        System.out.println("PASS: " + checks + " small-window quota, placement and helper checks");
    }

    private static void testMoreAppsQuotaExclusion() {
        Task video = new Task("douyin", 12, false, false);
        Task moreApps = new Task("moreApps", 11, false, true);
        Task gallery = new Task("gallery", 11, false, false);
        Task other = new Task("chat", 12, false, false);
        Task home = new Task("home", 1, true, false);

        // Issue #10-4: limit=2 with 1 pinned video + MoreAppWindow + newly selected Gallery.
        // MoreAppWindow must not consume a quota slot and must not push the video pin out.
        List<Object> ordered = List.of(gallery, moreApps, video, home);
        check(SmallWindowPolicy.retain(ordered, gallery, video, 2,
                t -> ((Task) t).mode(), t -> ((Task) t).home(), t -> ((Task) t).moreApps()),
                "video pin must be retained when launching from MoreAppWindow with limit=2");
        check(!SmallWindowPolicy.retain(ordered, gallery, moreApps, 2,
                t -> ((Task) t).mode(), t -> ((Task) t).home(), t -> ((Task) t).moreApps()),
                "MoreAppWindow itself must not be retained when a real app is launched");
        check(SmallWindowPolicy.retain(ordered, gallery, gallery, 2,
                t -> ((Task) t).mode(), t -> ((Task) t).home(), t -> ((Task) t).moreApps()),
                "incoming app is always retained");

        // Opening MoreAppWindow when already at limit=2 must not evict existing user windows.
        List<Object> openingMore = List.of(moreApps, video, other, home);
        check(SmallWindowPolicy.retain(openingMore, moreApps, video, 2,
                t -> ((Task) t).mode(), t -> ((Task) t).home(), t -> ((Task) t).moreApps()),
                "first existing window stays when opening MoreAppWindow");
        check(SmallWindowPolicy.retain(openingMore, moreApps, other, 2,
                t -> ((Task) t).mode(), t -> ((Task) t).home(), t -> ((Task) t).moreApps()),
                "second existing window stays when opening MoreAppWindow at limit=2");

        // Once a 3rd real app is selected at limit=2, only the oldest real window is evicted.
        List<Object> threeReal = List.of(gallery, moreApps, video, other, home);
        check(SmallWindowPolicy.retain(threeReal, gallery, video, 2,
                t -> ((Task) t).mode(), t -> ((Task) t).home(), t -> ((Task) t).moreApps()),
                "newer real window stays at limit=2");
        check(!SmallWindowPolicy.retain(threeReal, gallery, other, 2,
                t -> ((Task) t).mode(), t -> ((Task) t).home(), t -> ((Task) t).moreApps()),
                "oldest real window is evicted when 3rd real app opens at limit=2");
    }

    private static void testPerTaskPinPlacementMemory() {
        SmallWindowPolicy.Box safe = new SmallWindowPolicy.Box(24, 120, 1056, 2200);
        SmallWindowPolicy.Box nativeBounds = new SmallWindowPolicy.Box(756, 600, 1056, 1000); // 300x400 on right
        SmallWindowPolicy.Box rightPin = new SmallWindowPolicy.Box(756, 600, 1056, 1000);

        // Issue #10-3: App A was remembered on the left (24, 600) while App B is on the right (756, 600).
        // Even if Flyme's global native default returns right (756, 600), App A must return to its left spot.
        int[] posA = SmallWindowPolicy.choosePinPosition(
                nativeBounds, 24, 600, true, List.of(rightPin), safe, 24);
        check(posA[0] == 24 && posA[1] == 600, "remembered left pin should return to (24, 600), got " + posA[0] + "," + posA[1]);

        // After dragging App A to top-right (756, 150) while App B is on left (24, 600), A restores to top-right.
        SmallWindowPolicy.Box leftPin = new SmallWindowPolicy.Box(24, 600, 324, 1000);
        int[] posADragged = SmallWindowPolicy.choosePinPosition(
                new SmallWindowPolicy.Box(24, 600, 324, 1000), 756, 150, true, List.of(leftPin), safe, 24);
        check(posADragged[0] == 756 && posADragged[1] == 150,
                "dragged top-right pin should restore to (756, 150)");
    }

    private static void testPinOverlapAvoidance() {
        SmallWindowPolicy.Box safe = new SmallWindowPolicy.Box(24, 120, 1056, 2200);
        SmallWindowPolicy.Box nativeBounds = new SmallWindowPolicy.Box(24, 600, 324, 1000); // 300x400
        SmallWindowPolicy.Box occupiedSameSpot = new SmallWindowPolicy.Box(24, 600, 324, 1000);

        // Brand-new pin colliding with an existing pin at the same spot moves to nearest non-overlapping slot on same side.
        int[] placed = SmallWindowPolicy.choosePinPosition(
                nativeBounds, 0, 0, false, List.of(occupiedSameSpot), safe, 24);
        check(placed[0] == 24, "should remain on same side when column has room");
        check(placed[1] == 1024 || placed[1] == 176,
                "should pick nearest non-overlapping vertical slot, got y=" + placed[1]);

        // If the entire left column is full, fall back to the opposite edge without overlapping.
        List<SmallWindowPolicy.Box> fullLeft = new ArrayList<>();
        for (int y = 120; y < 2200; y += 410) {
            fullLeft.add(new SmallWindowPolicy.Box(24, y, 324, y + 400));
        }
        int[] opposite = SmallWindowPolicy.choosePinPosition(
                nativeBounds, 24, 600, true, fullLeft, safe, 24);
        check(opposite[0] == 1056 - 300 && opposite[1] == 600,
                "when same side is full, should move to opposite edge at preferred y");
    }

    private static void testMoreAppsComponentMatching() {
        String pkg = "com.flyme.systemuitools", prefix = pkg + ".windowmode.views.";
        check(SmallWindowPolicy.isMoreAppsComponent(pkg, prefix + "MoreAppWindow", pkg), "MoreAppWindow matches");
        check(SmallWindowPolicy.isMoreAppsComponent(pkg, prefix + "SlideLaunchAppSettings", pkg), "SlideLaunchAppSettings matches");
        check(!SmallWindowPolicy.isMoreAppsComponent(pkg, prefix + "SlideLaunchAppSettings", "other"), "wrong launcher rejected");
        check(!SmallWindowPolicy.isMoreAppsComponent("other", prefix + "MoreAppWindow", pkg), "wrong package rejected");
        check(SmallWindowPolicy.nextPinTop(500, 300, 100, 1200, 24) == 524, "nextPinTop below");
        check(SmallWindowPolicy.nextPinTop(1000, 300, 100, 1200, 24) == 100, "nextPinTop wraps");
    }
}
