package dev.rikumi.flymemod;

import android.content.Context;
import android.graphics.PointF;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Compensates for the initial drag distance consumed by FlymeLauncher's StatusBarTouchController
 * (before exceeding 2x touch slop and transferring input focus via FLAG_SLIPPERY) so pulling down
 * the control center from the home screen matches the vertical follow-finger travel of pulling
 * down directly from the status bar.
 */
final class LauncherPullDownOffsetHooks {
    private static final String LAUNCHER_CTRL =
            "com.android.launcher3.uioverrides.touchcontrollers.StatusBarTouchController";
    private static final String PROXY_BINDER = "com.android.systemui.recents.LauncherProxyService$1";
    private static final String PANEL = "com.android.systemui.shade.NotificationPanelViewController";
    private static final String CENTER = "com.flyme.systemui.controlcenter.phone.CenterController";
    private static final int LAUNCHER_DOWN_Y_FLAG = 0x40000000;
    private static final long TRANSFER_TIMEOUT_MS = 800L;

    private LauncherPullDownOffsetHooks() {}

    static void installLauncher(ClassLoader loader, SignalHooks.Installer installer,
                                Consumer<Method> deoptimize, BiConsumer<String, Throwable> log)
            throws ReflectiveOperationException {
        Class<?> ctrlClass = loader.loadClass(LAUNCHER_CTRL);
        Field downEventsField = field(ctrlClass, "mDownEvents");
        for (Method m : ctrlClass.getDeclaredMethods()) {
            if (m.getName().equals("onControllerInterceptTouchEvent")
                    || m.getName().equals("dispatchTouchEvent")) {
                deoptimize.accept(m);
            }
        }
        installer.hook(LAUNCHER_CTRL, "dispatchTouchEvent", chain -> {
            MotionEvent event = (MotionEvent) chain.getArg(0);
            if (event == null || event.getActionMasked() != MotionEvent.ACTION_DOWN) {
                return chain.proceed();
            }
            Object rawMap = downEventsField.get(chain.getThisObject());
            if (!(rawMap instanceof SparseArray<?> downEvents) || downEvents.size() == 0) {
                return chain.proceed();
            }
            int pointerId = event.getPointerId(Math.max(0, event.getActionIndex()));
            Object entry = downEvents.get(pointerId);
            if (!(entry instanceof PointF) && downEvents.size() == 1) {
                entry = downEvents.valueAt(0);
            }
            if (!(entry instanceof PointF down) || !Float.isFinite(down.y) || event.getY() <= down.y) {
                return chain.proceed();
            }
            MotionEvent patched = MotionEvent.obtain(
                    event.getDownTime(),
                    event.getEventTime(),
                    MotionEvent.ACTION_DOWN,
                    event.getX(),
                    down.y,
                    event.getPressure(),
                    event.getSize(),
                    event.getMetaState(),
                    event.getXPrecision(),
                    event.getYPrecision(),
                    event.getDeviceId(),
                    event.getEdgeFlags() | LAUNCHER_DOWN_Y_FLAG
            );
            try {
                return chain.proceed(new Object[]{patched});
            } finally {
                patched.recycle();
            }
        }, MotionEvent.class);
    }

    static void installSystemUi(ClassLoader loader, SignalHooks.Installer installer,
                                Consumer<Method> deoptimize, BiConsumer<String, Throwable> log)
            throws ReflectiveOperationException {
        SystemUiSide side = new SystemUiSide(loader, log);
        side.install(loader, installer, deoptimize);
    }

    private static final class PendingTransfer {
        final float downY;
        final long timestampMs;

        PendingTransfer(float downY, long timestampMs) {
            this.downY = downY;
            this.timestampMs = timestampMs;
        }

        boolean isFresh(long nowMs) {
            return nowMs - timestampMs <= TRANSFER_TIMEOUT_MS;
        }
    }

    private static final class SystemUiSide {
        private final BiConsumer<String, Throwable> log;

        private final Field panelView, panelInitialY, panelDownY, panelPointer, panelInitialOffset;
        private final Field panelHeadsUpSwipingUp, panelTouchOwner;
        private final Method panelTracking, panelSetHeight;

