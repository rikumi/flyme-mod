package dev.rikumi.flymemod;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.Looper;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.BiConsumer;
import io.github.libxposed.api.XposedInterface;

final class SignalHooks {
    interface Installer {
        void hook(String name, String method, XposedInterface.Hooker hooker, Class<?>... parameters);
    }

    private static final String MOBILE = "com.flyme.systemui.statusbar.net.mobile.ui.view.FlymeModernStatusBarMobileView";
    private static final String CONTAINER = "com.android.systemui.statusbar.phone.StatusIconContainer";
    private final ClassLoader loader;
    private final Installer installer;
    private final Consumer<Context> settings;
    private final Consumer<TextView> statusBarFont;
    private final BooleanSupplier merge, network;
    private final java.util.function.IntSupplier iconStyle;
    private final MobileIconLayout mobileLayout = new MobileIconLayout();
    private final ClockTypefaceLoader typeTypefaceLoader = new ClockTypefaceLoader();
    private final BiConsumer<String, Throwable> log;
    private final Map<View, Mobile> mobiles = new WeakHashMap<>();
    private final Map<View, Mobile> byType = new WeakHashMap<>();
    private final Map<View, Mobile> bySignal = new WeakHashMap<>();
    private Class<?> mobileClass;
    private java.lang.reflect.Field iconSpacingField;
    private java.lang.reflect.Field imageResourceField;
    private java.lang.reflect.Method isIconVisibleMethod, isIconBlockedMethod, getSubIdMethod, activeDataSubMethod;
    private int mobileSignalId, mobileTypeId, mobileGroupId, mobileInoutId, statusBarClockSizeId = Integer.MIN_VALUE;
    private boolean idsResolved;
    private boolean receiverRegistered;
    private TelephonyCallback dataCallback;
    private ConnectivityManager.NetworkCallback networkCallback;
    private ConnectivityManager.NetworkCallback wifiCallback;
    private final java.util.Set<Network> wifiNetworks = new java.util.HashSet<>();
    private boolean wifiConnected;
    private boolean wifiDefault;
    private boolean writingTypeVisibility;

    SignalHooks(ClassLoader loader, Installer installer, Consumer<Context> settings, Consumer<TextView> statusBarFont,
                BooleanSupplier merge, BooleanSupplier network, java.util.function.IntSupplier iconStyle,
                BiConsumer<String, Throwable> log) {
        this.loader = loader;
        this.installer = installer;
        this.settings = settings;
        this.statusBarFont = statusBarFont;
        this.merge = merge;
        this.network = network;
        this.iconStyle = iconStyle;
        this.log = log;
    }

