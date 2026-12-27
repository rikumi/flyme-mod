package dev.rikumi.flymemod;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Cleans the Java-side directory entry array returned by Flyme's
 * {@code MediaProvider.getFilesInDirectoryForFuse(String, int)}.
 *
 * <p>AOSP's native {@code MediaProviderWrapper::GetDirectoryEntries} always appends all lower-fs
 * {@code DT_DIR} subdirectories via {@code addDirectoryEntriesFromLowerFs(dirp, isDirectory, &res)}
 * whenever Java returns anything other than the single-element bypass sentinel {@code "/"} or the
 * deny sentinel {@code ""}. Flyme's legacy-storage branch adds every {@code file.isDirectory()}
 * entry into the Java array, causing every directory to appear twice in {@code readdir}.</p>
 */
final class MediaProviderDuplicateFilter {
    private static final String[] EMPTY = new String[0];

    static String[] filter(String[] entries, Predicate<String> isDirectory) {
        if (entries == null || entries.length == 0) return entries;
        if (entries.length == 1 && ("/".equals(entries[0]) || "".equals(entries[0]))) {
            return entries;
        }
        Set<String> seen = new LinkedHashSet<>(entries.length);
        List<String> filtered = new ArrayList<>(entries.length);
        boolean changed = false;
        for (String name : entries) {
            if (name == null || name.isEmpty() || ".".equals(name) || "..".equals(name)) {
                changed = true;
                continue;
            }
            if (isDirectory.test(name)) {
                changed = true;
                continue;
            }
            if (seen.add(name)) {
                filtered.add(name);
            } else {
                changed = true;
            }
        }
        if (!changed) return entries;
        if (filtered.isEmpty()) return EMPTY;
        if (filtered.size() == 1 && "/".equals(filtered.get(0))) return EMPTY;
        return filtered.toArray(new String[0]);
    }

    private MediaProviderDuplicateFilter() {}
}
