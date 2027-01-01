package dev.rikumi.flymemod;

import android.content.res.Resources;
import android.graphics.Insets;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowInsets;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;

/**
 * Adapts Control Center edit mode to bottom system window insets (navigation bar / gesture pill / cutout):
 * - Shifts the bottom-left menu button and bottom-right add button (in QSPageFooter) upward.
 * - Adds bottom inset to the add-panel (TileWidgetLayoutContainer) bottom padding so bottom tiles remain clear.
 */
final class EditModeInsetsHooks {
    private static final String FOOTER = "com.flyme.systemui.controlcenter.qs.QSPageFooter";
    private static final String PANEL = "com.flyme.systemui.controlcenter.phone.MzQSPanel";
    private static final String CONTAINER = "com.flyme.systemui.controlcenter.phone.MzQSContainerImpl";
    private static final String CUSTOMIZER = "com.flyme.systemui.controlcenter.qs.customize.MzQSCustomizer";
    private static final String EDIT_GRID = "com.flyme.systemui.controlcenter.qs.customize.TileWidgetLayoutContainer";

    private final BiConsumer<String, Throwable> log;
    private final Class<?> containerClass, customizerClass, shadeInteractorClass;
    private final Field panelFooterField, customizerContainerField, customizerNavHeightField;
    private final Method dependencyGet, isClassicsMode, flowGetValue;
    private final String editGridUpdateMethod;
    private final Set<View> boundFooters = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<View> boundCustomizers = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<View> modifiedGrids = Collections.newSetFromMap(new WeakHashMap<>());
    private int minBottomPaddingId = -1;
    private int mbackTopMarginId = -1;
    private int legacyTopMarginId = -1;

    EditModeInsetsHooks(ClassLoader loader, BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        this.log = log;
        containerClass = loader.loadClass(CONTAINER);
        customizerClass = loader.loadClass(CUSTOMIZER);
        shadeInteractorClass = loader.loadClass("com.android.systemui.shade.domain.interactor.ShadeInteractor");
        dependencyGet = loader.loadClass("com.android.systemui.Dependency").getMethod("get", Class.class);
        isClassicsMode = shadeInteractorClass.getMethod("isClassicsMode");
        flowGetValue = loader.loadClass("kotlinx.coroutines.flow.StateFlow").getMethod("getValue");
        panelFooterField = loader.loadClass(PANEL).getField("mFooter");
        customizerContainerField = customizerClass.getField("mTileEditContainer");
        customizerNavHeightField = customizerClass.getField("mNavigationBarBottomHeight");
        loader.loadClass(FOOTER).getDeclaredMethod("onAttachedToWindow");
        editGridUpdateMethod = StepOsCompat.declaredMethod(
                loader.loadClass(EDIT_GRID), "updateResourceInternal", "updateResource").getName();
    }

