package dev.rikumi.flymemod;

final class IconContourDrawScope implements AutoCloseable {
    private static final ThreadLocal<int[]> depth = new ThreadLocal<>();
    private static final IconContourDrawScope TOKEN = new IconContourDrawScope();

    private IconContourDrawScope() {}

    static IconContourDrawScope enter() {
        int[] count = depth.get();
        if (count == null) {
            depth.set(new int[]{1});
        } else {
            count[0]++;
        }
        return TOKEN;
    }

    static boolean isRaw() {
        int[] count = depth.get();
        return count != null && count[0] > 0;
    }

    @Override public void close() {
        int[] count = depth.get();
        if (count == null) return;
        if (--count[0] <= 0) depth.remove();
    }
}
