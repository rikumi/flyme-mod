package dev.rikumi.flymemod;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

final class LauncherIconLabelGapHooks {
    private static final String BUBBLE_TEXT_VIEW = "com.android.launcher3.BubbleTextView";
    private static final String FLYME_BUBBLE_TEXT_VIEW = "com.meizu.flyme.launcher.bubbletextview.FlymeAppBubbleTextView";
    private static final String FOLDER_ICON = "com.android.launcher3.folder.FolderIcon";
    private static final String FOLDER_ICON_HELPER = "com.meizu.flyme.launcher.folder.MzFolderIconHelper";
    private static final String ACTIVITY_CONTEXT = "com.android.launcher3.views.ActivityContext";
    private static final String FOLDER_INFO = "com.android.launcher3.model.data.FolderInfo";

    private final Class<?> bubbleTextViewClass;
    private final Class<?> flymeBubbleTextViewClass;
    private final Class<?> folderIconClass;
    private final Class<?> folderIconHelperClass;
    private final Class<?> activityContextClass;
    private final Class<?> folderInfoClass;
    private final Field displayField;
    private final Field layoutHorizontalField;
    private final Field isFolderNameField;
    private final Field isBigFolderPreviewIconField;
    private final Field folderNameField;
    private final Field helperFolderIconField;
    private final Field helperFolderNameField;
    private final Consumer<Context> settings;
    private final BooleanSupplier enabled;
    private final IntSupplier gapDp;
    private final BiConsumer<String, Throwable> log;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<TextView, Integer> iconBasePaddings = new WeakHashMap<>();
    private final Map<View, FolderState> folderStates = new WeakHashMap<>();
    private final ThreadLocal<Boolean> updating = ThreadLocal.withInitial(() -> Boolean.FALSE);

    LauncherIconLabelGapHooks(ClassLoader loader, Consumer<Context> settings, BooleanSupplier enabled,
            IntSupplier gapDp, BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.settings = settings;
        this.enabled = enabled;
        this.gapDp = gapDp;
        this.log = log;
        bubbleTextViewClass = loader.loadClass(BUBBLE_TEXT_VIEW);
        displayField = declaredField(bubbleTextViewClass, "mDisplay");
        layoutHorizontalField = declaredField(bubbleTextViewClass, "mLayoutHorizontal");
        flymeBubbleTextViewClass = optionalClass(loader, FLYME_BUBBLE_TEXT_VIEW);
        isFolderNameField = flymeBubbleTextViewClass == null ? null : optionalField(flymeBubbleTextViewClass, "mIsFolderName");
        isBigFolderPreviewIconField = flymeBubbleTextViewClass == null ? null : optionalField(flymeBubbleTextViewClass, "isBigFolderPreviewIcon");
        folderIconClass = loader.loadClass(FOLDER_ICON);
        folderNameField = declaredField(folderIconClass, "mFolderName");
        activityContextClass = loader.loadClass(ACTIVITY_CONTEXT);
        folderInfoClass = loader.loadClass(FOLDER_INFO);
        folderIconHelperClass = optionalClass(loader, FOLDER_ICON_HELPER);
        helperFolderIconField = folderIconHelperClass == null ? null : optionalField(folderIconHelperClass, "mFolderIcon");
        helperFolderNameField = folderIconHelperClass == null ? null : optionalField(folderIconHelperClass, "mFolderName");
    }