    private boolean isCombinedMode() {
        try {
            Object interactor = dependencyGet.invoke(null, shadeInteractorClass);
            if (interactor == null) return false;
            Object flow = isClassicsMode.invoke(interactor);
            return flow != null && Boolean.TRUE.equals(flowGetValue.invoke(flow));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    void install(ClassLoader loader, SignalHooks.Installer installer, java.util.function.Consumer<Method> deoptimize)
            throws ReflectiveOperationException {
        installer.hook(FOOTER, "onAttachedToWindow", chain -> {
            Object result = chain.proceed();
            View footer = (View) chain.getThisObject();
            bindFooter(footer);
            applyFooterInset(footer, null);
            return result;
        });
        installer.hook(FOOTER, "updateResources", chain -> {
            Object result = chain.proceed();
            applyFooterInset((View) chain.getThisObject(), null);
            return result;
        });
        installer.hook(PANEL, "updateFooterStatus", chain -> {
            Object result = chain.proceed();
            View footer = (View) panelFooterField.get(chain.getThisObject());
            if (footer != null) {
                bindFooter(footer);
                applyFooterInset(footer, null);
            }
            return result;
        }, boolean.class);
        installer.hook(PANEL, "setFooterEditModeTopMargin", chain -> {
            Object result = chain.proceed();
            View footer = (View) panelFooterField.get(chain.getThisObject());
            if (footer != null) {
                bindFooter(footer);
                applyFooterInset(footer, null);
            }
            return result;
        }, int.class);

        installer.hook(CUSTOMIZER, "onFinishInflate", chain -> {
            Object result = chain.proceed();
            View customizer = (View) chain.getThisObject();
            bindCustomizer(customizer);
            applyCustomizerPadding(customizer, null, -1);
            return result;
        });
        installer.hook(CUSTOMIZER, "onApplyShadeWindowInsets", chain -> {
            View customizer = (View) chain.getThisObject();
            WindowInsets insets = (WindowInsets) chain.getArg(0);
            bindCustomizer(customizer);
            if (!isCombinedMode()) {
                restoreCustomizerPaddingIfModified(customizer);
                return chain.proceed();
            }
            applyCustomizerPadding(customizer, insets, -1);
            return insets;
        }, WindowInsets.class);
        installer.hook(CUSTOMIZER, "onNavigationBarBottomHeightChanged", chain -> {
            View customizer = (View) chain.getThisObject();
            if (!isCombinedMode()) {
                restoreCustomizerPaddingIfModified(customizer);
                return chain.proceed();
            }
            int rawHeight = (Integer) chain.getArg(0);
            applyCustomizerPadding(customizer, null, rawHeight);
            return null;
        }, int.class);
        installer.hook(CUSTOMIZER, "updateResources", chain -> {
            Object result = chain.proceed();
            applyCustomizerPadding((View) chain.getThisObject(), null, -1);
            return result;
        });
        installer.hook(EDIT_GRID, editGridUpdateMethod, chain -> {
            Object result = chain.proceed();
            View grid = (View) chain.getThisObject();
            View customizer = findAncestor(grid, customizerClass);
            if (customizer != null) applyCustomizerPadding(customizer, null, -1);
            return result;
        });
        // Re-evaluate edit-mode bottom insets when MzQSContainerImpl updates its top padding or scale.
        installer.hook(CONTAINER, "setPadding", chain -> {
            Object result = chain.proceed();
            View container = (View) chain.getThisObject();
            refreshDescendants(container);
            return result;
        }, int.class);
        deoptimize.accept(customizerClass.getDeclaredMethod("onApplyShadeWindowInsets", WindowInsets.class));
        deoptimize.accept(customizerClass.getDeclaredMethod("onNavigationBarBottomHeightChanged", int.class));
    }

    private void refreshDescendants(View container) {
        if (!(container instanceof ViewGroup group)) return;
        for (View footer : boundFooters) {
            if (footer != null && isDescendantOf(footer, group)) applyFooterInset(footer, null);
        }
        for (View customizer : boundCustomizers) {
            if (customizer != null && isDescendantOf(customizer, group)) applyCustomizerPadding(customizer, null, -1);
        }
    }

    private void bindFooter(View footer) {
        if (!boundFooters.add(footer)) return;
        footer.setOnApplyWindowInsetsListener((view, insets) -> {
            applyFooterInset(view, insets);
            return insets;
        });
        footer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (t != ot || b != ob || l != ol || r != or) applyFooterInset(v, null);
        });
    }

