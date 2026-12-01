package dev.rikumi.flymemod;

final class TickerNotificationPolicy {
    // AdvertTickerView.addNotification uses this Flyme flag for playback-bound lyrics.
    static final int FLAG_LYRIC_TICKER = 0x01000000;
    static boolean nativeLyrics(int flags) { return (flags & FLAG_LYRIC_TICKER) != 0; }
    static boolean force(int mode, int flags) { return mode == 1 && !nativeLyrics(flags); }
    static boolean block(int mode, int flags) { return mode == 2 && !nativeLyrics(flags); }
    static boolean suppressOngoingUpdate(boolean added, int flags) {
        return !nativeLyrics(flags) && !added && (flags & android.app.Notification.FLAG_ONGOING_EVENT) != 0;
    }
    private TickerNotificationPolicy() {}
}
