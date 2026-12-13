package dev.rikumi.flymemod;

import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Process;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;
import android.widget.Toast;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Bridge to Flyme's native Privacy Space ("隐私空间") application list and icon ordering.
 *
 * Flyme stores hidden/private applications in {@code Settings.Global#private_pkg_list} as a
 * comma-separated ordered list (primary user packages as bare names, cloned apps with {@code :1}
 * suffix). When the user has arranged icons on the launcher's privacy screen
 * ({@code screen = 100000000} in {@code favorites}), their grid coordinates also encode ordering.
 */
final class PrivacySpaceStore {
    static final String KEY_PRIVATE_PKG_LIST = "private_pkg_list";
    static final String KEY_PRIVATE_MODE = "mz_private_mode";
    static final String KEY_PRIVATE_MODE_RUNNING = "mz_private_mode_running";
    static final String KEY_PRIVACY_FP_ID = "mz_fp_id_secrets_mode";
    static final int PRIVATE_RUNNING_SCREEN_ID = 100000000;
    static final String MIGRATION_DIALOG_MESSAGE =
            "1.6 版本起，隐藏应用已与系统隐私空间合并，从模块或从桌面双指张开进入隐私空间无需输入密码或校验指纹。"
                    + "点击“确定”将会将旧版隐藏应用数据迁移到系统隐私空间。";

    static final Uri URI_PRIVATE_PKG_LIST = Settings.Global.getUriFor(KEY_PRIVATE_PKG_LIST);
    static final Uri URI_PRIVATE_MODE = Settings.Global.getUriFor(KEY_PRIVATE_MODE);
    static final Uri URI_PRIVATE_MODE_RUNNING = Settings.Global.getUriFor(KEY_PRIVATE_MODE_RUNNING);

    private static final String PACKAGE_PATTERN = "[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+";
    private static final String ACTION_CONFIRM_PASSWORD = "meizu.intent.action.CONFIRM_PASSWORD";
    private static final String ACTION_PRIVACY_MODE_SETTINGS = "flyme.intent.action.PRIVACY_MODE_SETTINGS";
    private static final String SETTINGS_PACKAGE = "com.android.settings";
    private static final String CONFIRM_PASSWORD_ACTIVITY =
            "com.meizu.settings.MzSettingsActivity$MzConfirmPasswordActivity";
    private static final String PRIVACY_SETTINGS_ACTIVITY =
            "com.meizu.settings.secretsmode.FlymeSecretModeDevicePasswordActivity";
    private static final int PASSWORD_FROM_PRIVACY_MODE = 4;

    private PrivacySpaceStore() {}

    static void openPrivacySpaceSettings(Context context) {
        if (context == null) return;
        Toast.makeText(context, "请先启用隐私空间", Toast.LENGTH_SHORT).show();
        Intent intent = new Intent(ACTION_PRIVACY_MODE_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        try {
            context.startActivity(intent);
        } catch (RuntimeException ignored) {
            try {
                Intent fallback = new Intent()
                        .setClassName(SETTINGS_PACKAGE, PRIVACY_SETTINGS_ACTIVITY)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                context.startActivity(fallback);
            } catch (RuntimeException ignoredAgain) {}
        }
    }

    /**
     * Builds the Flyme privacy credential verification intent for authorizing legacy hidden-apps
     * migration. Returns {@code null} when system privacy space is not enabled.
     */
    static Intent createConfirmAuthIntent(Context context) {
        if (context == null || !isPrivacyModeOn(context)) return null;
        String fpId = null;
        try {
            fpId = Settings.Secure.getString(context.getContentResolver(), KEY_PRIVACY_FP_ID);
        } catch (RuntimeException ignored) {}
        Intent intent = new Intent(ACTION_CONFIRM_PASSWORD);
        intent.setClassName(SETTINGS_PACKAGE, CONFIRM_PASSWORD_ACTIVITY);
        intent.putExtra("password_from", PASSWORD_FROM_PRIVACY_MODE);
        intent.putExtra("extra_key_fingerprint_support", !TextUtils.isEmpty(fpId));
        return intent;
    }

    static void unhideInPackageManagerIfNeeded(Context context, String pkg) {
        if (context == null || !isValidPackageName(pkg)) return;
        try {
            PackageManager pm = context.getPackageManager();
            UserHandle user = Process.myUserHandle();
            Method getHidden = PackageManager.class.getMethod(
                    "getApplicationHiddenSettingAsUser", String.class, UserHandle.class);
            if (Boolean.TRUE.equals(getHidden.invoke(pm, pkg, user))) {
                Method setHidden = PackageManager.class.getMethod(
                        "setApplicationHiddenSettingAsUser", String.class, boolean.class, UserHandle.class);
                setHidden.invoke(pm, pkg, false, user);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
    }

    static boolean isValidPackageName(String pkg) {
        return pkg != null && pkg.matches(PACKAGE_PATTERN);
    }

    static boolean isPrivacyModeOn(Context context) {
        if (context == null) return false;
        try {
            return Settings.Global.getInt(context.getContentResolver(), KEY_PRIVATE_MODE, 0) == 1;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    static boolean isPrivacyModeRunning(Context context) {
        if (context == null) return false;
        try {
            ContentResolver cr = context.getContentResolver();
            return Settings.Global.getInt(cr, KEY_PRIVATE_MODE, 0) == 1
                    && Settings.Global.getInt(cr, KEY_PRIVATE_MODE_RUNNING, 0) == 1;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    static List<String> readRawEntries(Context context) {
        if (context == null) return Collections.emptyList();
        try {
            String raw = Settings.Global.getString(context.getContentResolver(), KEY_PRIVATE_PKG_LIST);
            if (raw == null || raw.isEmpty()) return Collections.emptyList();
            LinkedHashSet<String> result = new LinkedHashSet<>();
            for (String token : raw.split(",")) {
                String trimmed = token.trim();
                if (!trimmed.isEmpty()) result.add(trimmed);
            }
            return new ArrayList<>(result);
        } catch (RuntimeException ignored) {
            return Collections.emptyList();
        }
    }

    static List<String> readPrimaryPackages(Context context) {
        List<String> raw = readRawEntries(context);
        if (raw.isEmpty()) return Collections.emptyList();
        List<String> primary = new ArrayList<>(raw.size());
        for (String entry : raw) {
            if (!entry.contains(":") && isValidPackageName(entry)) {
                primary.add(entry);
            }
        }
        return primary;
    }

    static Set<String> readPrimaryPackageSet(Context context) {
        List<String> list = readPrimaryPackages(context);
        if (list.isEmpty()) return Collections.emptySet();
        return Collections.unmodifiableSet(new HashSet<>(list));
    }

    /**
     * Reads primary-user privacy space applications in the authoritative {@code private_pkg_list}
     * order. Native {@code PrivacyModeUpdater} moves workspace items into {@code favorites} in raw
     * {@code _id} order when apps are added, so {@code private_pkg_list} is kept as the source of
     * truth while grid coordinates are synced out on migration and reorder.
     */
    static List<String> readOrderedPrimaryPackages(Context launcher, ClassLoader loader) {
        return readPrimaryPackages(launcher);
    }

    static void writePrimaryPackages(Context context, List<String> primaryOrder) {
        if (context == null) throw new IllegalStateException("Missing context");
        List<String> currentRaw = readRawEntries(context);
        LinkedHashSet<String> output = new LinkedHashSet<>();
        if (primaryOrder != null) {
            for (String pkg : primaryOrder) {
                if (isValidPackageName(pkg)) output.add(pkg);
            }
        }
        for (String entry : currentRaw) {
            if (entry.contains(":")) output.add(entry);
        }
        String joined = String.join(",", output);
        if (!Settings.Global.putString(context.getContentResolver(), KEY_PRIVATE_PKG_LIST, joined)) {
            throw new IllegalStateException("写入系统隐私空间失败");
        }
    }

    static List<String> addPackages(Context launcher, ClassLoader loader, Collection<String> packagesToAdd) {
        List<String> current = readOrderedPrimaryPackages(launcher, loader);
        LinkedHashSet<String> merged = new LinkedHashSet<>(current);
        if (packagesToAdd != null) {
            for (String pkg : packagesToAdd) {
                if (isValidPackageName(pkg)) merged.add(pkg);
            }
        }
        List<String> result = new ArrayList<>(merged);
        writePrimaryPackages(launcher, result);
        return result;
    }

    static List<String> removePackage(Context launcher, ClassLoader loader, String pkg) {
        if (!isValidPackageName(pkg)) throw new IllegalArgumentException("Invalid package name");
        List<String> current = new ArrayList<>(readOrderedPrimaryPackages(launcher, loader));
        current.remove(pkg);
        writePrimaryPackages(launcher, current);
        unhideInPackageManagerIfNeeded(launcher, pkg);
        return current;
    }

    static List<String> mergeLegacyIntoPrivacySpace(Context launcher, ClassLoader loader, List<String> legacyOrdered) {
        List<String> current = readPrimaryPackages(launcher);
        LinkedHashSet<String> merged = new LinkedHashSet<>();
        if (legacyOrdered != null) {
            for (String pkg : legacyOrdered) {
                if (isValidPackageName(pkg)) merged.add(pkg);
            }
        }
        merged.addAll(current);
        List<String> result = new ArrayList<>(merged);
        writePrimaryPackages(launcher, result);
        syncPrivacyScreenDbOrder(launcher, loader, result);
        return result;
    }

    static List<String> reorderPrimaryPackages(Context launcher, ClassLoader loader, List<String> requestedOrder) {
        List<String> current = readOrderedPrimaryPackages(launcher, loader);
        Set<String> currentSet = new HashSet<>(current);
        LinkedHashSet<String> reordered = new LinkedHashSet<>();
        if (requestedOrder != null) {
            for (String pkg : requestedOrder) {
                if (currentSet.contains(pkg)) reordered.add(pkg);
            }
        }
        reordered.addAll(current);
        List<String> result = new ArrayList<>(reordered);
        writePrimaryPackages(launcher, result);
        syncPrivacyScreenDbOrder(launcher, loader, result);
        return result;
    }

    private static void syncPrivacyScreenDbOrder(Context launcher, ClassLoader loader, List<String> orderedPackages) {
        if (launcher == null || loader == null || orderedPackages.isEmpty()) return;
        Cursor cursor = null;
        try {
            Object controller = getFlymeDbController(launcher, loader);
            if (controller == null) return;
            Method query = controller.getClass().getMethod("query",
                    String.class, String[].class, String.class, String[].class, String.class);
            String[] columns = {"_id", "intent", "container", "cellX", "cellY", "itemType", "cloneId"};
            cursor = (Cursor) query.invoke(controller, "favorites", columns,
                    "screen = ?", new String[]{String.valueOf(PRIVATE_RUNNING_SCREEN_ID)}, null);
            if (cursor == null) return;

            int idCol = cursor.getColumnIndex("_id");
            int intentCol = cursor.getColumnIndex("intent");
            int containerCol = cursor.getColumnIndex("container");
            int itemTypeCol = cursor.getColumnIndex("itemType");
            int cloneIdCol = cursor.getColumnIndex("cloneId");
            if (idCol < 0 || intentCol < 0 || containerCol < 0 || itemTypeCol < 0) return;

            Map<String, Integer> topLevelIdsByPkg = new HashMap<>();
            boolean hasFolders = false;
            while (cursor.moveToNext()) {
                int itemType = cursor.getInt(itemTypeCol);
                int container = cursor.getInt(containerCol);
                if (itemType == 2 && container == -100) {
                    hasFolders = true;
                    continue;
                }
                if (itemType != 0 || container != -100) continue;
                int cloneId = cloneIdCol >= 0 ? cursor.getInt(cloneIdCol) : 0;
                if (cloneId != 0) continue;
                String pkg = parsePackageFromIntentUri(cursor.getString(intentCol));
                if (pkg != null) topLevelIdsByPkg.putIfAbsent(pkg, cursor.getInt(idCol));
            }
            cursor.close();
            cursor = null;

            // Only rearrange grid coordinates when the privacy screen actually holds flat top-level items.
            if (topLevelIdsByPkg.isEmpty() || hasFolders) return;

            int numColumns = readNumColumns(launcher, loader);
            Method update = controller.getClass().getMethod("update",
                    String.class, ContentValues.class, String.class, String[].class);
            int slot = 0;
            for (String pkg : orderedPackages) {
                Integer id = topLevelIdsByPkg.get(pkg);
                if (id == null) continue;
                ContentValues values = new ContentValues(2);
                values.put("cellX", slot % numColumns);
                values.put("cellY", slot / numColumns);
                update.invoke(controller, "favorites", values, "_id = ?", new String[]{String.valueOf(id)});
                slot++;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // private_pkg_list is already updated; DB sync is best-effort for users with an active privacy screen.
        } finally {
            if (cursor != null) {
                try { cursor.close(); } catch (RuntimeException ignored) {}
            }
        }
    }

    private static Object getFlymeDbController(Context launcher, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> cls = loader.loadClass("com.meizu.flyme.launcher.model.FlymeModelDbController");
        Method get = cls.getMethod("get", Context.class);
        return get.invoke(null, launcher);
    }

    private static int readNumColumns(Context launcher, ClassLoader loader) {
        try {
            Class<?> appStateCls = loader.loadClass("com.android.launcher3.LauncherAppState");
            Object appState = appStateCls.getMethod("getInstance", Context.class).invoke(null, launcher);
            Object idp = appState.getClass().getMethod("getInvariantDeviceProfile").invoke(appState);
            Field cols = idp.getClass().getField("numColumns");
            int val = cols.getInt(idp);
            if (val > 0) return val;
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
        return 4;
    }

    private static String parsePackageFromIntentUri(String uri) {
        if (uri == null || uri.isEmpty()) return null;
        try {
            Intent intent = Intent.parseUri(uri, 0);
            ComponentName cn = intent.getComponent();
            if (cn != null && isValidPackageName(cn.getPackageName())) {
                return cn.getPackageName();
            }
            String pkg = intent.getPackage();
            return isValidPackageName(pkg) ? pkg : null;
        } catch (Exception ignored) {
            return null;
        }
    }
}