    private void bindCustomizer(View customizer) {
        if (!boundCustomizers.add(customizer)) return;
        customizer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (t != ot || b != ob) applyCustomizerPadding(v, null, -1);
        });
    }

    private void applyFooterInset(View footer, WindowInsets insets) {
        if (footer == null) return;
        if (!isCombinedMode()) {
            if (Math.abs(footer.getTranslationY()) > 0.5f) {
                footer.setTranslationY(0f);
            }
            return;
        }
        try {
            int bottomInset = readBottomInset(footer, insets);
            View container = findAncestor(footer, containerClass);
            float scaleY = container != null && container.getScaleY() > 0.1f ? container.getScaleY() : 1f;
            float shift = bottomInset / scaleY;

            // If MzQSPanelController already reduced topMargin in legacy 3-button mode, account for the pre-applied lift.
            int topMargin = footer.getLayoutParams() instanceof ViewGroup.MarginLayoutParams lp ? lp.topMargin : 0;
            int mbackTop = dimen(footer.getResources(), "qs_panel_footer_margin_top_mback", true);
            int legacyTop = dimen(footer.getResources(), "qs_panel_footer_margin_top_legacy", false);
            if (mbackTop > legacyTop && legacyTop > 0 && topMargin <= legacyTop + 2) {
                float alreadyLifted = mbackTop - topMargin;
                shift = Math.max(0f, shift - alreadyLifted);
            }

            // Ensure buttons do not sink into the bottom inset when MzQSContainerImpl is scaled up.
            if (container != null && scaleY > 1.001f && footer.getHeight() > 0 && footer.isShown()) {
                int[] loc = new int[2];
                footer.getLocationInWindow(loc);
                float currentVisualBottom = loc[1] + footer.getHeight() * scaleY;
                float unshiftedVisualBottom = currentVisualBottom - footer.getTranslationY() * scaleY;
                View root = footer.getRootView();
                int windowHeight = root != null ? root.getHeight() : 0;
                if (windowHeight > 0) {
                    float safeBottom = windowHeight - bottomInset;
                    float needed = (unshiftedVisualBottom - safeBottom) / scaleY;
                    if (needed > shift) shift = needed;
                }
            }

            float targetTranslationY = -Math.max(0f, shift);
            if (Math.abs(footer.getTranslationY() - targetTranslationY) > 0.5f) {
                footer.setTranslationY(targetTranslationY);
            }
        } catch (RuntimeException error) {
            log.accept("Cannot apply bottom inset to QS edit footer", error);
        }
    }

    private void restoreCustomizerPaddingIfModified(View customizer) {
        if (customizer == null) return;
        try {
            View grid = (View) customizerContainerField.get(customizer);
            if (grid == null || !modifiedGrids.remove(grid)) return;
            int minBottom = minBottomPadding(customizer.getResources());
            if (grid.getPaddingBottom() != minBottom) {
                grid.setPaddingRelative(grid.getPaddingStart(), grid.getPaddingTop(), grid.getPaddingEnd(), minBottom);
                grid.requestLayout();
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
    }

    private void applyCustomizerPadding(View customizer, WindowInsets insets, int explicitNavHeight) {
        if (customizer == null) return;
        if (!isCombinedMode()) {
            restoreCustomizerPaddingIfModified(customizer);
            return;
        }
        try {
            View grid = (View) customizerContainerField.get(customizer);
            if (grid == null) return;
            int insetBottom = readBottomInset(customizer, insets);
            if (explicitNavHeight > insetBottom) insetBottom = explicitNavHeight;
            customizerNavHeightField.setInt(customizer, insetBottom);

            int minBottom = minBottomPadding(customizer.getResources());
            View container = findAncestor(customizer, containerClass);
            float scaleY = container != null && container.getScaleY() > 0.1f ? container.getScaleY() : 1f;
            float overflowBottom = 0f;
            if (container != null && scaleY > 1.001f && container.getHeight() > 0) {
                overflowBottom = Math.max(0f, (container.getHeight() - container.getPaddingTop()) * (scaleY - 1f));
            }
            int extraBottom = Math.round((insetBottom + overflowBottom) / scaleY);
            int targetBottom = minBottom + extraBottom;
            // Preserve the true paddingTop (stock code erroneously passed grid.getTop()).
            int padStart = grid.getPaddingStart();
            int padTop = grid.getPaddingTop();
            int padEnd = grid.getPaddingEnd();
            modifiedGrids.add(grid);
            if (grid.getPaddingBottom() != targetBottom) {
                grid.setPaddingRelative(padStart, padTop, padEnd, targetBottom);
                grid.requestLayout();
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            log.accept("Cannot apply bottom inset to QS add panel", error);
        }
    }

    static int readBottomInset(View view, WindowInsets insets) {
        WindowInsets wi = insets != null ? insets : (view != null ? view.getRootWindowInsets() : null);
        if (wi == null) return 0;
        if (Build.VERSION.SDK_INT >= 30) {
            Insets nav = wi.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars());
            Insets cutout = wi.getInsets(WindowInsets.Type.displayCutout());
            return Math.max(0, Math.max(nav.bottom, cutout.bottom));
        }
        @SuppressWarnings("deprecation")
        int stable = wi.getStableInsetBottom();
        return Math.max(0, stable);
    }

    private int minBottomPadding(Resources res) {
        int id = minBottomPaddingId;
        if (id < 0) {
            id = res.getIdentifier("qs_panel_editor_padding_bottom_min", "dimen", "com.android.systemui");
            minBottomPaddingId = id;
        }
        return id == 0 ? Math.round(24f * res.getDisplayMetrics().density) : res.getDimensionPixelSize(id);
    }

    private int dimen(Resources res, String name, boolean isMback) {
        int id = isMback ? mbackTopMarginId : legacyTopMarginId;
        if (id < 0) {
            id = res.getIdentifier(name, "dimen", "com.android.systemui");
            if (isMback) mbackTopMarginId = id;
            else legacyTopMarginId = id;
        }
        return id == 0 ? 0 : res.getDimensionPixelSize(id);
    }

    private static View findAncestor(View view, Class<?> targetClass) {
        for (ViewParent parent = view.getParent(); parent instanceof View v; parent = v.getParent()) {
            if (targetClass.isInstance(v)) return v;
        }
        return null;
    }

    private static boolean isDescendantOf(View view, ViewGroup ancestor) {
        for (ViewParent parent = view.getParent(); parent instanceof View v; parent = v.getParent()) {
            if (v == ancestor) return true;
        }
        return false;
    }
}
