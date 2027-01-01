package dev.rikumi.flymemod;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/**
 * Pure quota and pin-window placement decisions for {@link SmallWindowLimitHooks}.
 */
final class SmallWindowPolicy {
    record Box(int left, int top, int right, int bottom) {
        int width() { return right - left; }
        int height() { return bottom - top; }
    }

    private SmallWindowPolicy() {}

    static boolean floatingMode(int mode) {
        return mode == 11 || mode == 12 || mode == 1035 || mode == 268;
    }

    static boolean expandedMode(int mode) {
        return mode == 11 || mode == 1035;
    }

    static boolean isMoreAppsComponent(String packageName, String className, String launchedFrom) {
        if ("com.flyme.systemuitools".equals(packageName)) {
            return "com.flyme.systemuitools.windowmode.views.MoreAppWindow".equals(className)
                    || ("com.flyme.systemuitools".equals(launchedFrom)
                        && "com.flyme.systemuitools.windowmode.views.SlideLaunchAppSettings".equals(className));
        }
        return "com.stepos.systemuitools".equals(packageName)
                && ("com.stepos.systemuitools.windowmode.views.MoreAppWindow".equals(className)
                    || ("com.stepos.systemuitools".equals(launchedFrom)
                        && "com.stepos.systemuitools.windowmode.views.SlideLaunchAppSettings".equals(className)));
    }

    static boolean retain(List<Object> ordered, Object incoming, Object candidate, int limit,
                          ToIntFunction<Object> mode, Predicate<Object> home,
                          Predicate<Object> auxiliary) {
        if (candidate == incoming) return true;
        if (auxiliary.test(candidate)) return false;
        int rank = auxiliary.test(incoming) ? 0 : 1;
        for (Object task : ordered) {
            if (home.test(task)) break;
            if (task == incoming || !floatingMode(mode.applyAsInt(task)) || auxiliary.test(task)) continue;
            rank++;
            if (task == candidate) return rank <= limit;
        }
        return false;
    }

    static int nextPinTop(int previousBottom, int height, int top, int bottom, int gap) {
        int next = Math.max(top, previousBottom + gap);
        return (long) next + height <= bottom ? next : top;
    }

    static int[] choosePinPosition(Box nativeBounds, int rememberedX, int rememberedY, boolean hasRemembered,
                                   List<Box> occupied, Box safe, int gap) {
        int width = nativeBounds.width();
        int height = nativeBounds.height();
        int minX = safe.left();
        int maxX = Math.max(minX, safe.right() - width);
        int minY = safe.top();
        int maxY = Math.max(minY, safe.bottom() - height);
        int prefX = clamp(hasRemembered ? rememberedX : nativeBounds.left(), minX, maxX);
        int prefY = clamp(hasRemembered ? rememberedY : nativeBounds.top(), minY, maxY);
        if (!overlapsAny(prefX, prefY, width, height, occupied)) {
            return new int[]{prefX, prefY};
        }
        Integer sameSideY = findNearestFreeY(prefX, prefY, width, height, minY, maxY, gap, occupied);
        if (sameSideY != null) {
            return new int[]{prefX, sameSideY};
        }
        int oppositeX = (prefX - minX) <= (maxX - prefX) ? maxX : minX;
        if (oppositeX != prefX) {
            if (!overlapsAny(oppositeX, prefY, width, height, occupied)) {
                return new int[]{oppositeX, prefY};
            }
            Integer oppositeY = findNearestFreeY(oppositeX, prefY, width, height, minY, maxY, gap, occupied);
            if (oppositeY != null) {
                return new int[]{oppositeX, oppositeY};
            }
        }
        Box fallback = occupied.isEmpty() ? null : occupied.get(0);
        int fallbackY = fallback == null ? prefY : nextPinTop(fallback.bottom(), height, safe.top(), safe.bottom(), gap);
        return new int[]{prefX, clamp(fallbackY, minY, maxY)};
    }

    private static Integer findNearestFreeY(int x, int prefY, int width, int height,
                                            int minY, int maxY, int gap, List<Box> occupied) {
        List<Integer> candidates = new ArrayList<>();
        candidates.add(prefY);
        candidates.add(minY);
        candidates.add(maxY);
        for (Box rect : occupied) {
            if (x < rect.right() && x + width > rect.left()) {
                candidates.add(rect.bottom() + gap);
                candidates.add(rect.top() - gap - height);
            }
        }
        Integer best = null;
        int bestDist = Integer.MAX_VALUE;
        for (int candidate : candidates) {
            if (candidate < minY || candidate > maxY) continue;
            if (overlapsAny(x, candidate, width, height, occupied)) continue;
            int dist = Math.abs(candidate - prefY);
            if (dist < bestDist) {
                bestDist = dist;
                best = candidate;
            }
        }
        return best;
    }

    private static boolean overlapsAny(int x, int y, int width, int height, List<Box> occupied) {
        int right = x + width;
        int bottom = y + height;
        for (Box rect : occupied) {
            if (x < rect.right() && right > rect.left() && y < rect.bottom() && bottom > rect.top()) {
                return true;
            }
        }
        return false;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