        private final Field centerContext, centerInitialY, centerPointer, centerInitialOffset;
        private final Field centerTracking, centerTouchOwner;
        private final Method centerSetHeight;

        private volatile float lastProxyY = Float.NaN;
        private volatile boolean lastProxyExact;
        private volatile long lastProxyTimeMs;

        private final Map<Object, PendingTransfer> pendingTransfers = new WeakHashMap<>();

        SystemUiSide(ClassLoader loader, BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
            this.log = log;

            Class<?> panel = loader.loadClass(PANEL);
            panelView = field(panel, "mView");
            panelInitialY = field(panel, "mInitialExpandY");
            panelDownY = optionalField(panel, "mDownY");
            panelPointer = field(panel, "mTrackingPointer");
            panelInitialOffset = optionalField(panel, "mInitialOffsetOnTouch");
            panelHeadsUpSwipingUp = optionalField(panel, "mHeadsUpSwipingUp");
            panelTouchOwner = field(loader.loadClass(PANEL + "$TouchHandler"), "this$0");
            panelTracking = method(panel, "isTracking");
            panelSetHeight = method(panel, "setExpandedHeightInternal", float.class);

            Class<?> center = loader.loadClass(CENTER);
            centerContext = field(center, "mContext");
            centerInitialY = field(center, "mInitialTouchY");
            centerPointer = field(center, "mTrackingPointer");
            centerInitialOffset = optionalField(center, "mInitialOffsetOnTouch");
            centerTracking = field(center, "mTracking");
            centerTouchOwner = field(loader.loadClass(CENTER + "$TouchHandler"), "this$0");
            centerSetHeight = method(center, "setExpandedHeightInternal", float.class);
        }

        void install(ClassLoader loader, SignalHooks.Installer installer, Consumer<Method> deoptimize)
                throws ReflectiveOperationException {
            try {
                loader.loadClass(PROXY_BINDER);
                installer.hook(PROXY_BINDER, "onStatusBarTouchEvent", chain -> {
                    MotionEvent event = (MotionEvent) chain.getArg(0);
                    if (event != null && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        lastProxyY = event.getY();
                        lastProxyExact = (event.getEdgeFlags() & LAUNCHER_DOWN_Y_FLAG) != 0;
                        lastProxyTimeMs = SystemClock.uptimeMillis();
                    }
                    return chain.proceed();
                }, MotionEvent.class);
            } catch (ClassNotFoundException ignored) {}

            installer.hook(PANEL, "startInputFocusTransfer", chain -> {
                Object panel = chain.getThisObject();
                Object result = chain.proceed();
                View host = (View) panelView.get(panel);
                capturePendingTransfer(panel, host == null ? null : host.getContext());
                return result;
            });
            installer.hook(PANEL, "cancelInputFocusTransfer", chain -> {
                pendingTransfers.remove(chain.getThisObject());
                return chain.proceed();
            });
            installer.hook(PANEL, "finishInputFocusTransfer", chain -> {
                pendingTransfers.remove(chain.getThisObject());
                return chain.proceed();
            }, float.class);

            installer.hook(CENTER, "startInputFocusTransfer", chain -> {
                Object center = chain.getThisObject();
                Object result = chain.proceed();
                capturePendingTransfer(center, (Context) centerContext.get(center));
                return result;
            });
            installer.hook(CENTER, "cancelInputFocusTransfer", chain -> {
                pendingTransfers.remove(chain.getThisObject());
                return chain.proceed();
            });
            installer.hook(CENTER, "finishInputFocusTransfer", chain -> {
                pendingTransfers.remove(chain.getThisObject());
                return chain.proceed();
            }, float.class);

            installer.hook(PANEL + "$TouchHandler", "handleTouch", chain -> {
                MotionEvent event = (MotionEvent) chain.getArg(0);
                Object panel = panelTouchOwner.get(chain.getThisObject());
                PendingTransfer transfer = (event != null && event.getActionMasked() == MotionEvent.ACTION_DOWN)
                        ? consumeTransfer(panel) : null;
                Object result = chain.proceed();
                if (transfer != null) {
                    applyPanelCompensation(panel, event, transfer.downY);
                }
                return result;
            }, MotionEvent.class);

            installer.hook(CENTER + "$TouchHandler", "onTouch", chain -> {
                MotionEvent event = (MotionEvent) chain.getArg(1);
                Object center = centerTouchOwner.get(chain.getThisObject());
                PendingTransfer transfer = (event != null && event.getActionMasked() == MotionEvent.ACTION_DOWN)
                        ? consumeTransfer(center) : null;
                Object result = chain.proceed();
                if (transfer != null) {
                    applyCenterCompensation(center, event, transfer.downY);
                }
                return result;
            }, View.class, MotionEvent.class);

            for (String name : new String[]{PANEL, PANEL + "$TouchHandler", CENTER, CENTER + "$TouchHandler"}) {
                try {
                    for (Method m : loader.loadClass(name).getDeclaredMethods()) {
                        String mn = m.getName();
                        if (mn.equals("startInputFocusTransfer") || mn.equals("handleTouch")
                                || mn.equals("onTouchEvent") || mn.equals("onTouch")) {
                            deoptimize.accept(m);
                        }
                    }
                } catch (ClassNotFoundException ignored) {}
            }
        }

