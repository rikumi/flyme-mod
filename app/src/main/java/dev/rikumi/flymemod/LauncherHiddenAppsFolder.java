package dev.rikumi.flymemod;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;

final class LauncherHiddenAppsFolder {
    static final int HIDDEN_FOLDER_ID = -9001;
    static final int REQUEST_CODE_MIGRATE_AUTH = 0x464D;
    static final String TITLE = "隐藏应用";
    static final String PRIVACY_SPACE_TITLE = "隐私空间";
    static final ThreadLocal<Boolean> BYPASS_HIDDEN_FILTER = new ThreadLocal<>();

    private static String folderTitle(boolean privacySpace) {
        return privacySpace ? PRIVACY_SPACE_TITLE : TITLE;
    }

    private final ClassLoader loader;
    private final BiConsumer<String, Throwable> log;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<View> folders = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<Context> openingLaunchers = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<Context> migrationPromptLaunchers = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<Context> pendingAuthLaunchers = Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<Context, ViewGroup> activeByLauncher = new WeakHashMap<>();
    private final Map<View, Boolean> privacyModeByFolder = new WeakHashMap<>();
    private final Map<View, Animator> runningAnimators = new WeakHashMap<>();
    private final Map<View, TextView> emptyViews = new WeakHashMap<>();
    private final Map<View, AddButtonView> addButtons = new WeakHashMap<>();

    private final Class<?> mzLauncherClass;
    private final Class<?> folderClass;
    private final Class<?> folderInfoClass;
    private final Class<?> workspaceItemInfoClass;
    private final Class<?> itemInfoClass;
    private final Class<?> itemInfoWithIconClass;
    private final Class<?> bubbleTextViewClass;
    private final Class<?> dropTargetClass;
    private final Class<?> dragListenerClass;
    private final Class<?> abstractFloatingViewClass;
    private final Class<?> dragLayerLpClass;
    private final Class<?> baseStateClass;
    private final Object normalState;
    private final Object defaultLookupFlag;
    private final Class<?> cacheLookupFlagClass;
    private final Method makeLaunchIntent;
    private final Method getAppStateInstance;
    private final Method getTargetComponent;
    private final Method closeAllOpenViews;
    private final Method getMainColor;
    private final Field itemContainerField;
    private final Field itemIdField;
    private final Field itemRankField;

    LauncherHiddenAppsFolder(ClassLoader loader, BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.loader = loader;
        this.log = log;
        mzLauncherClass = loader.loadClass("com.meizu.flyme.launcher.MzLauncher");
        folderClass = loader.loadClass("com.android.launcher3.folder.Folder");
        folderInfoClass = loader.loadClass("com.android.launcher3.model.data.FolderInfo");
        workspaceItemInfoClass = loader.loadClass("com.android.launcher3.model.data.WorkspaceItemInfo");
        itemInfoClass = loader.loadClass("com.android.launcher3.model.data.ItemInfo");
        itemInfoWithIconClass = loader.loadClass("com.android.launcher3.model.data.ItemInfoWithIcon");
        bubbleTextViewClass = loader.loadClass("com.android.launcher3.BubbleTextView");
        dropTargetClass = loader.loadClass("com.android.launcher3.DropTarget");
        dragListenerClass = loader.loadClass("com.android.launcher3.dragndrop.DragController$DragListener");
        abstractFloatingViewClass = loader.loadClass("com.android.launcher3.AbstractFloatingView");
        dragLayerLpClass = loader.loadClass("com.android.launcher3.views.BaseDragLayer$LayoutParams");
        baseStateClass = loader.loadClass("com.android.launcher3.statemanager.BaseState");
        normalState = loader.loadClass("com.android.launcher3.LauncherState").getField("NORMAL").get(null);
        cacheLookupFlagClass = loader.loadClass("com.android.launcher3.icons.cache.CacheLookupFlag");
        defaultLookupFlag = cacheLookupFlagClass.getField("DEFAULT_LOOKUP_FLAG").get(null);
        makeLaunchIntent = loader.loadClass("com.android.launcher3.model.data.AppInfo")
                .getMethod("makeLaunchIntent", LauncherActivityInfo.class);
        getAppStateInstance = loader.loadClass("com.android.launcher3.LauncherAppState")
                .getMethod("getInstance", Context.class);
        getTargetComponent = itemInfoClass.getMethod("getTargetComponent");
        closeAllOpenViews = abstractFloatingViewClass.getMethod("closeAllOpenViews",
                loader.loadClass("com.android.launcher3.views.ActivityContext"), boolean.class);
        getMainColor = loader.loadClass("com.meizu.flyme.launcher.utils.MzCommonUtils").getMethod("getMainColor");
        itemContainerField = itemInfoClass.getField("container");
        itemIdField = itemInfoClass.getField("id");
        itemRankField = itemInfoClass.getField("rank");
    }

    boolean isHiddenFolder(Object candidate) {
        return candidate instanceof View view && folders.contains(view);
    }

    boolean isHiddenFolderInfo(Object info) {
        if (info == null || !folderInfoClass.isInstance(info)) return false;
        try { return itemIdField.getInt(info) == HIDDEN_FOLDER_ID; }
        catch (ReflectiveOperationException ignored) { return false; }
    }

    boolean isHiddenFolderItem(Object tag) {
        if (tag == null || !itemInfoClass.isInstance(tag)) return false;
        try { return itemContainerField.getInt(tag) == HIDDEN_FOLDER_ID; }
        catch (ReflectiveOperationException ignored) { return false; }
    }

    ViewGroup resolveAttachedHiddenFolder(Object dragSource, Object activity) {
        if (dragSource instanceof ViewGroup group && isHiddenFolder(group) && group.getParent() != null) {
            return group;
        }
        if (activity instanceof Context ctx) {
            return activeFolder(ctx);
        }
        return null;
    }

    ViewGroup activeFolder(Context launcher) {
        ViewGroup folder = activeByLauncher.get(launcher);
        return folder != null && folder.getParent() != null ? folder : null;
    }

    void closeIfOpen(Context launcher, boolean animate) {
        ViewGroup folder = activeFolder(launcher);
        if (folder == null) return;
        try {
            folderClass.getMethod("close", boolean.class).invoke(folder, animate);
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot close hidden apps folder", error);
        }
    }

    boolean isUsingPrivacySpace(Context context) {
        return !hasPendingLegacyMigration(context);
    }

    void open(Context launcher) {
        open(launcher, false);
    }

    void openFromSpread(Context launcher) {
        if (!mzLauncherClass.isInstance(launcher)) return;
        if (launcher instanceof Activity act && (act.isFinishing() || act.isDestroyed())) return;
        ViewGroup existing = activeFolder(launcher);
        if (existing != null) {
            refreshFolder(launcher, existing);
            return;
        }
        if (migrationPromptLaunchers.contains(launcher) || openingLaunchers.contains(launcher)) return;
        try {
            Object iconCache = getIconCache(launcher);
            runOnIconCacheWorker(iconCache, () -> {
                boolean hasPending = hasPendingLegacyMigration(launcher);
                main.post(() -> {
                    if (launcher instanceof Activity act && (act.isFinishing() || act.isDestroyed())) return;
                    if (hasPending) {
                        showSpreadMigrationDialog(launcher);
                    } else if (!PrivacySpaceStore.isPrivacyModeOn(launcher)) {
                        PrivacySpaceStore.openPrivacySpaceSettings(launcher);
                    } else {
                        open(launcher, false);
                    }
                });
            });
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot check hidden apps migration from spread", error);
            open(launcher, false);
        }
    }

    boolean handleAuthActivityResult(Activity activity, int requestCode, int resultCode) {
        if (requestCode != REQUEST_CODE_MIGRATE_AUTH || !pendingAuthLaunchers.remove(activity)) {
            return false;
        }
        if (resultCode == Activity.RESULT_OK) {
            open(activity, true);
        } else {
            Toast.makeText(activity, "验证未通过，未执行迁移", Toast.LENGTH_SHORT).show();
        }
        return true;
    }

