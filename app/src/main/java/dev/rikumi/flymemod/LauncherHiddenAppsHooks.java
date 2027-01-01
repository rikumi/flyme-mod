package dev.rikumi.flymemod;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class LauncherHiddenAppsHooks {
    private static final String POPUP = "com.android.launcher3.popup.PopupContainerWithArrow";
    private static final String CONTAINER = "com.meizu.flyme.view.SystemShortcutContainer";
    private static final String PINCH = "com.meizu.flyme.launcher.touch.WorkspacePinchController";
    private static final String FOLDER = "com.android.launcher3.folder.Folder";
    private static final String FLYME_FOLDER = "com.meizu.flyme.launcher.folder.FlymeFolder";
    private static final String DRAG_CONTROLLER = "com.android.launcher3.dragndrop.DragController";
    private static final String FOLDER_INFO = "com.android.launcher3.model.data.FolderInfo";
    private final Consumer<Context> settings;
    private final BooleanSupplier menuEnabled, spreadEnabled;
    private final BiConsumer<String, Throwable> log;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadLocal<View> menuIcon = new ThreadLocal<>();
    private final ThreadLocal<Boolean> menuUnhide = new ThreadLocal<>();
    private final Set<Object> opened = Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<Activity, Boolean> pendingOpen = new WeakHashMap<>();
    private volatile WeakReference<Context> activeLauncherRef;

    LauncherHiddenAppsHooks(Consumer<Context> settings, BooleanSupplier menuEnabled,
            BooleanSupplier spreadEnabled, BiConsumer<String, Throwable> log) {
        this.settings = settings; this.menuEnabled = menuEnabled; this.spreadEnabled = spreadEnabled; this.log = log;
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize)
            throws ReflectiveOperationException {
        LauncherHiddenAppsFolder hiddenFolder = new LauncherHiddenAppsFolder(loader, log);

        Class<?> launcher = loader.loadClass("com.android.launcher3.Launcher");
        Class<?> flymeLauncher = loader.loadClass("com.meizu.flyme.launcher.MzLauncher");
        installer.hook(launcher.getName(), "onNewIntent", chain -> {
            Object result = chain.proceed();
            Activity activity = (Activity) chain.getThisObject();
            Intent intent = (Intent) chain.getArg(0);
            if (flymeLauncher.isInstance(activity) && consumeOpenHiddenRequest(intent)) {
                boolean migrateLegacy = consumeMigrateHiddenRequest(intent);
                pendingOpen.put(activity, migrateLegacy);
                activity.getWindow().getDecorView().post(() -> {
                    Boolean migrate = pendingOpen.remove(activity);
                    if (migrate != null && !activity.isFinishing() && !activity.isDestroyed()) {
                        hiddenFolder.open(activity, migrate);
                    }
                });
            }
            return result;
        }, Intent.class);
        installer.hook(launcher.getName(), "onResume", chain -> {
            Object result = chain.proceed();
            Activity activity = (Activity) chain.getThisObject();
            if (flymeLauncher.isInstance(activity)) {
                activeLauncherRef = new WeakReference<>(activity);
                boolean fromIntent = consumeOpenHiddenRequest(activity.getIntent());
                boolean migrateIntent = fromIntent && consumeMigrateHiddenRequest(activity.getIntent());
                if (fromIntent) {
                    pendingOpen.put(activity, migrateIntent);
                }
                if (pendingOpen.containsKey(activity)) {
                    main.post(() -> {
                        Boolean migrate = pendingOpen.remove(activity);
                        if (migrate != null && !activity.isFinishing() && !activity.isDestroyed()) {
                            hiddenFolder.open(activity, migrate);
                        }
                    });
                }
            }
            return result;
        });
        installer.hook(launcher.getName(), "onActivityResult", chain -> {
            Activity activity = (Activity) chain.getThisObject();
            int requestCode = (Integer) chain.getArg(0);
            int resultCode = (Integer) chain.getArg(1);
            if (flymeLauncher.isInstance(activity)
                    && hiddenFolder.handleAuthActivityResult(activity, requestCode, resultCode)) {
                return null;
            }
            return chain.proceed();
        }, int.class, int.class, Intent.class);
        deoptimize.accept(launcher.getDeclaredMethod("onActivityResult", int.class, int.class, Intent.class));
        installer.hook(launcher.getName(), "onStop", chain -> {
            Activity activity = (Activity) chain.getThisObject();
            if (flymeLauncher.isInstance(activity)) {
                hiddenFolder.closeIfOpen(activity, false);
            }
            return chain.proceed();
        });

        Class<?> item = loader.loadClass("com.android.launcher3.model.data.ItemInfo");
        installer.hook(launcher.getName(), "startActivitySafely", chain -> {
            Activity activity = (Activity) chain.getThisObject();
            Intent intent = (Intent) chain.getArg(1);
            Object itemInfo = chain.getArg(2);
            if (flymeLauncher.isInstance(activity) && hiddenFolder.isHiddenFolderItem(itemInfo) && intent != null) {
                ComponentName target = intent.getComponent();
                String pkg = target != null ? target.getPackageName() : intent.getPackage();
                if (pkg != null) {
                    PrivacySpaceStore.unhideInPackageManagerIfNeeded(activity, pkg);
                }
            }
            return chain.proceed();
        }, View.class, Intent.class, item);
        deoptimize.accept(launcher.getDeclaredMethod("startActivitySafely", View.class, Intent.class, item));
        installAppDetailsUnhideHooks(loader, installer, deoptimize, flymeLauncher, item, hiddenFolder);
        Class<?> itemArray = Array.newInstance(item, 0).getClass();
        Class<?> dragObjectClass = loader.loadClass("com.android.launcher3.DropTarget$DragObject");
        Class<?> dragOptionsClass = loader.loadClass("com.android.launcher3.dragndrop.DragOptions");
        Class<?> modelWriterClass = loader.loadClass("com.android.launcher3.model.ModelWriter");
        Class<?> folderClass = loader.loadClass(FOLDER);
        Class<?> folderInfoClass = loader.loadClass(FOLDER_INFO);
        Class<?> dragControllerClass = loader.loadClass(DRAG_CONTROLLER);
        Field folderInfoOptions = field(folderInfoClass, "options");
        Field dcDragObject = field(dragControllerClass, "mDragObject");
        Field dcActivity = field(dragControllerClass, "mActivity");
        Field dcCoordsTemp = field(dragControllerClass, "mCoordinatesTemp");
        Field dragObjSource = field(dragObjectClass, "dragSource");
        Field dragObjInfo = field(dragObjectClass, "dragInfo");
        Field dragObjX = field(dragObjectClass, "x");
        Field dragObjY = field(dragObjectClass, "y");
        Class<?> activityContextClass = loader.loadClass("com.android.launcher3.views.ActivityContext");
        Method getDragLayer = activityContextClass.getMethod("getDragLayer");
        Method mapCoord = loader.loadClass("com.android.launcher3.views.BaseDragLayer")
                .getMethod("mapCoordInSelfToDescendant", View.class, int[].class);

        // Guard virtual hidden-apps folder lifecycle & drag-reorder so it never writes Launcher DB,
        // never drops hidden apps onto Workspace, and never dereferences a null mFolderIcon.
        installer.hook(FLYME_FOLDER, "handleClose", chain -> {
            if (!hiddenFolder.isHiddenFolder(chain.getThisObject())) return chain.proceed();
            hiddenFolder.handleClose((ViewGroup) chain.getThisObject(), (Boolean) chain.getArg(0));
            return null;
        }, boolean.class);
        installer.hook(FLYME_FOLDER, "changEditMode", chain ->
                hiddenFolder.isHiddenFolder(chain.getThisObject()) ? null : chain.proceed());
        installer.hook(FLYME_FOLDER, "onBackKey", chain ->
                hiddenFolder.isHiddenFolder(chain.getThisObject()) ? false : chain.proceed());
        installer.hook(FLYME_FOLDER, "removeFolderIcon", chain ->
                hiddenFolder.isHiddenFolder(chain.getThisObject()) ? null : chain.proceed());
        installer.hook(FOLDER, "startEditingFolderName", chain ->
                hiddenFolder.isHiddenFolder(chain.getThisObject()) ? null : chain.proceed());
        installer.hook(FOLDER, "onFocusChange", chain ->
                hiddenFolder.isHiddenFolder(chain.getThisObject()) ? null : chain.proceed(), View.class, boolean.class);
        installer.hook(FOLDER, "replaceFolderWithFinalItem", chain ->
                hiddenFolder.isHiddenFolder(chain.getThisObject()) ? null : chain.proceed());
        try {
            folderClass.getDeclaredMethod("replaceFolderWithFinalItem", boolean.class);
            installer.hook(FOLDER, "replaceFolderWithFinalItem", chain ->
                    hiddenFolder.isHiddenFolder(chain.getThisObject()) ? null : chain.proceed(), boolean.class);
        } catch (NoSuchMethodException ignored) {
        }
        try {
            Method replaceVendor = StepOsCompat.declaredMethod(folderClass,
                    "replaceFolderWithFinalItemMz", "replaceFolderWithFinalItemStepOS");
            installer.hook(FOLDER, replaceVendor.getName(), chain ->
                    hiddenFolder.isHiddenFolder(chain.getThisObject()) ? null : chain.proceed());
        } catch (NoSuchMethodException ignored) {
        }
        installer.hook(FOLDER, "completeDragExit", chain ->
                hiddenFolder.isHiddenFolder(chain.getThisObject()) ? null : chain.proceed());
        installer.hook(FLYME_FOLDER, "completeDragExit", chain ->
                hiddenFolder.isHiddenFolder(chain.getThisObject()) ? null : chain.proceed());
        installer.hook(FOLDER, "onDragExit", chain -> {
            if (!hiddenFolder.isHiddenFolder(chain.getThisObject())) return chain.proceed();
            // Cancel reorder/scroll alarms without arming mOnExitAlarm to close the hidden folder.
            hiddenFolder.handleDragExit((ViewGroup) chain.getThisObject());
            return null;
        }, dragObjectClass);
        installer.hook(FLYME_FOLDER, "addFolderContent", chain -> {
            if (!hiddenFolder.isHiddenFolder(chain.getThisObject())) return chain.proceed();
            hiddenFolder.handleAddFolderContent((ViewGroup) chain.getThisObject(), chain.getArg(0), (Integer) chain.getArg(1));
            return null;
        }, item, int.class, boolean.class);
        installer.hook(FOLDER, "addFolderContent", chain -> {
            if (!hiddenFolder.isHiddenFolder(chain.getThisObject())) return chain.proceed();
            hiddenFolder.handleAddFolderContent((ViewGroup) chain.getThisObject(), chain.getArg(0), (Integer) chain.getArg(1));
            return null;
        }, item, int.class, boolean.class);
        installer.hook(FLYME_FOLDER, "removeFolderContent", chain -> {
            if (!hiddenFolder.isHiddenFolder(chain.getThisObject())) return chain.proceed();
            hiddenFolder.handleRemoveFolderContent((ViewGroup) chain.getThisObject(), (Object[]) chain.getArg(1));
            return null;
        }, boolean.class, itemArray);
        installer.hook(FOLDER, "removeFolderContent", chain -> {
            if (!hiddenFolder.isHiddenFolder(chain.getThisObject())) return chain.proceed();
            hiddenFolder.handleRemoveFolderContent((ViewGroup) chain.getThisObject(), (Object[]) chain.getArg(1));
            return null;
        }, boolean.class, itemArray);
        installer.hook(FLYME_FOLDER, "onDropCompleteForIcon", chain -> {
            if (!hiddenFolder.isHiddenFolder(chain.getThisObject())) return chain.proceed();
            hiddenFolder.handleDropCompleteForIcon((ViewGroup) chain.getThisObject(), chain.getArg(0));
            return null;
        }, dragObjectClass);
        installer.hook(FOLDER, "onDropCompleteForIcon", chain -> {
            if (!hiddenFolder.isHiddenFolder(chain.getThisObject())) return chain.proceed();
            hiddenFolder.handleDropCompleteForIcon((ViewGroup) chain.getThisObject(), chain.getArg(0));
            return null;
        }, dragObjectClass);
        installer.hook(FOLDER_INFO, "setOption", chain -> {
            Object info = chain.getThisObject();
            if (!hiddenFolder.isHiddenFolderInfo(info)) return chain.proceed();
            int option = (Integer) chain.getArg(0);
            boolean enabled = (Boolean) chain.getArg(1);
            int current = folderInfoOptions.getInt(info);
            folderInfoOptions.setInt(info, enabled ? (current | option) : (current & ~option));
            return null;
        }, int.class, boolean.class, modelWriterClass);
        installer.hook(FOLDER, "updateItemLocationsInDatabaseBatch", chain -> {
            if (!hiddenFolder.isHiddenFolder(chain.getThisObject())) return chain.proceed();
            if (!Boolean.TRUE.equals(chain.getArg(0))) {
                hiddenFolder.persistOrder((ViewGroup) chain.getThisObject());
            }
            return null;
        }, boolean.class);
        Method updateBatchVendor = StepOsCompat.declaredMethod(folderClass,
                "updateItemLocationsInDatabaseBatchMz", "updateItemLocationsInDatabaseBatchStepOS", boolean.class);
        installer.hook(FOLDER, updateBatchVendor.getName(), chain -> {
            if (!hiddenFolder.isHiddenFolder(chain.getThisObject())) return chain.proceed();
            if (!Boolean.TRUE.equals(chain.getArg(0))) {
                hiddenFolder.persistOrder((ViewGroup) chain.getThisObject());
            }
            return null;
        }, boolean.class);
        installer.hook(DRAG_CONTROLLER, "findDropTarget", chain -> {
            Object controller = chain.getThisObject();
            Object dragObj = dcDragObject.get(controller);
            if (dragObj != null) {
                Object dragSource = dragObjSource.get(dragObj);
                Object dragInfo = dragObjInfo.get(dragObj);
                if (hiddenFolder.isHiddenFolder(dragSource) || hiddenFolder.isHiddenFolderItem(dragInfo)) {
                    Object activity = dcActivity.get(controller);
                    ViewGroup target = hiddenFolder.resolveAttachedHiddenFolder(dragSource, activity);
                    if (target != null && activity != null) {
                        int[] coords = (int[]) dcCoordsTemp.get(controller);
                        coords[0] = (Integer) chain.getArg(0);
                        coords[1] = (Integer) chain.getArg(1);
                        Object dragLayer = getDragLayer.invoke(activity);
                        mapCoord.invoke(dragLayer, target, coords);
                        dragObjX.setInt(dragObj, coords[0]);
                        dragObjY.setInt(dragObj, coords[1]);
                        return target;
                    }
                }
            }
            return chain.proceed();
        }, int.class, int.class);
        deoptimize.accept(folderClass.getDeclaredMethod("onDrop", dragObjectClass, dragOptionsClass));
        deoptimize.accept(folderClass.getDeclaredMethod("onDropCompleted", View.class, dragObjectClass, boolean.class));
        deoptimize.accept(updateBatchVendor);
        deoptimize.accept(dragControllerClass.getDeclaredMethod("checkTouchMove", int.class, int.class));
        deoptimize.accept(dragControllerClass.getDeclaredMethod("onDriverDragEnd", float.class, float.class));

        Class<?> bubble = loader.loadClass("com.android.launcher3.BubbleTextView");
        Method component = item.getMethod("getTargetComponent");
        Field itemType = item.getField("itemType"), user = item.getField("user");
        Method getLauncher = launcher.getMethod("getLauncher", Context.class);
        Method closeAll = loader.loadClass("com.android.launcher3.AbstractFloatingView")
                .getMethod("closeAllOpenViews", activityContextClass);
        Method getOpenPopup = loader.loadClass(POPUP).getMethod("getOpen", Context.class);
        Method populate = StepOsCompat.declaredMethod(loader.loadClass(POPUP),
                "populateAndShowRowsFlyme", "populateAndShowRowsStepOS", launcher, bubble, int.class);
        Class<?> containerClass = loader.loadClass(CONTAINER);
        Method shortcuts = containerClass.getDeclaredMethod("setShortcuts", LayoutInflater.class, List.class, boolean.class);
        Method inflateShortcuts = containerClass.getDeclaredMethod("inflate", LayoutInflater.class, int.class, List.class, boolean.class);

        installer.hook(POPUP, populate.getName(), chain -> {
            View icon = (View) chain.getArg(1);
            settings.accept(icon.getContext());
            Object info = icon.getTag();
            boolean inHidden = hiddenFolder.isHiddenFolderItem(info);
            boolean eligible = info != null && item.isInstance(info) && itemType.getInt(info) == 0
                    && component.invoke(info) != null && android.os.Process.myUserHandle().equals(user.get(info));
            if (!eligible || (!inHidden && !menuEnabled.getAsBoolean())) return chain.proceed();
            View previousIcon = menuIcon.get();
            Boolean previousUnhide = menuUnhide.get();
            menuIcon.set(icon);
            menuUnhide.set(inHidden);
            try { return chain.proceed(); }
            finally {
                if (previousIcon == null) menuIcon.remove(); else menuIcon.set(previousIcon);
                if (previousUnhide == null) menuUnhide.remove(); else menuUnhide.set(previousUnhide);
            }
        }, launcher, bubble, int.class);

        installer.hook(CONTAINER, shortcuts.getName(), chain -> {
            Object result = chain.proceed();
            View icon = menuIcon.get();
            if (icon == null) return result;
            boolean unhide = Boolean.TRUE.equals(menuUnhide.get());
            try {
                ViewGroup container = (ViewGroup) chain.getThisObject();
                Field normal = field(container.getClass(), "mNormalLayout");
                ViewGroup rows = (ViewGroup) normal.get(container);
                Context context = icon.getContext();
                int layout = context.getResources().getIdentifier("item_system_shortcut", "layout", context.getPackageName());
                if (layout == 0) throw new IllegalStateException("Missing Flyme item_system_shortcut");
                View row = ((LayoutInflater) chain.getArg(0)).inflate(layout, rows, false);
                TextView label = (TextView) row.getClass().getMethod("getTxtView").invoke(row);
                ImageView image = (ImageView) row.getClass().getMethod("getIcon").invoke(row);
                label.setText(unhide ? "取消隐藏" : "隐藏");
                Drawable drawable = resolveShortcutIcon(context, unhide);
                if (drawable != null) {
                    image.setBackground(drawable.mutate());
                    image.setBackgroundTintList(ColorStateList.valueOf(label.getCurrentTextColor()));
                }
                row.setOnClickListener(v -> {
                    try {
                        settings.accept(context);
                        if (!unhide && !menuEnabled.getAsBoolean()) return;
                        ComponentName target = (ComponentName) component.invoke(icon.getTag());
                        if (target == null) return;
                        Object launcherInstance = getLauncher.invoke(null, context);
                        if (unhide) {
                            Object popup = getOpenPopup.invoke(null, launcherInstance);
                            if (popup != null) popup.getClass().getMethod("close", boolean.class).invoke(popup, true);
                            if (hiddenFolder.isUsingPrivacySpace(context)) {
                                PrivacySpaceStore.removePackage(context, loader, target.getPackageName());
                            } else {
                                Bundle saved = context.getContentResolver().call(ModuleSettings.URI,
                                        "unhide_launcher_application", target.getPackageName(), null);
                                if (saved == null || !saved.getBoolean("success")) throw new IllegalStateException("取消隐藏失败");
                            }
                            if (launcherInstance instanceof Context launcherCtx) {
                                hiddenFolder.refreshActive(launcherCtx);
                            }
                            Toast.makeText(context, "已取消隐藏", Toast.LENGTH_SHORT).show();
                        } else {
                            closeAll.invoke(null, launcherInstance);
                            if (hiddenFolder.isUsingPrivacySpace(context)) {
                                PrivacySpaceStore.addPackages(context, loader, Collections.singletonList(target.getPackageName()));
                            } else {
                                Bundle saved = context.getContentResolver().call(ModuleSettings.URI,
                                        "hide_launcher_application", target.getPackageName(), null);
                                if (saved == null || !saved.getBoolean("success")) throw new IllegalStateException("保存隐藏应用失败");
                            }
                            Toast.makeText(context, "已隐藏", Toast.LENGTH_SHORT).show();
                        }
                    } catch (ReflectiveOperationException | RuntimeException error) {
                        log.accept(unhide ? "Cannot unhide launcher application" : "Cannot hide launcher application", error);
                        Toast.makeText(context, (unhide ? "取消隐藏失败：" : "隐藏失败：") + error.getMessage(), Toast.LENGTH_LONG).show();
                    }
                });
                rows.addView(row);
                @SuppressWarnings("unchecked") List<View> views = (List<View>) field(container.getClass(), "mShortcutViews").get(container);
                views.add(row);
            } catch (ReflectiveOperationException | RuntimeException error) {
                log.accept("Cannot add Flyme hide/unhide shortcut", error);
            }
            return result;
        }, LayoutInflater.class, List.class, boolean.class);
        deoptimize.accept(populate); deoptimize.accept(shortcuts); deoptimize.accept(inflateShortcuts);

        Class<?> pinch = loader.loadClass(PINCH), canvas = loader.loadClass(PINCH + "$MultiTouchObjectCanvasClass");
        Class<?> scaleClass = loader.loadClass("com.meizu.flyme.launcher.uioverrides.MultiTouchController$PositionAndScale");
        Class<?> pointClass = loader.loadClass("com.meizu.flyme.launcher.uioverrides.MultiTouchController$PointInfo");
        Field outer = field(canvas, "this$0"), contextField = field(pinch, "mContext");
        Method scale = scaleClass.getMethod("getScale"), fingers = pointClass.getMethod("getNumTouchPoints");
        Class<?> stateClass = loader.loadClass("com.android.launcher3.LauncherState");
        Object normalState = stateClass.getField("NORMAL").get(null);
        Method isNormal = flymeLauncher.getMethod("isInState", loader.loadClass("com.android.launcher3.statemanager.BaseState")),
                folder = flymeLauncher.getMethod("isFolderOpened"),
                animating = flymeLauncher.getMethod("isAnimatingLauncherContent");
        Method intercept = pinch.getDeclaredMethod("onControllerInterceptTouchEvent", MotionEvent.class);
        installer.hook(PINCH, intercept.getName(), chain -> {
            if (((MotionEvent) chain.getArg(0)).getActionMasked() == MotionEvent.ACTION_DOWN) opened.remove(chain.getThisObject());
            return chain.proceed();
        }, MotionEvent.class);
        Method change = canvas.getDeclaredMethod("setPositionAndScale", Object.class, scaleClass, pointClass);
        installer.hook(canvas.getName(), change.getName(), chain -> {
            Object controller = outer.get(chain.getThisObject());
            Context context = (Context) contextField.get(controller);
            settings.accept(context);
            if (!spreadEnabled.getAsBoolean() || controller.getClass() != pinch || !flymeLauncher.isInstance(context)
                    || !(Boolean) isNormal.invoke(context, normalState) || (Boolean) folder.invoke(context)
                    || (Boolean) animating.invoke(context) || (int) fingers.invoke(chain.getArg(2)) != 2) return chain.proceed();
            if (opened.contains(controller)) return true;
            // Match Flyme's existing logarithmic zoom threshold for a spread gesture.
            if (Math.round(Math.log((Float) scale.invoke(chain.getArg(1))) / Math.log(1.25)) <= 0) return chain.proceed();
            try {
                opened.add(controller);
                hiddenFolder.openFromSpread(context);
                return true;
            } catch (RuntimeException error) {
                log.accept("Cannot open hidden applications folder from spread", error);
                return chain.proceed();
            }
        }, Object.class, scaleClass, pointClass);
        deoptimize.accept(intercept); deoptimize.accept(change);
        log.accept("Flyme launcher hidden folder, shortcut and spread gesture hooks registered", null);
    }

    private static boolean consumeOpenHiddenRequest(Intent intent) {
        if (intent == null || !intent.getBooleanExtra(ModuleSettings.LAUNCHER_OPEN_HIDDEN_APPS_EXTRA, false)) {
            return false;
        }
        intent.removeExtra(ModuleSettings.LAUNCHER_OPEN_HIDDEN_APPS_EXTRA);
        return true;
    }

    private static boolean consumeMigrateHiddenRequest(Intent intent) {
        if (intent == null || !intent.getBooleanExtra(ModuleSettings.LAUNCHER_MIGRATE_HIDDEN_APPS_EXTRA, false)) {
            return false;
        }
        intent.removeExtra(ModuleSettings.LAUNCHER_MIGRATE_HIDDEN_APPS_EXTRA);
        return true;
    }

    private static Drawable resolveShortcutIcon(Context context, boolean unhide) {
        if (unhide) {
            try { return LauncherIconEditor.flymeDrawable(context, "mc_ic_password_visible"); }
            catch (RuntimeException ignored) {}
        }
        try { return LauncherIconEditor.flymeDrawable(context, "mc_ic_password_invisible"); }
        catch (RuntimeException ignored) { return null; }
    }

    private void installAppDetailsUnhideHooks(ClassLoader loader, SignalHooks.Installer installer,
            Consumer<Method> deoptimize, Class<?> flymeLauncher, Class<?> itemClass,
            LauncherHiddenAppsFolder hiddenFolder) {
        Method getTargetComponent = null;
        try {
            getTargetComponent = itemClass.getMethod("getTargetComponent");
        } catch (NoSuchMethodException ignored) {}
        Method fGetTargetComponent = getTargetComponent;

        // 1. Standard Launcher3 AppInfo path: LauncherApps#startAppDetailsActivity
        Field launcherAppsCtx = null;
        try {
            launcherAppsCtx = android.content.pm.LauncherApps.class.getDeclaredField("mContext");
            launcherAppsCtx.setAccessible(true);
        } catch (NoSuchFieldException ignored) {}
        Field fLauncherAppsCtx = launcherAppsCtx;
        try {
            installer.hook("android.content.pm.LauncherApps", "startAppDetailsActivity", chain -> {
                ComponentName cn = (ComponentName) chain.getArg(0);
                if (cn != null) {
                    Context ctx = null;
                    if (fLauncherAppsCtx != null) {
                        try { ctx = (Context) fLauncherAppsCtx.get(chain.getThisObject()); }
                        catch (IllegalAccessException ignored) {}
                    }
                    if (ctx == null) {
                        WeakReference<Context> ref = activeLauncherRef;
                        ctx = ref == null ? null : ref.get();
                    }
                    if (ctx != null) {
                        PrivacySpaceStore.unhideInPackageManagerIfNeeded(ctx, cn.getPackageName());
                    }
                }
                return chain.proceed();
            }, ComponentName.class, UserHandle.class, Rect.class, Bundle.class);
        } catch (RuntimeException error) {
            log.accept("Cannot hook LauncherApps#startAppDetailsActivity", error);
        }

        // 2. Direct Settings ACTION_APPLICATION_DETAILS_SETTINGS intents from launcher
        try {
            installer.hook("android.app.Activity", "startActivityForResult", chain -> {
                Activity activity = (Activity) chain.getThisObject();
                Intent intent = (Intent) chain.getArg(0);
                if (flymeLauncher.isInstance(activity) && intent != null
                        && Settings.ACTION_APPLICATION_DETAILS_SETTINGS.equals(intent.getAction())) {
                    Uri data = intent.getData();
                    if (data != null && "package".equals(data.getScheme())) {
                        String pkg = data.getSchemeSpecificPart();
                        if (pkg != null && !pkg.isEmpty()) {
                            PrivacySpaceStore.unhideInPackageManagerIfNeeded(activity, pkg);
                        }
                    }
                }
                return chain.proceed();
            }, Intent.class, int.class, Bundle.class);
        } catch (RuntimeException error) {
            log.accept("Cannot hook Activity#startActivityForResult for app details", error);
        }

        // 3. Early unhide in SystemShortcut$AppInfo#onClick before any pre-check on PackageManager
        if (fGetTargetComponent != null) {
            try {
                Class<?> shortcutClass = loader.loadClass("com.android.launcher3.popup.SystemShortcut");
                Class<?> appInfoClass = loader.loadClass("com.android.launcher3.popup.SystemShortcut$AppInfo");
                Field itemInfoField = findFieldHierarchy(shortcutClass, "mItemInfo");
                Field targetField = findFieldHierarchy(shortcutClass, "mTarget");
                if (itemInfoField != null) {
                    Method onClick = appInfoClass.getDeclaredMethod("onClick", View.class);
                    installer.hook(appInfoClass.getName(), "onClick", chain -> {
                        try {
                            Object shortcut = chain.getThisObject();
                            Object info = itemInfoField.get(shortcut);
                            if (info != null && hiddenFolder.isHiddenFolderItem(info)) {
                                ComponentName cn = (ComponentName) fGetTargetComponent.invoke(info);
                                Context ctx = null;
                                if (targetField != null && targetField.get(shortcut) instanceof Context c) {
                                    ctx = c;
                                } else if (chain.getArg(0) instanceof View v) {
                                    ctx = v.getContext();
                                }
                                if (cn != null && ctx != null) {
                                    PrivacySpaceStore.unhideInPackageManagerIfNeeded(ctx, cn.getPackageName());
                                }
                            }
                        } catch (ReflectiveOperationException | RuntimeException ignored) {}
                        return chain.proceed();
                    }, View.class);
                    deoptimize.accept(onClick);
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {}

            // 4. Early unhide in PackageManagerHelper#startDetailsActivityForInfo if present
            try {
                Class<?> pmHelper = loader.loadClass("com.android.launcher3.util.PackageManagerHelper");
                Field ctxField = findFieldHierarchy(pmHelper, "mContext");
                for (Method m : pmHelper.getDeclaredMethods()) {
                    if (!"startDetailsActivityForInfo".equals(m.getName())) continue;
                    Class<?>[] params = m.getParameterTypes();
                    if (params.length >= 1 && params[0].isAssignableFrom(itemClass)) {
                        installer.hook(pmHelper.getName(), m.getName(), chain -> {
                            try {
                                Object info = chain.getArg(0);
                                if (info != null && itemClass.isInstance(info)) {
                                    ComponentName cn = (ComponentName) fGetTargetComponent.invoke(info);
                                    Context ctx = ctxField != null ? (Context) ctxField.get(chain.getThisObject()) : null;
                                    if (ctx == null) {
                                        WeakReference<Context> ref = activeLauncherRef;
                                        ctx = ref == null ? null : ref.get();
                                    }
                                    if (cn != null && ctx != null) {
                                        PrivacySpaceStore.unhideInPackageManagerIfNeeded(ctx, cn.getPackageName());
                                    }
                                }
                            } catch (ReflectiveOperationException | RuntimeException ignored) {}
                            return chain.proceed();
                        }, params);
                        deoptimize.accept(m);
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {}
        }
    }

    private static Field findFieldHierarchy(Class<?> type, String name) {
        for (Class<?> cur = type; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field value = type.getDeclaredField(name); value.setAccessible(true); return value;
    }
}