        private void capturePendingTransfer(Object owner, Context context) {
            long now = SystemClock.uptimeMillis();
            float y = lastProxyY;
            if (!Float.isFinite(y) || now - lastProxyTimeMs > TRANSFER_TIMEOUT_MS) return;
            float downY = y;
            if (!lastProxyExact && context != null) {
                // Fallback when FlymeLauncher has not been restarted with the exact down-Y hook yet.
                float slop = ViewConfiguration.get(context).getScaledTouchSlop() * 2f;
                downY = Math.max(0f, y - slop);
            }
            pendingTransfers.put(owner, new PendingTransfer(downY, now));
        }

        private PendingTransfer consumeTransfer(Object owner) {
            PendingTransfer transfer = pendingTransfers.remove(owner);
            if (transfer == null) return null;
            return transfer.isFresh(SystemClock.uptimeMillis()) ? transfer : null;
        }

        private void applyPanelCompensation(Object panel, MotionEvent event, float downY) {
            try {
                int idx = event.findPointerIndex(panelPointer.getInt(panel));
                float y = event.getY(Math.max(0, idx));
                if (y <= downY) return;
                panelInitialY.setFloat(panel, downY);
                if (panelDownY != null) panelDownY.setFloat(panel, downY);
                if (Boolean.TRUE.equals(panelTracking.invoke(panel))
                        && (panelInitialOffset == null || panelInitialOffset.getFloat(panel) == 0f)
                        && (panelHeadsUpSwipingUp == null || !panelHeadsUpSwipingUp.getBoolean(panel))) {
                    panelSetHeight.invoke(panel, y - downY);
                }
            } catch (ReflectiveOperationException | RuntimeException error) {
                log.accept("Cannot compensate launcher pull-down offset on panel", error);
            }
        }

        private void applyCenterCompensation(Object center, MotionEvent event, float downY) {
            try {
                int idx = event.findPointerIndex(centerPointer.getInt(center));
                float y = event.getY(Math.max(0, idx));
                if (y <= downY) return;
                centerInitialY.setFloat(center, downY);
                if (centerTracking.getBoolean(center)
                        && (centerInitialOffset == null || centerInitialOffset.getFloat(center) == 0f)) {
                    centerSetHeight.invoke(center, y - downY);
                }
            } catch (ReflectiveOperationException | RuntimeException error) {
                log.accept("Cannot compensate launcher pull-down offset on center", error);
            }
        }
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static Field optionalField(Class<?> type, String name) {
        try { return field(type, name); }
        catch (NoSuchFieldException ignored) { return null; }
    }

    private static Method method(Class<?> type, String name, Class<?>... params) throws NoSuchMethodException {
        Method m = type.getDeclaredMethod(name, params);
        m.setAccessible(true);
        return m;
    }
}