    private void showSpreadMigrationDialog(Context launcher) {
        if (!migrationPromptLaunchers.add(launcher)) return;
        boolean dark = (launcher.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        int neutralColor = dark ? 0xCCFFFFFF : 0xCC000000;
        int primaryColor = dark ? 0xFF1564ED : 0xFF206CFF;
        AlertDialog dialog = new AlertDialog.Builder(launcher)
                .setTitle(TITLE)
                .setMessage(PrivacySpaceStore.MIGRATION_DIALOG_MESSAGE)
                .setNegativeButton("暂不迁移", (d, which) -> open(launcher, false))
                .setPositiveButton("确定", (d, which) -> startMigrationAfterAuth(launcher))
                .create();
        dialog.setOnDismissListener(d -> migrationPromptLaunchers.remove(launcher));
        dialog.setOnShowListener(d -> {
            android.widget.Button negative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
            if (negative != null) {
                negative.setTextColor(neutralColor);
                negative.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            }
            android.widget.Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (positive != null) {
                positive.setTextColor(primaryColor);
                positive.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            }
        });
        dialog.show();
    }

    private void startMigrationAfterAuth(Context launcher) {
        if (!PrivacySpaceStore.isPrivacyModeOn(launcher)) {
            PrivacySpaceStore.openPrivacySpaceSettings(launcher);
            return;
        }
        Intent authIntent = PrivacySpaceStore.createConfirmAuthIntent(launcher);
        if (authIntent == null) {
            PrivacySpaceStore.openPrivacySpaceSettings(launcher);
            return;
        }
        if (!(launcher instanceof Activity activity)) {
            Toast.makeText(launcher, "无法启动隐私密码验证，未执行迁移", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            pendingAuthLaunchers.add(activity);
            activity.startActivityForResult(authIntent, REQUEST_CODE_MIGRATE_AUTH);
        } catch (RuntimeException error) {
            pendingAuthLaunchers.remove(activity);
            log.accept("Cannot launch privacy credential confirmation from launcher", error);
            Toast.makeText(launcher, "无法启动隐私密码验证，未执行迁移", Toast.LENGTH_SHORT).show();
        }
    }

    void open(Context launcher, boolean migrateLegacy) {
        if (!mzLauncherClass.isInstance(launcher)) return;
        if (launcher instanceof Activity act && (act.isFinishing() || act.isDestroyed())) return;
        try {
            ViewGroup existing = activeFolder(launcher);
            if (existing != null && !migrateLegacy) {
                refreshFolder(launcher, existing);
                return;
            }
            if (!openingLaunchers.add(launcher)) return;
            Object iconCache = getIconCache(launcher);
            runOnIconCacheWorker(iconCache, () -> {
                try {
                    boolean pendingBefore = hasPendingLegacyMigration(launcher);
                    if ((migrateLegacy || !pendingBefore) && !PrivacySpaceStore.isPrivacyModeOn(launcher)) {
                        main.post(() -> {
                            openingLaunchers.remove(launcher);
                            if (launcher instanceof Activity act && (act.isFinishing() || act.isDestroyed())) return;
                            PrivacySpaceStore.openPrivacySpaceSettings(launcher);
                        });
                        return;
                    }
                    boolean migratedNow = migrateLegacy && migrateLegacyHiddenAppsIfNeeded(launcher);
                    boolean privacySpace = !hasPendingLegacyMigration(launcher);
                    List<Object> prepared = loadHiddenItemsOnWorker(launcher, iconCache, privacySpace);
                    main.post(() -> {
                        openingLaunchers.remove(launcher);
                        if (launcher instanceof Activity act && (act.isFinishing() || act.isDestroyed())) return;
                        if (migratedNow) {
                            Toast.makeText(launcher, "已迁移到系统隐私空间", Toast.LENGTH_SHORT).show();
                        }
                        try {
                            ViewGroup current = activeFolder(launcher);
                            if (current != null) {
                                bindPreparedItems(launcher, current, prepared, privacySpace);
                                layoutFolder(launcher, current, prepared.isEmpty());
                                current.requestLayout();
                                current.invalidate();
                                return;
                            }
                            if (!(Boolean) launcher.getClass().getMethod("isInState", baseStateClass).invoke(launcher, normalState)) {
                                Object stateManager = launcher.getClass().getMethod("getStateManager").invoke(launcher);
                                stateManager.getClass().getMethod("goToState", baseStateClass, boolean.class)
                                        .invoke(stateManager, normalState, false);
                            }
                            closeAllOpenViews.invoke(null, launcher, false);
                            ViewGroup folder = createFolder(launcher, privacySpace);
                            activeByLauncher.put(launcher, folder);
                            bindPreparedItems(launcher, folder, prepared, privacySpace);
                            showFolder(launcher, folder);
                        } catch (ReflectiveOperationException | RuntimeException error) {
                            log.accept("Cannot open launcher hidden apps folder", error);
                            Toast.makeText(launcher, "无法打开隐藏应用界面", Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log.accept("Cannot load hidden apps on IconCache worker", error);
                    main.post(() -> {
                        openingLaunchers.remove(launcher);
                        Toast.makeText(launcher, migrateLegacy ? "迁移失败：" + error.getMessage() : "无法打开隐藏应用界面", Toast.LENGTH_LONG).show();
                    });
                }
            });
        } catch (ReflectiveOperationException | RuntimeException error) {
            openingLaunchers.remove(launcher);
            log.accept("Cannot open launcher hidden apps folder", error);
            Toast.makeText(launcher, "无法打开隐藏应用界面", Toast.LENGTH_SHORT).show();
        }
    }

    void refreshActive(Context launcher) {
        ViewGroup folder = activeFolder(launcher);
        if (folder != null) {
            refreshFolder(launcher, folder);
        }
    }

    void handleClose(ViewGroup folder, boolean animate) {
        try {
            cancelAnimator(folder);
            cancelDragAlarms(folder);
            Object dragController = field(folder, "mDragController");
            if (dragController != null) {
                try {
                    if (Boolean.TRUE.equals(call(dragController, "isDragging"))) {
                        Object dragObj = call(dragController, "getDragObject");
                        Object dragSource = dragObj != null ? field(dragObj, "dragSource") : null;
                        Object dragInfo = dragObj != null ? field(dragObj, "dragInfo") : null;
                        if (dragSource == folder || isHiddenFolderItem(dragInfo)) {
                            call(dragController, "cancelDrag");
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
            Context launcher = (Context) field(folder, "mLauncher");
            Object activityContext = field(folder, "mActivityContext");
            Object helper = call(folder, "getFolderHelper");
            Object delegate = field(folder, "mLauncherDelegate");
            setField(folder, "mIsOpen", false);
            if (activityContext != null) {
                call(activityContext, "setFolderOpened", new Class<?>[]{boolean.class}, false);
                call(activityContext, "setOpenedFolder", new Class<?>[]{folderClass}, (Object) null);
            }
            if (helper != null) {
                try { call(helper, "setBackgroundBlurEnable", new Class<?>[]{boolean.class}, false); }
                catch (ReflectiveOperationException ignored) {}
            }
            if (delegate != null) {
                try { call(delegate, "animateCloseFolder", new Class<?>[]{List.class}, Collections.emptyList()); }
                catch (ReflectiveOperationException ignored) {}
            }
            Runnable finish = () -> finishClose(folder, launcher);
            if (!animate || folder.getParent() == null) {
                finish.run();
                return;
            }
            setField(folder, "mState", 1);
            View primary = getPrimaryElementLayout(launcher);
            List<Animator> anims = new ArrayList<>();
            anims.add(ObjectAnimator.ofFloat(folder, View.ALPHA, folder.getAlpha(), 0f));
            anims.add(ObjectAnimator.ofFloat(folder, View.SCALE_X, folder.getScaleX(), 0.92f));
            anims.add(ObjectAnimator.ofFloat(folder, View.SCALE_Y, folder.getScaleY(), 0.92f));
            if (primary != null) {
                primary.setVisibility(View.VISIBLE);
                anims.add(ObjectAnimator.ofFloat(primary, View.ALPHA, primary.getAlpha(), 1f));
                anims.add(ObjectAnimator.ofFloat(primary, View.SCALE_X, primary.getScaleX(), 1f));
                anims.add(ObjectAnimator.ofFloat(primary, View.SCALE_Y, primary.getScaleY(), 1f));
            }
            AnimatorSet closeAnim = new AnimatorSet();
            closeAnim.playTogether(anims);
            closeAnim.setDuration(180L);
            closeAnim.setInterpolator(new DecelerateInterpolator());
            closeAnim.addListener(new AnimatorListenerAdapter() {
                private boolean completed;
                private void done() {
                    if (completed) return;
                    completed = true;
                    if (runningAnimators.get(folder) == closeAnim) runningAnimators.remove(folder);
                    finish.run();
                }
                @Override public void onAnimationEnd(Animator animation) { done(); }
                @Override public void onAnimationCancel(Animator animation) { done(); }
            });
            runningAnimators.put(folder, closeAnim);
            closeAnim.start();
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot close hidden apps folder cleanly", error);
            if (folder.getParent() instanceof ViewGroup parent) parent.removeView(folder);
        }
    }

    private void finishClose(ViewGroup folder, Context launcher) {
        try {
            cancelDragAlarms(folder);
            Object dragController = field(folder, "mDragController");
            if (dragController != null) {
                try { call(dragController, "removeDropTarget", new Class<?>[]{dropTargetClass}, folder); }
                catch (ReflectiveOperationException ignored) {}
                try { call(dragController, "removeDragListener", new Class<?>[]{dragListenerClass}, folder); }
                catch (ReflectiveOperationException ignored) {}
            }
            try { callDeclared(folder, "removeDragScroller", new Class<?>[0]); }
            catch (ReflectiveOperationException ignored) {}
            if (folder.getParent() instanceof ViewGroup parent) parent.removeView(folder);
            folder.setAlpha(1f);
            folder.setScaleX(1f);
            folder.setScaleY(1f);
            folder.clearFocus();
            Object content = call(folder, "getContent");
            if (content != null) {
                try { call(content, "unbindItems"); } catch (ReflectiveOperationException ignored) {}
                try { call(content, "setCurrentPage", new Class<?>[]{int.class}, 0); } catch (ReflectiveOperationException ignored) {}
            }
            setField(folder, "mState", 0);
            if (launcher != null) {
                if (activeByLauncher.get(launcher) == folder) activeByLauncher.remove(launcher);
                restorePrimaryLayout(launcher);
                updateLauncherBackGesture(launcher, false);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot finalize hidden apps folder close", error);
        }
    }

    private View getPrimaryElementLayout(Context launcher) {
        if (launcher == null) return null;
        try {
            return (View) launcher.getClass().getMethod("getPrimaryElementLayout").invoke(launcher);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private void restorePrimaryLayout(Context launcher) {
        View primary = getPrimaryElementLayout(launcher);
        if (primary != null) {
            primary.animate().cancel();
            primary.setScaleX(1f);
            primary.setScaleY(1f);
            primary.setAlpha(1f);
            primary.setVisibility(View.VISIBLE);
        }
    }

    private void updateLauncherBackGesture(Context launcher, boolean allowBack) {
        if (launcher == null) return;
        try {
            callDeclared(launcher, "updateDisallowBack", new Class<?>[0]);
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
        if (allowBack) {
            try {
                Object rootView = launcher.getClass().getMethod("getRootView").invoke(launcher);
                if (rootView != null) {
                    call(rootView, "setDisallowBackGesture", new Class<?>[]{boolean.class}, false);
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {}
        }
    }

    private ViewGroup createFolder(Context launcher, boolean privacySpace) throws ReflectiveOperationException {
        int layoutId = launcher.getResources().getIdentifier("user_folder_icon_normalized", "layout", launcher.getPackageName());
        if (layoutId == 0) throw new IllegalStateException("Missing user_folder_icon_normalized layout");
        ViewGroup folder = (ViewGroup) LayoutInflater.from(launcher).cloneInContext(launcher).inflate(layoutId, null);
        folders.add(folder);
        privacyModeByFolder.put(folder, privacySpace);
        try {
            Object dragController = launcher.getClass().getMethod("getDragController").invoke(launcher);
            if (dragController != null) {
                call(folder, "setDragController",
                        new Class<?>[]{loader.loadClass("com.android.launcher3.dragndrop.DragController")}, dragController);
            }
        } catch (ReflectiveOperationException ignored) {}

        Drawable background = folder.getBackground();
        if (background != null) background.setAlpha(0);

        TextView folderName = (TextView) field(folder, "mFolderName");
        View footer = (View) field(folder, "mFooter");
        int mainColor = readMainColor();
        lockTitle(folderName, mainColor, privacySpace);

        if (footer instanceof ViewGroup footerGroup && folderName.getParent() == footerGroup) {
            int index = footerGroup.indexOfChild(folderName);
            ViewGroup.LayoutParams origLp = folderName.getLayoutParams();
            footerGroup.removeView(folderName);
            FrameLayout header = new FrameLayout(launcher);
            header.setClipChildren(false);
            header.setClipToPadding(false);
            FrameLayout.LayoutParams titleLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    origLp != null ? origLp.height : ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER);
            header.addView(folderName, titleLp);

            AddButtonView addButton = new AddButtonView(launcher, folderName);
            addButton.setMainColor(mainColor);
            addButton.setContentDescription(privacySpace ? "添加隐私空间应用" : "添加隐藏应用");
            addButton.setOnClickListener(v -> showAddDialog(launcher, folder));
            FrameLayout.LayoutParams addLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.END | Gravity.CENTER_VERTICAL);
            header.addView(addButton, addLp);
            addButtons.put(folder, addButton);

            footerGroup.addView(header, index,
                    new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            footer.measure(0, 0);
            call(folder, "setFooterHeight", new Class<?>[]{int.class}, footer.getMeasuredHeight());
        }

        int contentLayoutId = launcher.getResources().getIdentifier("folder_content_layout", "id", launcher.getPackageName());
        View contentLayout = contentLayoutId != 0 ? folder.findViewById(contentLayoutId) : null;
        if (contentLayout instanceof ViewGroup container) {
            TextView empty = new TextView(launcher);
            empty.setText("暂无隐藏应用");
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            empty.setTextColor(withAlpha(mainColor, 0.6f));
            empty.setGravity(Gravity.CENTER);
            empty.setVisibility(View.GONE);
            empty.setClickable(false);
            empty.setFocusable(false);
            android.widget.RelativeLayout.LayoutParams emptyLp = new android.widget.RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            emptyLp.addRule(android.widget.RelativeLayout.CENTER_IN_PARENT);
            container.addView(empty, emptyLp);
            emptyViews.put(folder, empty);
        }

        // Keep native FlymeFolder.onLongClick -> Folder.startDrag so icons support both
        // long-press popup menus (including "取消隐藏") and drag-to-reorder inside the folder.
        return folder;
    }

    private void lockTitle(TextView folderName, int mainColor, boolean privacySpace) {
        folderName.setText(folderTitle(privacySpace));
        folderName.setHint(null);
        folderName.setTextColor(mainColor);
        folderName.setFocusable(false);
        folderName.setFocusableInTouchMode(false);
        folderName.setClickable(false);
        folderName.setLongClickable(false);
        folderName.setCursorVisible(false);
        folderName.setKeyListener(null);
        folderName.setOnFocusChangeListener(null);
        folderName.setOnEditorActionListener(null);
        try { call(folderName, "setOnBackKeyListener", new Class<?>[]{loader.loadClass("com.android.launcher3.ExtendedEditText$OnBackKeyListener")}, (Object) null); }
        catch (ReflectiveOperationException ignored) {}
    }

    private void refreshFolder(Context launcher, ViewGroup folder) {
        try {
            Object iconCache = getIconCache(launcher);
            runOnIconCacheWorker(iconCache, () -> {
                try {
                    boolean privacySpace = !hasPendingLegacyMigration(launcher);
                    List<Object> prepared = loadHiddenItemsOnWorker(launcher, iconCache, privacySpace);
                    main.post(() -> {
                        if (folder.getParent() == null) return;
                        try {
                            bindPreparedItems(launcher, folder, prepared, privacySpace);
                            layoutFolder(launcher, folder, prepared.isEmpty());
                            folder.requestLayout();
                            folder.invalidate();
                        } catch (ReflectiveOperationException | RuntimeException error) {
                            log.accept("Cannot refresh launcher hidden apps folder", error);
                        }
                    });
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log.accept("Cannot reload hidden apps on IconCache worker", error);
                }
            });
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot refresh launcher hidden apps folder", error);
        }
    }

    private Object getIconCache(Context launcher) throws ReflectiveOperationException {
        Object appState = getAppStateInstance.invoke(null, launcher);
        return appState.getClass().getMethod("getIconCache").invoke(appState);
    }

    private void runOnIconCacheWorker(Object iconCache, Runnable task) {
        try {
            Handler handler = (Handler) field(iconCache, "workerHandler");
            if (handler != null) {
                if (Looper.myLooper() == handler.getLooper()) task.run();
                else handler.post(task);
                return;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
        task.run();
    }

    private List<Object> loadHiddenItemsOnWorker(Context launcher, Object iconCache, boolean privacySpace) throws ReflectiveOperationException {
        Boolean previousBypass = BYPASS_HIDDEN_FILTER.get();
        BYPASS_HIDDEN_FILTER.set(Boolean.TRUE);
        try {
            List<String> hiddenPackages = readHiddenPackages(launcher, privacySpace);
            Map<String, LauncherActivityInfo> activities = queryAllLaunchableByPackage(launcher);
            Map<String, ResolveInfo> fallbackResolves = null;
            Method getTitleAndIcon = iconCache.getClass().getMethod(
                    "getTitleAndIcon", itemInfoWithIconClass, LauncherActivityInfo.class, cacheLookupFlagClass);
            Field bitmapField = itemInfoWithIconClass.getField("bitmap");

            List<Object> items = new ArrayList<>();
            int rank = 0;
            for (String pkg : hiddenPackages) {
                LauncherActivityInfo activity = activities.get(pkg);
                if (activity != null) {
                    Object item = workspaceItemInfoClass.getDeclaredConstructor().newInstance();
                    setField(item, "id", -(rank + 1000));
                    setField(item, "itemType", 0);
                    setField(item, "container", HIDDEN_FOLDER_ID);
                    setField(item, "rank", rank);
                    setField(item, "spanX", 1);
                    setField(item, "spanY", 1);
                    setField(item, "user", activity.getUser());
                    Intent launchIntent = (Intent) makeLaunchIntent.invoke(null, activity);
                    setField(item, "intent", launchIntent);
                    getTitleAndIcon.invoke(iconCache, item, activity, defaultLookupFlag);
                    Object packBitmap = resolveIconPackBitmap(launcher, activity.getActivityInfo(), activity.getUser());
                    if (packBitmap != null) bitmapField.set(item, packBitmap);
                    items.add(item);
                    rank++;
                    continue;
                }
                if (fallbackResolves == null) {
                    fallbackResolves = queryHiddenLaunchableByPackage(launcher);
                }
                ResolveInfo resolved = fallbackResolves.get(pkg);
                if (resolved == null || resolved.activityInfo == null) continue;
                Object item = createItemFromResolveInfo(launcher, resolved, rank, bitmapField);
                if (item != null) {
                    items.add(item);
                    rank++;
                }
            }
            return items;
        } finally {
            if (previousBypass == null) BYPASS_HIDDEN_FILTER.remove();
            else BYPASS_HIDDEN_FILTER.set(previousBypass);
        }
    }

    private Object createItemFromResolveInfo(Context launcher, ResolveInfo resolved, int rank, Field bitmapField) {
        try {
            android.content.pm.ActivityInfo ai = resolved.activityInfo;
            ComponentName cn = new ComponentName(ai.packageName, ai.name);
            Intent launchIntent = new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(cn)
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            Object item = workspaceItemInfoClass.getDeclaredConstructor().newInstance();
            setField(item, "id", -(rank + 1000));
            setField(item, "itemType", 0);
            setField(item, "container", HIDDEN_FOLDER_ID);
            setField(item, "rank", rank);
            setField(item, "spanX", 1);
            setField(item, "spanY", 1);
            setField(item, "user", Process.myUserHandle());
            setField(item, "intent", launchIntent);
            PackageManager pm = launcher.getPackageManager();
            CharSequence label = resolved.loadLabel(pm);
            setField(item, "title", label != null && label.length() > 0 ? label : ai.packageName);
            Object bitmapInfo = resolveIconPackBitmap(launcher, ai, Process.myUserHandle());
            if (bitmapInfo == null) {
                Drawable icon = resolved.loadIcon(pm);
                if (icon != null) {
                    bitmapInfo = resolveIconPackMaskedBitmap(launcher, icon);
                    if (bitmapInfo == null) {
                        bitmapInfo = createBitmapInfoFromDrawable(launcher, icon);
                    }
                }
            }
            if (bitmapInfo != null) {
                bitmapField.set(item, bitmapInfo);
            }
            return item;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private Object resolveIconPackMaskedBitmap(Context launcher, Drawable icon) {
        try {
            Class<?> utilsClass = loader.loadClass("com.meizu.flyme.launcher.iconpack.IconPackUtils");
            Object dagger = utilsClass.getField("INSTANCE").get(null);
            Object iconPackUtils = dagger.getClass().getMethod("get", Context.class).invoke(dagger, launcher);
            if (iconPackUtils == null) return null;
            boolean usingPack = (Boolean) utilsClass.getMethod("useIconPack").invoke(iconPackUtils);
            if (!usingPack) return null;
            Object packManager = utilsClass.getMethod("getAppIconPackManager").invoke(iconPackUtils);
            if (packManager == null) return null;
            Object packItem = packManager.getClass().getMethod("getCurrentIconPackData", Context.class)
                    .invoke(packManager, launcher);
            if (packItem == null) return null;
            int iconSize = resolveLauncherIconSize(launcher);
            Bitmap rawBitmap = renderDrawableToBitmap(icon, iconSize);
            if (rawBitmap == null) return null;
            Method changeIcon = packItem.getClass().getMethod("changeIcon", Context.class, Bitmap.class, int.class);
            Bitmap masked = (Bitmap) changeIcon.invoke(packItem, launcher, rawBitmap, iconSize);
            if (masked == null) return null;
            return createBitmapInfoFromBitmap(launcher, masked);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static Bitmap renderDrawableToBitmap(Drawable drawable, int size) {
        if (drawable == null || size <= 0) return null;
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        android.graphics.Rect oldBounds = drawable.copyBounds();
        drawable.setBounds(0, 0, size, size);
        drawable.draw(canvas);
        drawable.setBounds(oldBounds);
        return bitmap;
    }

    private int resolveLauncherIconSize(Context launcher) {
        int iconSize = 0;
        try {
            Object profile = launcher.getClass().getMethod("getDeviceProfile").invoke(launcher);
            iconSize = (Integer) field(profile, "iconSizePx");
        } catch (ReflectiveOperationException ignored) {}
        if (iconSize <= 0) iconSize = Math.round(60f * launcher.getResources().getDisplayMetrics().density);
        return iconSize;
    }

    private Object createBitmapInfoFromBitmap(Context launcher, Bitmap bitmap) {
        Object launcherIcons = null;
        try {
            Class<?> liClass = loader.loadClass("com.android.launcher3.icons.LauncherIcons");
            launcherIcons = liClass.getMethod("obtain", Context.class).invoke(null, launcher);
            Method createIcon = liClass.getMethod("createIconBitmap", Bitmap.class);
            return createIcon.invoke(launcherIcons, bitmap);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        } finally {
            if (launcherIcons instanceof AutoCloseable closeable) {
                try { closeable.close(); } catch (Exception ignored) {}
            }
        }
    }

    private Object createBitmapInfoFromDrawable(Context launcher, Drawable drawable) {
        Object launcherIcons = null;
        try {
            Class<?> liClass = loader.loadClass("com.android.launcher3.icons.LauncherIcons");
            launcherIcons = liClass.getMethod("obtain", Context.class).invoke(null, launcher);
            Method createBadged = liClass.getMethod("createBadgedIconBitmap", Drawable.class);
            return createBadged.invoke(launcherIcons, drawable);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        } finally {
            if (launcherIcons instanceof AutoCloseable closeable) {
                try { closeable.close(); } catch (Exception ignored) {}
            }
        }
    }

    private Map<String, ResolveInfo> queryHiddenLaunchableByPackage(Context context) {
        try {
            PackageManager pm = context.getPackageManager();
            Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list = pm.queryIntentActivities(query, PackageManager.MATCH_UNINSTALLED_PACKAGES);
            Map<String, ResolveInfo> map = new LinkedHashMap<>();
            if (list != null) {
                for (ResolveInfo info : list) {
                    if (info != null && info.activityInfo != null && info.activityInfo.packageName != null) {
                        map.putIfAbsent(info.activityInfo.packageName, info);
                    }
                }
            }
            return map;
        } catch (RuntimeException ignored) {
            return Collections.emptyMap();
        }
    }

    private Object resolveIconPackBitmap(Context launcher, android.content.pm.ComponentInfo componentInfo, android.os.UserHandle user) {
        try {
            Class<?> utilsClass = loader.loadClass("com.meizu.flyme.launcher.iconpack.IconPackUtils");
            Object dagger = utilsClass.getField("INSTANCE").get(null);
            Object iconPackUtils = dagger.getClass().getMethod("get", Context.class).invoke(dagger, launcher);
            if (iconPackUtils == null) return null;
            boolean usingPack = (Boolean) utilsClass.getMethod("useIconPack").invoke(iconPackUtils);
            if (!usingPack) return null;
            int iconSize = 0;
            try {
                Object profile = launcher.getClass().getMethod("getDeviceProfile").invoke(launcher);
                iconSize = (Integer) field(profile, "iconSizePx");
            } catch (ReflectiveOperationException ignored) {}
            if (iconSize <= 0) iconSize = Math.round(60f * launcher.getResources().getDisplayMetrics().density);
            Method getPackBitmap = utilsClass.getMethod(
                    "getAppIconPackBitmap", Context.class, android.content.pm.ComponentInfo.class,
                    int.class, android.os.UserHandle.class);
            return getPackBitmap.invoke(iconPackUtils, launcher, componentInfo, iconSize, user);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private void bindPreparedItems(Context launcher, ViewGroup folder, List<Object> preparedItems, boolean privacySpace) throws ReflectiveOperationException {
        privacyModeByFolder.put(folder, privacySpace);
        Object folderInfo = folderInfoClass.getDeclaredConstructor().newInstance();
        setField(folderInfo, "id", HIDDEN_FOLDER_ID);
        setField(folderInfo, "title", folderTitle(privacySpace));
        @SuppressWarnings("unchecked")
        List<Object> contents = (List<Object>) field(folderInfo, "contents");
        contents.clear();
        contents.addAll(preparedItems);

        Object helper = call(folder, "getFolderHelper");
        call(helper, "setFolderInfo", new Class<?>[]{folderInfoClass}, folderInfo);
        setField(folder, "mInfo", folderInfo);
        setField(folder, "mItemsInvalidated", true);

        int mainColor = readMainColor();
        TextView folderName = (TextView) field(folder, "mFolderName");
        lockTitle(folderName, mainColor, privacySpace);
        AddButtonView addButton = addButtons.get(folder);
        if (addButton != null) {
            addButton.setMainColor(mainColor);
            addButton.setContentDescription(privacySpace ? "添加隐私空间应用" : "添加隐藏应用");
        }

        ViewGroup content = (ViewGroup) call(folder, "getContent");
        TextView empty = emptyViews.get(folder);
        if (contents.isEmpty()) {
            try { call(content, "unbindItems"); } catch (ReflectiveOperationException ignored) {}
            content.removeAllViews();
            call(content, "arrangeChildren", new Class<?>[]{List.class}, Collections.emptyList());
            callDeclared(content, "setupContentDimensions", new Class<?>[]{int.class}, 1);
            callDeclared(content, "createAndAddNewPage", new Class<?>[0]);
            if (empty != null) {
                empty.setText("暂无隐藏应用");
                empty.setTextColor(withAlpha(mainColor, 0.6f));
                empty.setVisibility(View.VISIBLE);
                empty.bringToFront();
            }
        } else {
            if (empty != null) empty.setVisibility(View.GONE);
            call(content, "bindItems", new Class<?>[]{List.class}, contents);
            try { call(content, "completePendingPageChanges"); } catch (ReflectiveOperationException ignored) {}
            try { call(content, "verifyVisibleHighResIcons", new Class<?>[]{int.class}, call(content, "getNextPage")); }
            catch (ReflectiveOperationException ignored) {}
        }
        call(helper, "recordRowCount", new Class<?>[]{folderInfoClass, content.getClass()}, folderInfo, content);
        if (contents.isEmpty() && content.getChildCount() > 0) {
            View page = content.getChildAt(0);
            page.setOnClickListener(v -> closeIfOpen(launcher, true));
            page.setOnLongClickListener(v -> true);
        }
    }

    private void layoutFolder(Context launcher, ViewGroup folder, boolean empty) throws ReflectiveOperationException {
        ViewGroup.LayoutParams rawLp = folder.getLayoutParams();
        if (!dragLayerLpClass.isInstance(rawLp)) {
            rawLp = (ViewGroup.LayoutParams) dragLayerLpClass.getDeclaredConstructor(int.class, int.class).newInstance(0, 0);
            setField(rawLp, "customPosition", true);
            setField(rawLp, "ignoreInsets", true);
            folder.setLayoutParams(rawLp);
        }
        ViewGroup content = (ViewGroup) call(folder, "getContent");
        Object helper = call(folder, "getFolderHelper");
        int footerHeight = (Integer) call(folder, "getFooterHeight");
        int width = (Integer) callDeclared(folder, "getFolderWidthMz", new Class<?>[0]);
        int contentHeight = (Integer) callDeclared(folder, "getContentAreaHeight", new Class<?>[0]);
        if (empty) {
            Object profile = launcher.getClass().getMethod("getDeviceProfile").invoke(launcher);
            int cellHeight = (Integer) field(profile, "folderCellHeightPx");
            contentHeight = Math.max(contentHeight, cellHeight * 2);
            if (content.getChildCount() > 0 && content.getChildAt(0).getLayoutParams() != null) {
                content.getChildAt(0).getLayoutParams().height = contentHeight;
            }
        }
        int height = folder.getPaddingTop() + folder.getPaddingBottom() + contentHeight + footerHeight;
        rawLp.width = width;
        rawLp.height = height;
        call(helper, "analyseXY", new Class<?>[]{dragLayerLpClass, int.class, int.class}, rawLp, footerHeight, contentHeight);
        folder.setPivotX(width / 2f);
        folder.setPivotY(height / 2f);
    }

    private void showFolder(Context launcher, ViewGroup folder) throws ReflectiveOperationException {
        Object info = field(folder, "mInfo");
        @SuppressWarnings("unchecked")
        List<?> contents = (List<?>) field(info, "contents");
        layoutFolder(launcher, folder, contents.isEmpty());

        setField(folder, "mIsOpen", true);
        setField(folder, "mState", 2);

        ViewGroup dragLayer = (ViewGroup) launcher.getClass().getMethod("getDragLayer").invoke(launcher);
        if (folder.getParent() == null) {
            int overviewId = launcher.getResources().getIdentifier("overview_panel", "id", launcher.getPackageName());
            View overview = overviewId != 0 ? dragLayer.findViewById(overviewId) : null;
            int index = overview != null ? dragLayer.indexOfChild(overview) : -1;
            if (index >= 0) dragLayer.addView(folder, index);
            else dragLayer.addView(folder);
        }
        Object dragController = field(folder, "mDragController");
        if (dragController != null) {
            try { call(dragController, "addDropTarget", new Class<?>[]{dropTargetClass}, folder); }
            catch (ReflectiveOperationException ignored) {}
        }
        try { callDeclared(folder, "addDragScroller", new Class<?>[0]); }
        catch (ReflectiveOperationException ignored) {}
        try {
            Object content = call(folder, "getContent");
            Object helperForScroll = call(folder, "getFolderHelper");
            if (content != null && helperForScroll != null) {
                call(helperForScroll, "initializeAutoScroll", new Class<?>[]{content.getClass()}, content);
            }
        } catch (ReflectiveOperationException ignored) {}

        Object activityContext = field(folder, "mActivityContext");
        call(activityContext, "setFolderOpened", new Class<?>[]{boolean.class}, true);
        call(activityContext, "setOpenedFolder", new Class<?>[]{folderClass}, folder);
        updateLauncherBackGesture(launcher, true);

        Object helper = call(folder, "getFolderHelper");
        try { call(helper, "setBackgroundBlurEnable", new Class<?>[]{boolean.class}, true); }
        catch (ReflectiveOperationException ignored) {}
        Object delegate = field(folder, "mLauncherDelegate");
        if (delegate != null) {
            try { call(delegate, "animateOpenFolder", new Class<?>[]{List.class}, Collections.emptyList()); }
            catch (ReflectiveOperationException ignored) {}
        }

        cancelAnimator(folder);
        folder.setAlpha(0f);
        folder.setScaleX(0.92f);
        folder.setScaleY(0.92f);
        View primary = getPrimaryElementLayout(launcher);
        List<Animator> anims = new ArrayList<>();
        anims.add(ObjectAnimator.ofFloat(folder, View.ALPHA, 0f, 1f));
        anims.add(ObjectAnimator.ofFloat(folder, View.SCALE_X, 0.92f, 1f));
        anims.add(ObjectAnimator.ofFloat(folder, View.SCALE_Y, 0.92f, 1f));
        if (primary != null) {
            primary.animate().cancel();
            if (primary.getWidth() > 0 && primary.getHeight() > 0) {
                primary.setPivotX(primary.getWidth() / 2f);
                primary.setPivotY(primary.getHeight() / 2f);
            }
            anims.add(ObjectAnimator.ofFloat(primary, View.ALPHA, primary.getAlpha(), 0f));
            anims.add(ObjectAnimator.ofFloat(primary, View.SCALE_X, primary.getScaleX(), 0.92f));
            anims.add(ObjectAnimator.ofFloat(primary, View.SCALE_Y, primary.getScaleY(), 0.92f));
        }
        AnimatorSet openAnim = new AnimatorSet();
        openAnim.playTogether(anims);
        openAnim.setDuration(220L);
        openAnim.setInterpolator(new DecelerateInterpolator());
        openAnim.addListener(new AnimatorListenerAdapter() {
            private boolean canceled;
            @Override public void onAnimationCancel(Animator animation) { canceled = true; }
            @Override public void onAnimationEnd(Animator animation) {
                if (runningAnimators.get(folder) == openAnim) runningAnimators.remove(folder);
                if (!canceled && primary != null && activeFolder(launcher) == folder) {
                    primary.setAlpha(0f);
                    primary.setVisibility(View.INVISIBLE);
                }
            }
        });
        runningAnimators.put(folder, openAnim);
        openAnim.start();
    }

    private void showAddDialog(Context launcher, ViewGroup folder) {
        boolean dark = (launcher.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        int fg = dark ? Color.WHITE : Color.BLACK;
        int muted = dark ? 0x99FFFFFF : 0x99000000;
        float density = launcher.getResources().getDisplayMetrics().density;
        int pad = Math.round(20 * density);

        LinearLayout root = new LinearLayout(launcher);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, Math.round(8 * density), pad, Math.round(4 * density));

        TextView status = new TextView(launcher);
        status.setText("加载中…");
        status.setTextColor(muted);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, Math.round(24 * density), 0, Math.round(24 * density));
        root.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ListView listView = new ListView(launcher);
        listView.setDivider(null);
        listView.setVisibility(View.GONE);
        root.addView(listView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.round(380 * density)));

        Set<String> selected = new LinkedHashSet<>();
        List<AppOption> allOptions = new ArrayList<>();
        Map<String, Bitmap> iconBitmaps = new HashMap<>();

        boolean privacySpace = Boolean.TRUE.equals(privacyModeByFolder.get(folder));
        AlertDialog dialog = new AlertDialog.Builder(launcher)
                .setTitle(privacySpace ? "添加隐私空间应用" : "添加隐藏应用")
                .setView(root)
                .setNegativeButton("取消", null)
                .setPositiveButton("添加", null)
                .create();

        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return allOptions.size(); }
            @Override public AppOption getItem(int position) { return allOptions.get(position); }
            @Override public long getItemId(int position) { return position; }

            @Override public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row;
                ImageView iconView;
                TextView titleView;
                CheckBox checkBox;
                if (convertView instanceof LinearLayout reused) {
                    row = reused;
                    iconView = (ImageView) row.getChildAt(0);
                    titleView = (TextView) row.getChildAt(1);
                    checkBox = (CheckBox) row.getChildAt(2);
                } else {
                    row = new LinearLayout(launcher);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    int vPad = Math.round(10 * density);
                    row.setPadding(Math.round(4 * density), vPad, Math.round(4 * density), vPad);
                    iconView = new ImageView(launcher);
                    iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    int iconPx = Math.round(38 * density);
                    row.addView(iconView, new LinearLayout.LayoutParams(iconPx, iconPx));
                    titleView = new TextView(launcher);
                    titleView.setTextColor(fg);
                    titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                    titleView.setSingleLine(true);
                    LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    textLp.setMarginStart(Math.round(12 * density));
                    textLp.setMarginEnd(Math.round(8 * density));
                    row.addView(titleView, textLp);
                    checkBox = new CheckBox(launcher);
                    checkBox.setClickable(false);
                    checkBox.setFocusable(false);
                    row.addView(checkBox, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                AppOption option = allOptions.get(position);
                titleView.setText(option.label);
                Bitmap bmp = iconBitmaps.get(option.pkg);
                if (bmp != null) iconView.setImageBitmap(bmp);
                else iconView.setImageDrawable(null);
                checkBox.setChecked(selected.contains(option.pkg));
                return row;
            }
        };
        listView.setAdapter(adapter);

        Runnable updatePositive = () -> {
            android.widget.Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (positive != null) {
                positive.setEnabled(!selected.isEmpty());
                positive.setText(selected.isEmpty() ? "添加" : "添加 (" + selected.size() + ")");
            }
        };

        Runnable renderOptions = () -> {
            adapter.notifyDataSetChanged();
            if (allOptions.isEmpty()) {
                status.setText("暂无可添加的应用");
                status.setVisibility(View.VISIBLE);
                listView.setVisibility(View.GONE);
            } else {
                status.setVisibility(View.GONE);
                listView.setVisibility(View.VISIBLE);
            }
        };

        listView.setOnItemClickListener((parent, view, position, id) -> {
            AppOption option = allOptions.get(position);
            if (!selected.remove(option.pkg)) selected.add(option.pkg);
            adapter.notifyDataSetChanged();
            updatePositive.run();
        });

        dialog.setOnShowListener(d -> {
            updatePositive.run();
            android.widget.Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (positive != null) {
                positive.setOnClickListener(v -> {
                    if (selected.isEmpty()) return;
                    try {
                        if (isUsingPrivacySpace(launcher)) {
                            PrivacySpaceStore.addPackages(launcher, loader, selected);
                        } else {
                            Bundle extras = new Bundle();
                            extras.putStringArrayList("packages", new ArrayList<>(selected));
                            Bundle res = launcher.getContentResolver().call(
                                    ModuleSettings.URI, "add_hidden_launcher_applications", null, extras);
                            if (res == null || !res.getBoolean("success")) throw new IllegalStateException("保存隐藏应用失败");
                        }
                        dialog.dismiss();
                        refreshFolder(launcher, folder);
                    } catch (RuntimeException error) {
                        log.accept("Cannot add hidden applications", error);
                        Toast.makeText(launcher, "添加失败：" + error.getMessage(), Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
        dialog.show();

        try {
            Object iconCache = getIconCache(launcher);
            runOnIconCacheWorker(iconCache, () -> {
                Boolean previousBypass = BYPASS_HIDDEN_FILTER.get();
                BYPASS_HIDDEN_FILTER.set(Boolean.TRUE);
                try {
                    Set<String> alreadyHidden = new HashSet<>(readHiddenPackages(launcher, isUsingPrivacySpace(launcher)));
                    Map<String, LauncherActivityInfo> activities = queryAllLaunchableByPackage(launcher);
                    Method getTitleAndIcon = iconCache.getClass().getMethod(
                            "getTitleAndIcon", itemInfoWithIconClass, LauncherActivityInfo.class, cacheLookupFlagClass);
                    Field bitmapField = itemInfoWithIconClass.getField("bitmap");
                    Field iconField = loader.loadClass("com.android.launcher3.icons.BitmapInfo").getField("icon");
                    Field titleField = itemInfoClass.getField("title");

                    List<AppOption> loaded = new ArrayList<>();
                    Map<String, Bitmap> loadedIcons = new HashMap<>();
                    for (Map.Entry<String, LauncherActivityInfo> entry : activities.entrySet()) {
                        String pkg = entry.getKey();
                        if (alreadyHidden.contains(pkg) || launcher.getPackageName().equals(pkg)) continue;
                        LauncherActivityInfo info = entry.getValue();
                        String label = info.getLabel() != null ? info.getLabel().toString() : pkg;
                        Bitmap iconBitmap = null;
                        try {
                            Object item = workspaceItemInfoClass.getDeclaredConstructor().newInstance();
                            setField(item, "itemType", 0);
                            setField(item, "user", info.getUser());
                            setField(item, "intent", makeLaunchIntent.invoke(null, info));
                            getTitleAndIcon.invoke(iconCache, item, info, defaultLookupFlag);
                            Object packBitmap = resolveIconPackBitmap(launcher, info.getActivityInfo(), info.getUser());
                            if (packBitmap != null) bitmapField.set(item, packBitmap);
                            Object cachedTitle = titleField.get(item);
                            if (cachedTitle instanceof CharSequence cs && cs.length() > 0) label = cs.toString();
                            Object bitmapInfo = bitmapField.get(item);
                            if (bitmapInfo != null) iconBitmap = (Bitmap) iconField.get(bitmapInfo);
                        } catch (ReflectiveOperationException | RuntimeException ignored) {}
                        loaded.add(new AppOption(pkg, label));
                        if (iconBitmap != null) loadedIcons.put(pkg, iconBitmap);
                    }
                    Collator collator = Collator.getInstance(launcher.getResources().getConfiguration().getLocales().get(0));
                    loaded.sort((a, b) -> {
                        int cmp = collator.compare(a.label, b.label);
                        return cmp != 0 ? cmp : a.pkg.compareTo(b.pkg);
                    });
                    main.post(() -> {
                        if (!dialog.isShowing()) return;
                        allOptions.clear();
                        allOptions.addAll(loaded);
                        iconBitmaps.clear();
                        iconBitmaps.putAll(loadedIcons);
                        renderOptions.run();
                    });
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log.accept("Cannot load launchable applications for hidden folder", error);
                    main.post(() -> {
                        if (!dialog.isShowing()) return;
                        status.setText("加载应用列表失败");
                        status.setVisibility(View.VISIBLE);
                    });
                } finally {
                    if (previousBypass == null) BYPASS_HIDDEN_FILTER.remove();
                    else BYPASS_HIDDEN_FILTER.set(previousBypass);
                }
            });
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot resolve IconCache for add hidden dialog", error);
            status.setText("加载应用列表失败");
            status.setVisibility(View.VISIBLE);
        }
    }

    private boolean hasPendingLegacyMigration(Context context) {
        try {
            Bundle bundle = context.getContentResolver().call(
                    ModuleSettings.URI, "get_legacy_hidden_launcher_applications", null, null);
            return bundle != null && bundle.getBoolean("hasPending", false);
        } catch (RuntimeException error) {
            log.accept("Cannot query legacy hidden apps migration state", error);
            return false;
        }
    }

    private boolean migrateLegacyHiddenAppsIfNeeded(Context launcher) {
        Bundle bundle = launcher.getContentResolver().call(
                ModuleSettings.URI, "get_legacy_hidden_launcher_applications", null, null);
        if (bundle == null || !bundle.getBoolean("hasPending", false)) {
            return false;
        }
        ArrayList<String> legacy = bundle.getStringArrayList("packages");
        if (legacy != null && !legacy.isEmpty()) {
            PrivacySpaceStore.mergeLegacyIntoPrivacySpace(launcher, loader, legacy);
        }
        Bundle completed = launcher.getContentResolver().call(
                ModuleSettings.URI, "complete_hidden_apps_migration", null, null);
        if (completed == null || !completed.getBoolean("success", false)) {
            throw new IllegalStateException("更新迁移状态失败");
        }
        return true;
    }

    private List<String> readHiddenPackages(Context context, boolean privacySpace) {
        if (privacySpace) {
            return PrivacySpaceStore.readOrderedPrimaryPackages(context, loader);
        }
        try {
            Bundle bundle = context.getContentResolver().call(
                    ModuleSettings.URI, "get_hidden_launcher_applications", null, null);
            ArrayList<String> list = bundle == null ? null : bundle.getStringArrayList("packages");
            return list == null ? Collections.emptyList() : list;
        } catch (RuntimeException error) {
            log.accept("Cannot query hidden launcher applications", error);
            return Collections.emptyList();
        }
    }

    private Map<String, LauncherActivityInfo> queryAllLaunchableByPackage(Context context) {
        LauncherApps launcherApps = context.getSystemService(LauncherApps.class);
        if (launcherApps == null) return Collections.emptyMap();
        Boolean previous = BYPASS_HIDDEN_FILTER.get();
        BYPASS_HIDDEN_FILTER.set(Boolean.TRUE);
        try {
            List<LauncherActivityInfo> list = launcherApps.getActivityList(null, Process.myUserHandle());
            Map<String, LauncherActivityInfo> map = new LinkedHashMap<>();
            if (list != null) {
                for (LauncherActivityInfo info : list) {
                    ComponentName cn = info.getComponentName();
                    if (cn != null) map.putIfAbsent(cn.getPackageName(), info);
                }
            }
            return map;
        } finally {
            if (previous == null) BYPASS_HIDDEN_FILTER.remove();
            else BYPASS_HIDDEN_FILTER.set(previous);
        }
    }

    private int readMainColor() {
        try { return (Integer) getMainColor.invoke(null); }
        catch (ReflectiveOperationException | RuntimeException ignored) { return Color.WHITE; }
    }

    void handleRemoveFolderContent(ViewGroup folder, Object[] items) {
        if (items == null || items.length == 0) return;
        try {
            Object info = field(folder, "mInfo");
            if (info == null) return;
            @SuppressWarnings("unchecked")
            List<Object> contents = (List<Object>) field(info, "contents");
            for (Object item : items) {
                contents.remove(item);
            }
            boolean suppressed = Boolean.TRUE.equals(field(folder, "mSuppressContentUpdate"));
            if (!suppressed) {
                setField(folder, "mItemsInvalidated", true);
                Object content = call(folder, "getContent");
                if (content != null) {
                    for (Object item : items) {
                        View view = (View) call(folder, "getViewForInfo", new Class<?>[]{itemInfoClass}, item);
                        if (view != null) {
                            call(content, "removeItem", new Class<?>[]{View.class}, view);
                        }
                    }
                }
                call(folder, "rearrangeChildren");
                call(folder, "updateTextViewFocus");
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot remove hidden folder content safely", error);
        }
    }

    void handleAddFolderContent(ViewGroup folder, Object itemInfo, int rank) {
        if (itemInfo == null) return;
        try {
            Object info = field(folder, "mInfo");
            if (info == null) return;
            @SuppressWarnings("unchecked")
            List<Object> contents = (List<Object>) field(info, "contents");
            contents.remove(itemInfo);
            int clamped = Math.max(0, Math.min(rank, contents.size()));
            itemContainerField.setInt(itemInfo, HIDDEN_FOLDER_ID);
            itemRankField.setInt(itemInfo, clamped);
            contents.add(clamped, itemInfo);
            boolean suppressed = Boolean.TRUE.equals(field(folder, "mSuppressContentUpdate"));
            if (!suppressed) {
                Object content = call(folder, "getContent");
                if (content != null && Boolean.TRUE.equals(call(content, "areViewsBound"))) {
                    call(content, "createAndAddViewForRank", new Class<?>[]{itemInfoClass, int.class}, itemInfo, clamped);
                }
                setField(folder, "mItemsInvalidated", true);
                call(folder, "updateTextViewFocus");
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot add hidden folder content safely", error);
        }
    }

    void handleDropCompleteForIcon(ViewGroup folder, Object dragObject) {
        if (dragObject == null) return;
        try {
            Object itemInfo = field(dragObject, "dragInfo");
            if (itemInfo == null) return;
            Object info = field(folder, "mInfo");
            if (info == null) return;
            @SuppressWarnings("unchecked")
            List<Object> contents = (List<Object>) field(info, "contents");
            if (!contents.contains(itemInfo)) {
                int rank = itemRankField.getInt(itemInfo);
                int clamped = Math.max(0, Math.min(rank, contents.size()));
                itemContainerField.setInt(itemInfo, HIDDEN_FOLDER_ID);
                contents.add(clamped, itemInfo);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot restore hidden folder item on drop cancel", error);
        }
    }

    void persistOrder(ViewGroup folder) {
        try {
            Context context = folder.getContext();
            Object info = field(folder, "mInfo");
            if (info == null) return;
            @SuppressWarnings("unchecked")
            List<Object> contents = (List<Object>) field(info, "contents");

            setField(folder, "mItemsInvalidated", true);
            @SuppressWarnings("unchecked")
            List<View> iconViews = (List<View>) call(folder, "getIconsInReadingOrder");
            List<Object> orderedItems = new ArrayList<>();
            if (iconViews != null && !iconViews.isEmpty()) {
                for (View view : iconViews) {
                    Object tag = view != null ? view.getTag() : null;
                    if (tag != null && itemInfoClass.isInstance(tag) && !orderedItems.contains(tag)) {
                        orderedItems.add(tag);
                    }
                }
            }
            if (orderedItems.isEmpty()) {
                orderedItems.addAll(contents);
            } else {
                for (Object existing : contents) {
                    if (existing != null && !orderedItems.contains(existing)) {
                        orderedItems.add(existing);
                    }
                }
                contents.clear();
                contents.addAll(orderedItems);
            }

            ArrayList<String> orderedPackages = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < orderedItems.size(); i++) {
                Object item = orderedItems.get(i);
                itemContainerField.setInt(item, HIDDEN_FOLDER_ID);
                itemRankField.setInt(item, i);
                ComponentName cn = (ComponentName) getTargetComponent.invoke(item);
                if (cn != null && seen.add(cn.getPackageName())) {
                    orderedPackages.add(cn.getPackageName());
                }
            }
            if (orderedPackages.isEmpty()) return;

            Object iconCache = getIconCache(context);
            runOnIconCacheWorker(iconCache, () -> {
                try {
                    if (isUsingPrivacySpace(context)) {
                        PrivacySpaceStore.reorderPrimaryPackages(context, loader, orderedPackages);
                    } else {
                        Bundle extras = new Bundle();
                        extras.putStringArrayList("packages", orderedPackages);
                        context.getContentResolver().call(
                                ModuleSettings.URI, "reorder_hidden_launcher_applications", null, extras);
                    }
                } catch (RuntimeException error) {
                    log.accept("Cannot persist hidden applications order", error);
                }
            });
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot extract hidden applications order after drag", error);
        }
    }

    void handleDragExit(ViewGroup folder) {
        cancelDragAlarms(folder);
        try {
            int dir = (Integer) field(folder, "mScrollHintDir");
            if (dir != -1) {
                Object content = call(folder, "getContent");
                if (content != null) {
                    call(content, "clearScrollHint");
                }
                setField(folder, "mScrollHintDir", -1);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
    }

    private void cancelDragAlarms(ViewGroup folder) {
        String[] alarmFields = {"mReorderAlarm", "mOnExitAlarm", "mOnScrollHintAlarm", "mScrollPauseAlarm"};
        for (String name : alarmFields) {
            try {
                Object alarm = field(folder, name);
                if (alarm != null) call(alarm, "cancelAlarm");
            } catch (ReflectiveOperationException | RuntimeException ignored) {}
        }
    }

    private void cancelAnimator(View folder) {
        Animator anim = runningAnimators.remove(folder);
        if (anim != null) anim.cancel();
    }

    private static int withAlpha(int color, float factor) {
        int alpha = Math.round(Color.alpha(color) * factor);
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    private static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(name);
    }

    private static Object field(Object obj, String name) throws ReflectiveOperationException {
        return findField(obj.getClass(), name).get(obj);
    }

    private static void setField(Object obj, String name, Object value) throws ReflectiveOperationException {
        findField(obj.getClass(), name).set(obj, value);
    }

    private static Object call(Object obj, String name) throws ReflectiveOperationException {
        return call(obj, name, new Class<?>[0]);
    }

    private static Object call(Object obj, String name, Class<?>[] types, Object... args) throws ReflectiveOperationException {
        Method m = obj.getClass().getMethod(name, types);
        m.setAccessible(true);
        return m.invoke(obj, args);
    }

    private static Object callDeclared(Object obj, String name, Class<?>[] types, Object... args) throws ReflectiveOperationException {
        for (Class<?> c = obj.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, types);
                m.setAccessible(true);
                return m.invoke(obj, args);
            } catch (NoSuchMethodException ignored) {}
        }
        throw new NoSuchMethodException(name);
    }

    private record AppOption(String pkg, String label) {}

    /** Custom-drawn "添加" capsule button aligned to the top-right corner of the folder header. */
    private static final class AddButtonView extends View {
        private static final String LABEL = "添加";
        private final TextView titleSync;
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF pill = new RectF();
        private final float hPad, vPad, minHeight;
        private int mainColor = Color.WHITE;

        AddButtonView(Context context, TextView titleSync) {
            super(context);
            this.titleSync = titleSync;
            float density = context.getResources().getDisplayMetrics().density;
            hPad = 12f * density;
            vPad = 6f * density;
            minHeight = 30f * density;
            textPaint.setTextSize(TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP, 13f, context.getResources().getDisplayMetrics()));
            textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            textPaint.setTextAlign(Paint.Align.CENTER);
            setClickable(true);
            setFocusable(true);
            setContentDescription("添加隐藏应用");
        }

        void setMainColor(int color) {
            mainColor = color;
            invalidate();
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            float textWidth = textPaint.measureText(LABEL);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float textHeight = fm.descent - fm.ascent;
            int w = Math.round(textWidth + hPad * 2f);
            int h = Math.round(Math.max(minHeight, textHeight + vPad * 2f));
            setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec));
        }

        @Override protected void onDraw(Canvas canvas) {
            int color = titleSync != null ? titleSync.getCurrentTextColor() : mainColor;
            boolean lightText = (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) >= 128;
            int baseAlpha = isPressed() ? (lightText ? 0x45 : 0x33) : (lightText ? 0x29 : 0x1A);
            bgPaint.setColor(lightText ? Color.argb(baseAlpha, 255, 255, 255) : Color.argb(baseAlpha, 0, 0, 0));
            textPaint.setColor(color);
            pill.set(0f, 0f, getWidth(), getHeight());
            float radius = getHeight() / 2f;
            canvas.drawRoundRect(pill, radius, radius, bgPaint);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float baseline = getHeight() / 2f - (fm.ascent + fm.descent) / 2f;
            canvas.drawText(LABEL, getWidth() / 2f, baseline, textPaint);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            boolean handled = super.onTouchEvent(event);
            invalidate();
            return handled;
        }
    }
}