    void install() throws ReflectiveOperationException {
        Class<?> model = type("com.android.systemui.statusbar.pipeline.mobile.ui.viewmodel.LocationBasedMobileViewModel");
        Class<?> logger = type("com.android.systemui.statusbar.pipeline.mobile.ui.MobileViewLogger");
        mobileClass = type(MOBILE);
        try {
            iconSpacingField = type(CONTAINER).getField("mIconSpacing");
        } catch (ReflectiveOperationException ignored) { }
        try {
            isIconVisibleMethod = mobileClass.getMethod("isIconVisible");
            isIconBlockedMethod = mobileClass.getMethod("isIconBlocked");
            getSubIdMethod = mobileClass.getMethod("getSubId");
        } catch (ReflectiveOperationException ignored) { }
        try {
            imageResourceField = ImageView.class.getDeclaredField("mResource");
            imageResourceField.setAccessible(true);
        } catch (ReflectiveOperationException ignored) { }
        try {
            activeDataSubMethod = SubscriptionManager.class.getMethod("getActiveDataSubscriptionId");
        } catch (ReflectiveOperationException ignored) { }
        installer.hook("com.flyme.systemui.statusbar.net.mobile.ui.binder.FlymeMobileIconBinder", "bind", chain -> {
            ViewGroup root = (ViewGroup) chain.getArg(0);
            settings.accept(root.getContext());
            if (merge.getAsBoolean() || network.getAsBoolean() || iconStyle.getAsInt() != 0) initialize(root);
            Object result = chain.proceed();
            root.requestLayout();
            return result;
        }, ViewGroup.class, model, int.class, logger);
        installer.hook(CONTAINER, "onMeasure", chain -> {
            prepare((ViewGroup) chain.getThisObject());
            return chain.proceed();
        }, int.class, int.class);
        for (String method : new String[]{"getViewTotalMeasuredWidth", "getViewTotalWidth"}) {
            installer.hook(CONTAINER, method, chain -> {
                if (mobiles.isEmpty()) return chain.proceed();
                View view = (View) chain.getArg(0);
                Mobile mobile = mobiles.get(view);
                if (mobile != null && mobile.secondary && view.getParent() instanceof ViewGroup parent) {
                    // Also remove the extra inter-icon gap allocated to the second SIM.
                    java.lang.reflect.Field spacing = iconSpacingField;
                    if (spacing == null) {
                        spacing = parent.getClass().getField("mIconSpacing");
                        iconSpacingField = spacing;
                    }
                    return -spacing.getInt(parent);
                }
                return chain.proceed();
            }, View.class);
        }
        installer.hook("android.widget.ImageView", "setImageResource", chain -> {
            Object result = chain.proceed();
            if (byType.isEmpty()) return result;
            ImageView image = (ImageView) chain.getThisObject();
            Mobile mobile = byType.get(image);
            if (mobile != null) {
                mobile.rat = ratName(image.getContext(), (Integer) chain.getArg(0));
                mobile.nativeType = image.getDrawable();
                requestUpdate(mobile);
            }
            return result;
        }, int.class);
        installer.hook("android.widget.ImageView", "setImageDrawable", chain -> {
            Object result = chain.proceed();
            if (byType.isEmpty()) return result;
            Drawable drawable = (Drawable) chain.getArg(0);
            if (!(drawable instanceof NetworkTypeDrawable)) {
                Mobile mobile = byType.get(chain.getThisObject());
                if (mobile != null) {
                    mobile.nativeType = drawable;
                    requestUpdate(mobile);
                }
            }
            return result;
        }, Drawable.class);
        installer.hook("android.view.View", "setVisibility", chain -> {
            if (!writingTypeVisibility && !byType.isEmpty()) {
                Mobile mobile = byType.get(chain.getThisObject());
                if (mobile != null) {
                    mobile.nativeTypeVisibility = (Integer) chain.getArg(0);
                    return chain.proceed(new Object[]{typeVisibility(mobile)});
                }
            }
            return chain.proceed();
        }, int.class);
        installer.hook("android.widget.ImageView", "invalidateDrawable", chain -> {
            Object result = chain.proceed();
            if (bySignal.isEmpty() && byType.isEmpty()) return result;
            View image = (View) chain.getThisObject();
            Mobile mobile = bySignal.get(image);
            boolean isSignal = mobile != null;
            if (!isSignal) mobile = byType.get(image);
            if (mobile != null) {
                if (mobile.primary != null) mobile.primary.signal.invalidate();
                if (isSignal) {
                    boolean unavailable = StatusBarSignalDrawable.unavailable(mobile.signal.getDrawable());
                    if (mobile.unavailable != unavailable) {
                        mobile.unavailable = unavailable;
                        requestUpdate(mobile);
                    }
                }
                updateTint(mobile);
            }
            return result;
        }, Drawable.class);
        installer.hook("android.widget.ImageView", "onDraw", chain -> {
            if (bySignal.isEmpty()) return chain.proceed();
            ImageView image = (ImageView) chain.getThisObject();
            Mobile combined = bySignal.get(image);
            if (combined == null || combined.mergedSecond == null) return chain.proceed();
            // A live drawable can change after measurement. Never paint an empty
            // SIM on either row while waiting for the next layout to split them.
            if (!canMerge(combined.signal, combined.mergedSecond.signal)) {
                requestUpdate(combined);
                return chain.proceed();
            }
            if (image.getDrawable() instanceof StatusBarSignalDrawable upperStyled) {
                upperStyled.syncTint(image.getImageTintList());
                upperStyled.connect();
            }
            Canvas canvas = (Canvas) chain.getArg(0);
            int save = canvas.save();
            Object result;
            try {
                canvas.translate(0, image.getHeight() * 0.12f);
                canvas.scale(1f, 0.6f);
                result = chain.proceed();
            } finally {
                canvas.restoreToCount(save);
            }
            drawLowerSignal(canvas, image, combined.mergedSecond.signal);
            return result;
        }, Canvas.class);

    }

