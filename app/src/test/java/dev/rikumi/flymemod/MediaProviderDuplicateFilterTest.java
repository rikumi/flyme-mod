package dev.rikumi.flymemod;

import java.util.Arrays;
import java.util.Set;

public final class MediaProviderDuplicateFilterTest {
    private static int checks;

    private static void check(boolean value) {
        checks++;
        if (!value) throw new AssertionError("check " + checks);
    }

    public static void main(String[] args) {
        // Null and empty arrays pass through untouched.
        check(MediaProviderDuplicateFilter.filter(null, name -> false) == null);
        String[] empty = new String[0];
        check(MediaProviderDuplicateFilter.filter(empty, name -> false) == empty);

        // AOSP native bypass ("/") and deny ("") sentinels must never be altered.
        String[] bypass = new String[]{"/"};
        check(MediaProviderDuplicateFilter.filter(bypass, name -> true) == bypass);
        String[] deny = new String[]{""};
        check(MediaProviderDuplicateFilter.filter(deny, name -> true) == deny);

        // Directory-only root listing (like /storage/emulated/0) collapses to empty so native
        // addDirectoryEntriesFromLowerFs(dirp, isDirectory, &res) adds each directory once.
        Set<String> rootDirs = Set.of("Android", "DCIM", "Download", "Pictures");
        String[] rootFiltered = MediaProviderDuplicateFilter.filter(
                new String[]{"Android", "DCIM", "Download", "Pictures"}, rootDirs::contains);
        check(rootFiltered.length == 0);

        // Mixed directory and file listing (like /storage/emulated/0/Download) strips directories
        // and preserves regular file order.
        Set<String> downloadDirs = Set.of("Bluetooth", "QQ", "WeiXin");
        String[] mixed = new String[]{"Bluetooth", "app.apk", "QQ", "archive.zip", "WeiXin"};
        String[] mixedFiltered = MediaProviderDuplicateFilter.filter(mixed, downloadDirs::contains);
        check(Arrays.equals(mixedFiltered, new String[]{"app.apk", "archive.zip"}));

        // File-only listing with no duplicates returns the original array reference without copying.
        String[] filesOnly = new String[]{"a.png", "b.png"};
        check(MediaProviderDuplicateFilter.filter(filesOnly, name -> false) == filesOnly);

        // Duplicate file names and invalid entries are deduplicated/removed cleanly.
        String[] noisy = new String[]{null, "", ".", "..", "dup.txt", "keep.txt", "dup.txt"};
        String[] cleaned = MediaProviderDuplicateFilter.filter(noisy, name -> false);
        check(Arrays.equals(cleaned, new String[]{"dup.txt", "keep.txt"}));

        // Filtering must never synthesize the native bypass sentinel "/".
        String[] weird = new String[]{"dir", "/"};
        String[] weirdFiltered = MediaProviderDuplicateFilter.filter(weird, "dir"::equals);
        check(weirdFiltered.length == 0);

        System.out.println("PASS: " + checks + " MediaProvider duplicate filter checks");
    }
}
