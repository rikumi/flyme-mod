package dev.rikumi.flymemod;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.util.LruCache;
import android.util.Xml;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.xmlpull.v1.XmlPullParser;

final class ColorOsIconPackCatalog {
    static final String CUSTOM_FILE_PACK = "flymemod-file-icon";
    private static final String CUSTOM_DIR = "flymemod_custom_icons";

    record Pack(String pkg, String name) {
        @Override public String toString() { return name; }
    }
    record Entry(String drawable, String name, List<String> components) {
        Entry(String drawable, String name) { this(drawable, name, List.of()); }
        boolean matches(String query) {
            return drawable.toLowerCase(Locale.ROOT).contains(query)
                    || name.toLowerCase(Locale.ROOT).contains(query);
        }
    }
    private final LruCache<String, Bitmap> images = new LruCache<>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount(); }
    };

    List<Pack> packs(Context ctx) throws Exception {
        PackageManager pm = ctx.getPackageManager();
        LinkedHashMap<String, Pack> found = new LinkedHashMap<>();

        for (String action : new String[]{"org.adw.launcher.THEMES", "com.gau.go.launcherex.theme",
                "com.novalauncher.THEME", "com.anddoes.launcher.THEME"}) {
            for (ResolveInfo info : pm.queryIntentActivities(new Intent(action), 0)) {
                if (info.activityInfo == null) continue;
                String pkg = info.activityInfo.packageName;
                found.putIfAbsent(pkg, new Pack(pkg,
                        info.activityInfo.applicationInfo.loadLabel(pm).toString()));
            }
        }
        ArrayList<Pack> result = new ArrayList<>(found.values());
        result.addAll(FlymeThemeIconCatalog.packs(ctx));
        result.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return result;
    }

    List<Entry> entries(Context ctx, String pkg) throws Exception {
        if (pkg.startsWith(FlymeThemeIconCatalog.PREFIX)) return FlymeThemeIconCatalog.entries(ctx, pkg);
        Resources resources = ctx.getPackageManager().getResourcesForApplication(pkg);
        LinkedHashMap<String, Entry> found = new LinkedHashMap<>();

        int array = resources.getIdentifier("theme_iconpack", "array", pkg);
        if (array == 0) array = resources.getIdentifier("icon_pack", "array", pkg);
        if (array != 0) for (String name : resources.getStringArray(array)) add(resources, pkg, found, name, null);
        readXml(resources, pkg, "appfilter", found);

        readXml(resources, pkg, "drawable", found);
        ArrayList<Entry> result = new ArrayList<>(found.values());
        result.sort((a, b) -> a.drawable.compareToIgnoreCase(b.drawable));
        return result;
    }

    private void readXml(Resources resources, String pkg, String file, LinkedHashMap<String, Entry> found)
            throws Exception {
        int xmlId = resources.getIdentifier(file, "xml", pkg);
        if (xmlId != 0) {
            try (XmlResourceParser parser = resources.getXml(xmlId)) { parse(parser, resources, pkg, found); }
        } else {
            InputStream stream;
            try { stream = resources.getAssets().open(file + ".xml"); }
            catch (java.io.FileNotFoundException missing) { return; }
            try (InputStream input = stream) {
                XmlPullParser parser = Xml.newPullParser();
                parser.setInput(input, "UTF-8");
                parse(parser, resources, pkg, found);
            }
        }
    }

    private void parse(XmlPullParser parser, Resources resources, String pkg, LinkedHashMap<String, Entry> found)
            throws Exception {
        for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
            if (event == XmlPullParser.START_TAG && "item".equalsIgnoreCase(parser.getName())) {
                String title = parser.getAttributeValue(null, "name");
                add(resources, pkg, found, parser.getAttributeValue(null, "drawable"), title,
                        parser.getAttributeValue(null, "component"));
            }
        }
    }

    private void add(Resources res, String pkg, LinkedHashMap<String, Entry> found, String name, String title) {
        add(res, pkg, found, name, title, null);
    }

    private void add(Resources res, String pkg, LinkedHashMap<String, Entry> found, String name, String title, String component) {
        if (name == null || name.isBlank()) return;
        name = resourceName(name);
        if (res.getIdentifier(name, "drawable", pkg) == 0 && res.getIdentifier(name, "mipmap", pkg) == 0) return;
        if (title != null && title.startsWith("@string/")) {
            int id = res.getIdentifier(title.substring(8), "string", pkg);
            title = id == 0 ? null : res.getString(id);
        }
        Entry previous = found.get(name);
        List<String> components = new ArrayList<>(previous == null ? List.of() : previous.components);
        String normalized = normalizeComponent(component);
        if (normalized != null && !components.contains(normalized)) components.add(normalized);
        found.put(name, new Entry(name, previous == null ? (title == null || title.isBlank() ? name : title)
                : previous.name, List.copyOf(components)));
    }

    private static String normalizeComponent(String component) {
        if (component == null || component.isBlank()) return null;
        component = component.trim();
        if (component.startsWith("ComponentInfo{") && component.endsWith("}")) {
            component = component.substring(14, component.length() - 1);
        }
        int slash = component.indexOf('/');
        if (slash < 0) return component;
        String pkg = component.substring(0, slash), activity = component.substring(slash + 1);
        if (activity.startsWith(".")) activity = pkg + activity;
        return pkg + "/" + activity;
    }

    static java.util.Set<String> matching(List<Entry> entries, String component) {
        String normalized = normalizeComponent(component);
        if (normalized == null) return java.util.Set.of();
        String pkg = normalized.split("/", 2)[0];
        java.util.LinkedHashSet<String> exact = new java.util.LinkedHashSet<>(), samePackage = new java.util.LinkedHashSet<>();
        String fallback = normalized.toLowerCase(Locale.ROOT).replace('.', '_').replace('/', '_');
        for (Entry entry : entries) {
            if (entry.components.contains(normalized) || entry.drawable.equals(fallback)) exact.add(entry.drawable);
            for (String mapped : entry.components) {
                if (mapped.equals(pkg) || mapped.startsWith(pkg + "/")) samePackage.add(entry.drawable);
            }
        }
        return exact.isEmpty() ? samePackage : exact;
    }

    static String resourceName(String name) {
        int slash = name.lastIndexOf('/');
        return slash < 0 ? name : name.substring(slash + 1);
    }

    Bitmap bitmap(Context ctx, String pkg, String name, int size) throws Exception {
        String key = pkg + ":" + name + ":" + size;
        if (CUSTOM_FILE_PACK.equals(pkg)) {
            File file = customFile(ctx, name);
            key += ":" + file.lastModified();
            Bitmap cached = images.get(key);
            if (cached != null) return cached;
            Bitmap decoded = BitmapFactory.decodeFile(file.getAbsolutePath());
            if (decoded == null) throw new java.io.FileNotFoundException(file.getName());
            Bitmap scaled = decoded.getWidth() == size && decoded.getHeight() == size
                    ? decoded : render(new BitmapDrawable(ctx.getResources(), decoded), size);
            images.put(key, scaled);
            return scaled;
        }
        if (pkg.startsWith(FlymeThemeIconCatalog.PREFIX)) {
            key += ":" + (ctx.getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    + ":" + FlymeThemeIconCatalog.source(pkg).lastModified();
        }
        Bitmap cached = images.get(key);
        if (cached != null) return cached;
        if (pkg.startsWith(FlymeThemeIconCatalog.PREFIX)) {
            Bitmap bitmap = render(FlymeThemeIconCatalog.drawable(ctx, pkg, name), size);
            images.put(key, bitmap);
            return bitmap;
        }
        Resources resources = ctx.getPackageManager().getResourcesForApplication(pkg);
        int id = resources.getIdentifier(name, "drawable", pkg);
        if (id == 0) id = resources.getIdentifier(name, "mipmap", pkg);
        if (id == 0) throw new Resources.NotFoundException(pkg + ":" + name);
        Drawable drawable = resources.getDrawable(id, null);
        Bitmap bitmap = render(drawable, size);
        images.put(key, bitmap);
        return bitmap;
    }

    Bitmap bitmap(Context ctx, String pkg, String name, int size, boolean mask) throws Exception {
        Bitmap base = bitmap(ctx, pkg, name, size);
        if (!mask) return base;
        FlymeCurrentIconMask.Style style = FlymeCurrentIconMask.style(ctx);
        String key = pkg + ":" + name + ":" + size + ":mask:" + style.signature()
                + ":" + ctx.getResources().getConfiguration().uiMode;
        if (pkg.startsWith(FlymeThemeIconCatalog.PREFIX)) key += ":" + FlymeThemeIconCatalog.source(pkg).lastModified();
        if (CUSTOM_FILE_PACK.equals(pkg)) key += ":" + customFile(ctx, name).lastModified();
        Bitmap cached = images.get(key);
        if (cached != null) return cached;
        Bitmap result = FlymeCurrentIconMask.apply(ctx, base, size, style);
        images.put(key, result);
        return result;
    }

    static Bitmap render(Drawable drawable, int size) {
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        int width = Math.max(1, drawable.getIntrinsicWidth()), height = Math.max(1, drawable.getIntrinsicHeight());
        float scale = Math.min((float) size / width, (float) size / height);
        int w = Math.round(width * scale), h = Math.round(height * scale);
        drawable.setBounds((size - w) / 2, (size - h) / 2, (size + w) / 2, (size + h) / 2);
        drawable.draw(new Canvas(bitmap));
        return bitmap;
    }

    static String saveCustomImage(Context ctx, Uri uri) throws Exception {
        Bitmap decoded = ImageDecoder.decodeBitmap(
                ImageDecoder.createSource(ctx.getContentResolver(), uri), (decoder, info, source) -> {
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    int width = info.getSize().getWidth(), height = info.getSize().getHeight();
                    float scale = Math.min(1f, 512f / Math.max(1, Math.max(width, height)));
                    decoder.setTargetSize(Math.max(1, Math.round(width * scale)),
                            Math.max(1, Math.round(height * scale)));
                });
        int size = Math.min(512, Math.max(256, Math.round(96f * ctx.getResources().getDisplayMetrics().density)));
        Bitmap square = render(new BitmapDrawable(ctx.getResources(), decoded), size);
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        if (!square.compress(Bitmap.CompressFormat.PNG, 100, encoded)) {
            throw new IllegalStateException("无法编码自定义图标");
        }
        byte[] bytes = encoded.toByteArray();
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder hex = new StringBuilder(24);
        for (int i = 0; i < 12; i++) hex.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xFF));
        String fileName = "icon_" + hex + ".png";
        File dir = new File(ctx.getFilesDir(), CUSTOM_DIR);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("无法创建自定义图标目录");
        File target = new File(dir, fileName);
        if (!target.isFile()) {
            File tmp = File.createTempFile("icon-", ".tmp", dir);
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(bytes);
                out.getFD().sync();
            } catch (Exception error) {
                tmp.delete();
                throw error;
            }
            if (!tmp.renameTo(target)) {
                tmp.delete();
                if (!target.isFile()) throw new IllegalStateException("无法保存自定义图标");
            }
        }
        return fileName;
    }

    private static File customFile(Context ctx, String name) {
        if (name == null || !name.matches("[A-Za-z0-9_.-]+") || name.contains("..")) {
            throw new IllegalArgumentException("Invalid custom icon file: " + name);
        }
        return new File(new File(ctx.getFilesDir(), CUSTOM_DIR), name);
    }
}