    private void initialize(ViewGroup root) throws ReflectiveOperationException {
        if (mobiles.containsKey(root)) {
            ensureNetworkLabel(mobiles.get(root));
            if (network.getAsBoolean() || iconStyle.getAsInt() != 0) observeDefaultNetwork(root.getContext());
            return;
        }
        if (!idsResolved) {
            mobileSignalId = id(root, "mobile_signal");
            mobileTypeId = id(root, "mobile_type");
            mobileGroupId = id(root, "mobile_group");
            mobileInoutId = id(root, "mobile_inout");
            idsResolved = true;
        }
        ImageView signal = root.findViewById(mobileSignalId);
        ImageView type = root.findViewById(mobileTypeId);
        LinearLayout group = root.findViewById(mobileGroupId);
        if (signal == null || type == null || group == null) return;
        ImageView inout = root.findViewById(mobileInoutId);
        Mobile mobile = new Mobile(root, signal, type, inout, group);
        mobiles.put(root, mobile);
        bySignal.put(signal, mobile);
        byType.put(type, mobile);
        if (imageResourceField != null) {
            try {
                mobile.rat = ratName(root.getContext(), imageResourceField.getInt(type));
            } catch (ReflectiveOperationException ignored) { }
        }
        ensureNetworkLabel(mobile);
        if (!receiverRegistered) {
            IntentFilter filter = new IntentFilter("android.intent.action.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED");
            filter.addAction("android.telephony.action.SUBSCRIPTION_CARRIER_IDENTITY_CHANGED");
            root.getContext().registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    for (Mobile item : new ArrayList<>(mobiles.values())) requestUpdate(item);
                }
            }, filter, Context.RECEIVER_NOT_EXPORTED);
            receiverRegistered = true;
            TelephonyManager telephony = root.getContext().getSystemService(TelephonyManager.class);
            if (network.getAsBoolean() && telephony != null) {
                dataCallback = new DataSubscriptionCallback(() -> {
                    for (Mobile item : new ArrayList<>(mobiles.values())) requestUpdate(item);
                });
                try {
                    telephony.registerTelephonyCallback(root.getContext().getMainExecutor(), dataCallback);
                } catch (RuntimeException e) {
                    log.accept("Cannot observe active data subscription", e);
                }
            }
        }
        if (network.getAsBoolean() || iconStyle.getAsInt() != 0) observeDefaultNetwork(root.getContext());
    }

    private void ensureNetworkLabel(Mobile mobile) {
        if (network.getAsBoolean() && mobile.label == null) {
            mobile.label = new TextView(mobile.root.getContext());
            mobile.label.setGravity(Gravity.CENTER_VERTICAL);
            if (statusBarClockSizeId == Integer.MIN_VALUE) {
                statusBarClockSizeId = mobile.root.getResources().getIdentifier("status_bar_clock_size", "dimen", "com.android.systemui");
            }
            int sizeId = statusBarClockSizeId;
            mobile.label.setTextSize(TypedValue.COMPLEX_UNIT_PX, 0.9f * (sizeId != 0
                    ? mobile.root.getResources().getDimension(sizeId) : 13 * mobile.root.getResources().getDisplayMetrics().density));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
            params.setMarginEnd(Math.round(2 * mobile.root.getResources().getDisplayMetrics().density));
            statusBarFont.accept(mobile.label);
            mobile.group.addView(mobile.label, 0, params);
            setTypeVisibility(mobile, View.GONE);
        }
    }

    private void prepare(ViewGroup container) throws ReflectiveOperationException {
        List<Mobile> visible = new ArrayList<>();
        List<Mobile> members = new ArrayList<>();
        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            if (!(mobileClass != null ? mobileClass.isInstance(child) : child.getClass().getName().equals(MOBILE))) continue;
            settings.accept(child.getContext());
            if (!merge.getAsBoolean() && !network.getAsBoolean() && iconStyle.getAsInt() == 0) {
                Mobile old = mobiles.get(child);
                if (old != null) {
                    applyTypeText(old);
                    if (old.label != null) old.label.setVisibility(View.GONE);
                    setTypeVisibility(old, old.nativeTypeVisibility);
                    mobileLayout.apply(old.signal, false, false);
                    restoreActivity(old);
                }
                continue;
            }
            initialize((ViewGroup) child);
            Mobile mobile = mobiles.get(child);
            if (mobile == null) continue;
            members.add(mobile);
            mobile.unavailable = StatusBarSignalDrawable.unavailable(mobile.signal.getDrawable());
            mobile.secondary = false;
            mobile.primary = null;
            mobile.mergedSecond = null;
            if (child.getVisibility() == View.VISIBLE
                    && (Boolean) (isIconVisibleMethod != null ? isIconVisibleMethod : child.getClass().getMethod("isIconVisible")).invoke(child)
                    && !(Boolean) (isIconBlockedMethod != null ? isIconBlockedMethod : child.getClass().getMethod("isIconBlocked")).invoke(child)) visible.add(mobile);
        }
        Mobile primary = null;
        if (merge.getAsBoolean() && visible.size() == 2
                && canMerge(visible.get(0).signal, visible.get(1).signal)) {
            primary = visible.get(0);
            Mobile secondary = visible.get(1);
            secondary.secondary = true;
            secondary.primary = primary;
            primary.mergedSecond = secondary;
        }
        int active = activeDataSubscription();
        Mobile data = null;
        for (Mobile mobile : visible) {
            if ((Integer) (getSubIdMethod != null ? getSubIdMethod : mobile.root.getClass().getMethod("getSubId")).invoke(mobile.root) == active) data = mobile;
        }
        for (Mobile mobile : members) {
            mobile.group.setAlpha(mobile.secondary ? 0f : 1f);
            if (iconStyle.getAsInt() == 0) mobileLayout.apply(mobile.signal, false, network.getAsBoolean());
            if (mobile.inout != null && mobile.inout.getLayoutParams() instanceof FrameLayout.LayoutParams params) {
                int margin = network.getAsBoolean() ? 0 : mobile == primary
                        ? Math.round(3f * mobile.root.getResources().getDisplayMetrics().density)
                        : mobile.inoutMarginStart;
                int topMargin = mobile.inoutMarginTop + (mobile == primary
                        ? Math.round(0.5f * mobile.root.getResources().getDisplayMetrics().density) : 0);
                int gravity = network.getAsBoolean() || mobile == primary ? Gravity.LEFT | Gravity.TOP : mobile.inoutGravity;
                if (params.getMarginStart() != margin || params.topMargin != topMargin || params.gravity != gravity) {
                    params.setMarginStart(margin);
                    params.topMargin = topMargin;
                    params.gravity = gravity;
                    mobile.inout.setLayoutParams(params);
                }
            }
            applyTypeText(mobile);
            setTypeVisibility(mobile, typeVisibility(mobile));
            if (iconStyle.getAsInt() != 0) mobileLayout.apply(mobile.signal, true, network.getAsBoolean());
            if (mobile.label == null) continue;
            if (!network.getAsBoolean()) { mobile.label.setVisibility(View.GONE); continue; }
            Mobile source = primary == mobile ? data : (!mobile.secondary && mobile == data ? mobile : null);
            String label = source == null || wifiDefault ? "" : source.rat;
            if (!android.text.TextUtils.equals(mobile.label.getText(), label)) mobile.label.setText(label);
            mobile.label.setVisibility(label.isEmpty() ? View.GONE : View.VISIBLE);
            setTypeVisibility(mobile, View.GONE);
            updateTint(mobile);
        }
    }

    private static void restoreActivity(Mobile mobile) {
        if (mobile.inout != null && mobile.inout.getLayoutParams() instanceof FrameLayout.LayoutParams lp) {
            lp.setMarginStart(mobile.inoutMarginStart); lp.topMargin = mobile.inoutMarginTop; lp.gravity = mobile.inoutGravity;
            mobile.inout.setLayoutParams(lp);
        }
    }

    private void setTypeVisibility(Mobile mobile, int visibility) {
        if (mobile.type.getVisibility() == visibility) return;
        boolean previous = writingTypeVisibility; writingTypeVisibility = true;
        try { mobile.type.setVisibility(visibility); }
        finally { writingTypeVisibility = previous; }
    }

    private int typeVisibility(Mobile mobile) {
        return network.getAsBoolean() || iconStyle.getAsInt() != 0 && wifiConnected
                ? View.GONE : mobile.nativeTypeVisibility;
    }

    private void applyTypeText(Mobile mobile) {
        if (iconStyle.getAsInt() == 0 || network.getAsBoolean()) {
            if (mobile.type.getDrawable() instanceof NetworkTypeDrawable) mobile.type.setImageDrawable(mobile.nativeType);
            return;
        }
        if (mobile.nativeType == null) return;
        if (mobile.typeFont == null) {
            try {
                mobile.typeFont = typeTypefaceLoader.resolve(mobile.root.getContext(), 3, 400, null);
            } catch (Exception e) {
                log.accept("Cannot load Rubik for network type", e);
                return;
            }
        }
        if (mobile.typeText == null) mobile.typeText = new NetworkTypeDrawable();
        Drawable signal = mobile.signal.getDrawable();
        int width = signal == null ? 0 : signal.getIntrinsicWidth();
        boolean changed = mobile.typeText.update(mobile.rat, mobile.typeFont,
                5f * mobile.root.getResources().getDisplayMetrics().scaledDensity, width);
        if (mobile.type.getDrawable() != mobile.typeText) mobile.type.setImageDrawable(mobile.typeText);
        else if (changed) mobile.type.requestLayout();
    }

    private void observeDefaultNetwork(Context context) {
        if (networkCallback != null && wifiCallback != null) return;
        ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
        if (connectivity == null) return;
        try {
            NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(connectivity.getActiveNetwork());
            wifiDefault = capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
            if (networkCallback == null) {
                networkCallback = new ConnectivityManager.NetworkCallback() {
                    @Override public void onCapabilitiesChanged(Network current, NetworkCapabilities capabilities) {
                        setWifiDefault(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI));
                    }

                    @Override public void onLost(Network current) { setWifiDefault(false); }
                };
                connectivity.registerDefaultNetworkCallback(networkCallback, new Handler(Looper.getMainLooper()));
            }
            if (wifiCallback == null) {
                for (Network current : connectivity.getAllNetworks()) {
                    NetworkCapabilities caps = connectivity.getNetworkCapabilities(current);
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) wifiNetworks.add(current);
                }
                updateWifiConnected();
                wifiCallback = new ConnectivityManager.NetworkCallback() {
                    @Override public void onAvailable(Network current) { wifiNetworks.add(current); updateWifiConnected(); }
                    @Override public void onLost(Network current) { wifiNetworks.remove(current); updateWifiConnected(); }
                };
                connectivity.registerNetworkCallback(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
                        wifiCallback, new Handler(Looper.getMainLooper()));
            }
        } catch (RuntimeException e) {
            log.accept("Cannot observe default network for RAT visibility", e);
        }
    }

    private void updateWifiConnected() {
        boolean connected = !wifiNetworks.isEmpty();
        if (wifiConnected == connected) return;
        wifiConnected = connected;
        for (Mobile mobile : new ArrayList<>(mobiles.values())) requestUpdate(mobile);
    }

    private void setWifiDefault(boolean wifi) {
        if (wifiDefault == wifi) return;
        wifiDefault = wifi;
        for (Mobile mobile : new ArrayList<>(mobiles.values())) requestUpdate(mobile);
    }

    private void requestUpdate(Mobile mobile) {
        if (mobile.root.getParent() instanceof View parent) parent.requestLayout();
        else mobile.root.requestLayout();
        if (mobile.primary != null) mobile.primary.signal.invalidate();
    }

    private static void updateTint(Mobile mobile) {
        if (mobile.label == null) return;
        ColorStateList tint = mobile.signal.getImageTintList();
        if (tint != null) mobile.label.setTextColor(tint);
    }

    private int activeDataSubscription() {
        try {
            if (activeDataSubMethod != null) {
                int active = (Integer) activeDataSubMethod.invoke(null);
                if (SubscriptionManager.isValidSubscriptionId(active)) return active;
            }
        } catch (ReflectiveOperationException ignored) { }
        return SubscriptionManager.getDefaultDataSubscriptionId();
    }

    private static String ratName(Context context, int resource) {
        if (resource == 0) return "";
        String name = context.getResources().getResourceEntryName(resource).toLowerCase(java.util.Locale.ROOT);
        if (name.contains("5g")) return name.contains("plus") ? "5G+" : "5G";
        if (name.contains("4g") || name.contains("lte")) return name.contains("plus") ? "4G+" : "4G";
        if (name.contains("3g")) return "3G";
        if (name.contains("h_plus")) return "H+";
        if (name.contains("_h")) return "H";
        if (name.contains("_1x")) return "1X";
        if (name.contains("_e")) return "E";
        if (name.contains("_g")) return "G";
        return "";
    }

    private static int id(View view, String name) {
        return view.getResources().getIdentifier(name, "id", "com.android.systemui");
    }

    private Class<?> type(String name) throws ClassNotFoundException { return Class.forName(name, false, loader); }

    private static final class Mobile {
        final ViewGroup root;
        final ImageView signal, type, inout;
        final LinearLayout group;
        final int inoutMarginStart, inoutMarginTop, inoutGravity;
        TextView label;
        android.graphics.Typeface typeFont;
        NetworkTypeDrawable typeText;
        Drawable nativeType;
        int nativeTypeVisibility;
        Mobile primary, mergedSecond;
        boolean secondary, unavailable;
        String rat = "";

        Mobile(ViewGroup root, ImageView signal, ImageView type, ImageView inout, LinearLayout group) {
            this.root = root;
            this.signal = signal;
            this.type = type;
            this.inout = inout;
            this.group = group;
            nativeType = type.getDrawable(); nativeTypeVisibility = type.getVisibility();
            FrameLayout.LayoutParams params = inout != null && inout.getLayoutParams() instanceof FrameLayout.LayoutParams
                    ? (FrameLayout.LayoutParams) inout.getLayoutParams() : null;
            inoutMarginStart = params == null ? 0 : params.getMarginStart();
            inoutMarginTop = params == null ? 0 : params.topMargin;
            inoutGravity = params == null ? -1 : params.gravity;
        }
    }

    private static final class DataSubscriptionCallback extends TelephonyCallback
            implements TelephonyCallback.ActiveDataSubscriptionIdListener {
        private final Runnable update;

        DataSubscriptionCallback(Runnable update) { this.update = update; }

        @Override public void onActiveDataSubscriptionIdChanged(int subId) { update.run(); }
    }

    private static boolean canMerge(ImageView first, ImageView second) {
        return !StatusBarSignalDrawable.unavailable(first.getDrawable())
                && !StatusBarSignalDrawable.unavailable(second.getDrawable());
    }

    private static void drawLowerSignal(Canvas canvas, ImageView upper, ImageView lower) {
        Drawable drawable = lower.getDrawable();
        int width = upper.getWidth(), height = upper.getHeight();
        if (drawable == null || width <= 0 || height <= 0) return;
        ColorStateList upperTint = upper.getImageTintList();
        if (drawable instanceof StatusBarSignalDrawable styled) {
            styled.connect();
            if (upperTint != null) styled.syncTint(upperTint);
        } else if (upperTint != null) {
            drawable.setTintList(upperTint);
        }
        boolean useLowerLayout = !drawable.getBounds().isEmpty() && lower.getWidth() > 0 && lower.getHeight() > 0;
        android.graphics.Rect savedBounds = null;
        if (!useLowerLayout) {
            savedBounds = new android.graphics.Rect(drawable.getBounds());
            Drawable upperDrawable = upper.getDrawable();
            if (upperDrawable != null && !upperDrawable.getBounds().isEmpty()) {
                drawable.setBounds(upperDrawable.getBounds());
            } else {
                drawable.setBounds(0, 0,
                        Math.max(1, width - upper.getPaddingLeft() - upper.getPaddingRight()),
                        Math.max(1, height - upper.getPaddingTop() - upper.getPaddingBottom()));
            }
        }
        int save = canvas.save();
        try {
            boolean colorOs = drawable instanceof StatusBarSignalDrawable styled && styled.colorOs();
            float density = lower.getResources().getDisplayMetrics().density;
            float topInset = colorOs ? 1.5f * density : 0f;
            float bottomInset = colorOs ? density : 0f;
            float bottom = Math.max(0f, height - bottomInset);
            canvas.clipRect(0, Math.min(bottom, height * 0.65f + topInset), width, bottom);
            if (useLowerLayout) {
                canvas.scale((float) width / lower.getWidth(), (float) height / lower.getHeight());
                canvas.translate(lower.getPaddingLeft(), lower.getPaddingTop());
                canvas.concat(lower.getImageMatrix());
            } else {
                canvas.translate(upper.getPaddingLeft(), upper.getPaddingTop());
                canvas.concat(upper.getImageMatrix());
            }
            drawable.draw(canvas);
        } finally {
            canvas.restoreToCount(save);
            if (savedBounds != null) drawable.setBounds(savedBounds);
        }
    }
}