    void install(SignalHooks.Installer installer, Consumer<Method> deoptimize) throws ReflectiveOperationException {
        installer.hook(TextView.class.getName(), "setCompoundDrawablePadding", chain -> {
            if (Boolean.TRUE.equals(updating.get())) return chain.proceed();
            Object self = chain.getThisObject();
            if (!(self instanceof TextView) || !bubbleTextViewClass.isInstance(self)) {
                return chain.proceed();
            }
            TextView view = (TextView) self;
            settings.accept(view.getContext());
            if (!isEligibleIcon(view)) {
                synchronized (iconBasePaddings) {
                    iconBasePaddings.remove(view);
                }
                return chain.proceed();
            }
            int base = (Integer) chain.getArg(0);
            synchronized (iconBasePaddings) {
                iconBasePaddings.put(view, base);
            }
            int extra = extraPx(view.getContext());
            if (extra == 0) return chain.proceed();
            updating.set(Boolean.TRUE);
            try {
                return chain.proceed(new Object[]{base + extra});
            } finally {
                updating.set(Boolean.FALSE);
            }
        }, int.class);

        if (flymeBubbleTextViewClass != null) {
            if (hasDeclaredMethod(flymeBubbleTextViewClass, "setFolderName", boolean.class)) {
                installer.hook(FLYME_BUBBLE_TEXT_VIEW, "setFolderName", chain -> {
                    Object result = chain.proceed();
                    if (Boolean.TRUE.equals(chain.getArg(0)) && chain.getThisObject() instanceof TextView) {
                        untrackAndRestore((TextView) chain.getThisObject());
                    }
                    return result;
                }, boolean.class);
            }
            if (hasDeclaredMethod(flymeBubbleTextViewClass, "setBigFolderPreviewIcon", boolean.class)) {
                installer.hook(FLYME_BUBBLE_TEXT_VIEW, "setBigFolderPreviewIcon", chain -> {
                    Object result = chain.proceed();
                    if (Boolean.TRUE.equals(chain.getArg(0)) && chain.getThisObject() instanceof TextView) {
                        untrackAndRestore((TextView) chain.getThisObject());
                    }
                    return result;
                }, boolean.class);
            }
        }

        installer.hook(FOLDER_ICON, "inflateIcon", chain -> {
            Object result = chain.proceed();
            if (result instanceof View) {
                View folderIcon = (View) result;
                settings.accept(folderIcon.getContext());
                captureAndApplyFolder(folderIcon, folderNameView(folderIcon));
            }
            return result;
        }, int.class, activityContextClass, ViewGroup.class, folderInfoClass);

        installer.hook(FOLDER_ICON, "updateFolderNameLocation", chain -> {
            Object result = chain.proceed();
            if (chain.getThisObject() instanceof View) {
                View folderIcon = (View) chain.getThisObject();
                settings.accept(folderIcon.getContext());
                captureAndApplyFolder(folderIcon, folderNameView(folderIcon));
            }
            return result;
        });

        if (hasDeclaredMethod(folderIconClass, "getCompoundDrawablePaddingFlyme")) {
            installer.hook(FOLDER_ICON, "getCompoundDrawablePaddingFlyme", chain -> {
                Object result = chain.proceed();
                if (!(result instanceof Integer) || !(chain.getThisObject() instanceof View)) return result;
                View folderIcon = (View) chain.getThisObject();
                settings.accept(folderIcon.getContext());
                int extra = extraPx(folderIcon.getContext());
                return extra == 0 ? result : (Integer) result + extra;
            });
        }

        if (folderIconHelperClass != null && helperFolderIconField != null && helperFolderNameField != null
                && hasDeclaredMethod(folderIconHelperClass, "resetSize", int.class, int.class, int.class)) {
            installer.hook(FOLDER_ICON_HELPER, "resetSize", chain -> {
                Object result = chain.proceed();
                Object helper = chain.getThisObject();
                Object folderIconObj = helperFolderIconField.get(helper);
                Object folderNameObj = helperFolderNameField.get(helper);
                if (folderIconObj instanceof View && folderNameObj instanceof View) {
                    View folderIcon = (View) folderIconObj;
                    settings.accept(folderIcon.getContext());
                    captureAndApplyFolder(folderIcon, (View) folderNameObj);
                }
                return result;
            }, int.class, int.class, int.class);
        }

        deoptimizeNamed(deoptimize, folderIconClass, "inflateIcon", "inflateFolderAndIcon",
                "updateFolderNameLocation", "getCompoundDrawablePaddingFlyme");
        if (folderIconHelperClass != null) {
            deoptimizeNamed(deoptimize, folderIconHelperClass, "resetSize");
        }
    }

    void refresh() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            refreshOnMain();
        } else {
            mainHandler.post(this::refreshOnMain);
        }
    }

    private void refreshOnMain() {
        ArrayList<Map.Entry<TextView, Integer>> icons;
        synchronized (iconBasePaddings) {
            icons = new ArrayList<>(iconBasePaddings.entrySet());
        }
        for (Map.Entry<TextView, Integer> entry : icons) {
            TextView view = entry.getKey();
            Integer baseObj = entry.getValue();
            if (view == null || baseObj == null) continue;
            int base = baseObj;
            boolean eligible = isEligibleIcon(view);
            int target = eligible ? base + extraPx(view.getContext()) : base;
            if (!eligible) {
                synchronized (iconBasePaddings) {
                    iconBasePaddings.remove(view);
                }
            }
            if (view.getCompoundDrawablePadding() != target) {
                applyIconPadding(view, target);
            }
        }

        ArrayList<Map.Entry<View, FolderState>> folders;
        synchronized (folderStates) {
            folders = new ArrayList<>(folderStates.entrySet());
        }
        for (Map.Entry<View, FolderState> entry : folders) {
            View folderIcon = entry.getKey();
            FolderState state = entry.getValue();
            if (folderIcon == null || state == null) continue;
            View folderName = state.folderName.get();
            if (folderName == null) continue;
            applyFolderMargin(folderIcon, folderName, state.baseTopMargin);
        }
    }

    private void untrackAndRestore(TextView view) {
        Integer base;
        synchronized (iconBasePaddings) {
            base = iconBasePaddings.remove(view);
        }
        if (base != null && view.getCompoundDrawablePadding() != base) {
            applyIconPadding(view, base);
        }
    }

    private void applyIconPadding(TextView view, int paddingPx) {
        updating.set(Boolean.TRUE);
        try {
            view.setCompoundDrawablePadding(paddingPx);
            view.requestLayout();
        } catch (RuntimeException error) {
            log.accept("Cannot update launcher icon label gap", error);
        } finally {
            updating.set(Boolean.FALSE);
        }
    }

    private void captureAndApplyFolder(View folderIcon, View folderName) {
        if (folderIcon == null || folderName == null) return;
        ViewGroup.LayoutParams rawLp = folderName.getLayoutParams();
        if (!(rawLp instanceof ViewGroup.MarginLayoutParams)) return;
        int baseTopMargin = ((ViewGroup.MarginLayoutParams) rawLp).topMargin;
        synchronized (folderStates) {
            folderStates.put(folderIcon, new FolderState(folderName, baseTopMargin));
        }
        applyFolderMargin(folderIcon, folderName, baseTopMargin);
    }

    private void applyFolderMargin(View folderIcon, View folderName, int baseTopMargin) {
        ViewGroup.LayoutParams rawLp = folderName.getLayoutParams();
        if (!(rawLp instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) rawLp;
        int extra = extraPx(folderIcon.getContext());
        int target = baseTopMargin + extra;
        if (extra > 0 && folderIcon instanceof ViewGroup) {
            ((ViewGroup) folderIcon).setClipChildren(false);
        }
        if (lp.topMargin != target) {
            lp.topMargin = target;
            folderName.setLayoutParams(lp);
            folderIcon.requestLayout();
        }
    }

    private View folderNameView(View folderIcon) {
        try {
            Object value = folderNameField.get(folderIcon);
            return value instanceof View ? (View) value : null;
        } catch (IllegalAccessException error) {
            log.accept("Cannot read folder icon title view", error);
            return null;
        }
    }

    private boolean isEligibleIcon(TextView view) {
        try {
            if (layoutHorizontalField.getBoolean(view)) return false;
            int display = displayField.getInt(view);
            if (display != 0 && display != 1 && display != 2 && display != 8 && display != 9) {
                return false;
            }
            ViewParent parent = view.getParent();
            if (parent != null && folderIconClass.isInstance(parent)) return false;
            if (flymeBubbleTextViewClass != null && flymeBubbleTextViewClass.isInstance(view)) {
                if (isFolderNameField != null && isFolderNameField.getBoolean(view)) return false;
                if (isBigFolderPreviewIconField != null && isBigFolderPreviewIconField.getBoolean(view)) return false;
            }
            return true;
        } catch (IllegalAccessException error) {
            return false;
        }
    }

    private int extraPx(Context context) {
        if (!enabled.getAsBoolean() || context == null) return 0;
        int dp = ModuleSettings.launcherIconLabelGapDp(gapDp.getAsInt());
        if (dp <= 0) return 0;
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    private static Field declaredField(Class<?> type, String name) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Field optionalField(Class<?> type, String name) {
        try {
            return declaredField(type, name);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private static Class<?> optionalClass(ClassLoader loader, String name) {
        try {
            return loader.loadClass(name);
        } catch (ClassNotFoundException ignored) {
            return null;
        }
    }

    private static boolean hasDeclaredMethod(Class<?> type, String name, Class<?>... parameterTypes) {
        try {
            type.getDeclaredMethod(name, parameterTypes);
            return true;
        } catch (NoSuchMethodException ignored) {
            return false;
        }
    }

    private static void deoptimizeNamed(Consumer<Method> deoptimize, Class<?> type, String... names) {
        for (Method method : type.getDeclaredMethods()) {
            for (String name : names) {
                if (method.getName().equals(name)) {
                    deoptimize.accept(method);
                    break;
                }
            }
        }
    }

    private static final class FolderState {
        final WeakReference<View> folderName;
        final int baseTopMargin;

        FolderState(View folderName, int baseTopMargin) {
            this.folderName = new WeakReference<>(folderName);
            this.baseTopMargin = baseTopMargin;
        }
    }
}
