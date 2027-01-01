package dev.rikumi.flymemod;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/** Owns only transient views and measured pixel geometry, never TilePositionManager data. */
final class PlaybackNetworkCardHooks {
    private static final String GRID="com.flyme.systemui.controlcenter.qs.UnifiedTileLayout";
    private static final String PAGES="com.flyme.systemui.controlcenter.qs.PagedUnifiedTileLayout";
    private static final String CONTROLLER="com.flyme.systemui.qs.media.QsMediaController";
    private final ClassLoader loader;
    private final Consumer<Context> settings;
    private final IntSupplier mode;
    private final SplitNetworkCardHooks split;
    private final FoldIdleMediaHooks idle;
    private final BiConsumer<String,Throwable> log;
    private final Class<?> networkType, mediaType, paramsType, panelType;
    private final Field panelPages, edit, temporary, cellX, cellY, tmpX, tmpY, useTmp, spanX, spanY, locked, pageIndex;
    private final Field pixelX, pixelY, cellWidth, cellHeight, gapX, gapY, gridRows;
    private final Method create, getView, init, isPlaying, pageAt, pageCount, calculateCells;
    private final Method initTile, setTileMode, tileStateChanged;
    private final Field tileMode, tileStateValue;
    private final Constructor<?> tileState;
    private final Constructor<?> cellParams;
    private final Map<View,WeakReference<Panel>> panels=new WeakHashMap<>();
    private final Map<View,Integer> hidden=new WeakHashMap<>();
    private final ThreadLocal<Boolean> writingVisibility=new ThreadLocal<>();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private boolean creating, queued, polling;
    private int lastMode=-1;

    PlaybackNetworkCardHooks(ClassLoader loader, Consumer<Context> settings, IntSupplier mode,
            SplitNetworkCardHooks split, FoldIdleMediaHooks idle, BiConsumer<String,Throwable> log)
            throws ReflectiveOperationException {
        this.loader=loader;
        this.settings=settings; this.mode=mode; this.split=split; this.idle=idle; this.log=log;
        networkType=loader.loadClass("com.flyme.systemui.qs.tileimpl.ConnectivityQSTileViewImpl");
        mediaType=loader.loadClass("com.flyme.systemui.qs.media.QsMediaView");
        panelType=loader.loadClass("com.flyme.systemui.controlcenter.phone.MzQSPanel");
        panelPages=panelType.getField("mTileLayout");
        Class<?> pages=loader.loadClass(PAGES), grid=loader.loadClass(GRID), controller=loader.loadClass(CONTROLLER);
        edit=pages.getField("mIsInEditMode"); pageAt=pages.getMethod("getPageAt",int.class); pageCount=pages.getMethod("getNumPages");
        temporary=grid.getField("isTemp"); cellWidth=grid.getField("mCellWidth"); cellHeight=grid.getField("mCellHeight");
        gapX=grid.getField("mCellMarginHorizontal"); gapY=grid.getField("mCellMarginVertical"); gridRows=grid.getField("GRID_ROWS");
        calculateCells=grid.getMethod("calculateCellSize",int.class,int.class);
        paramsType=loader.loadClass("com.flyme.systemui.controlcenter.qs.CellLayoutLayoutParams");
        cellX=paramsType.getField("mCellX"); cellY=paramsType.getField("mCellY"); tmpX=paramsType.getField("mTmpCellX"); tmpY=paramsType.getField("mTmpCellY");
        useTmp=paramsType.getField("useTmpCoords"); spanX=paramsType.getField("cellHSpan"); spanY=paramsType.getField("cellVSpan");
        locked=paramsType.getField("isLockedToGrid"); pageIndex=paramsType.getField("pageIndex");
        pixelX=paramsType.getField("x"); pixelY=paramsType.getField("y");
        cellParams=paramsType.getConstructor(int.class,int.class,int.class,int.class,String.class,int.class);
        create=loader.loadClass(CONTROLLER+"$Factory").getMethod("create",panelType);
        getView=controller.getMethod("getView"); init=controller.getMethod("init"); isPlaying=controller.getMethod("isPlaying");
        Class<?> custom=loader.loadClass("com.flyme.systemui.qs.tileimpl.FlymeCustomQSTileView");
        Class<?> tile=loader.loadClass("com.android.systemui.plugins.qs.QSTile");
        Class<?> state=loader.loadClass("com.android.systemui.plugins.qs.QSTile$State");
        initTile=custom.getMethod("init",tile);
        tileMode=custom.getField("mode");setTileMode=custom.getMethod("setMode",tileMode.getType());
        tileState=state.getConstructor();tileStateValue=state.getField("state");
        tileStateChanged=custom.getMethod("handleStateChanged",state);
    }

    void install(SignalHooks.Installer installer, Consumer<Method> deoptimize) throws ClassNotFoundException {
        for (String name:new String[]{PAGES+"$TilePageAdapter",panelType.getName(),
                "com.flyme.systemui.controlcenter.phone.MzQSPanelController"}) {
            for (Method method:loader.loadClass(name).getDeclaredMethods())
                if (method.getName().equals("onBindViewHolder") || method.getName().equals("setEditMode")
                        || method.getName().equals("onInit")) deoptimize.accept(method);
        }
        installer.hook(CONTROLLER+"$Factory","create",chain->{
            Object result=chain.proceed();
            if (!creating && result!=null) {
                View panel=(View)chain.getArg(0);
                Panel state=panel(panel);
                if (state==null) {
                    state=new Panel(panel,chain.getThisObject());
                    panels.put(panel,new WeakReference<>(state)); panel.addOnAttachStateChangeListener(state);
                } else state.factory=new WeakReference<>(chain.getThisObject());
            }
            return result;
        },panelType);
        for (String method:new String[]{"refreshUI","getQsMediaData"}) {
            installer.hook(CONTROLLER,method,chain->{Object result=chain.proceed(); scheduleRefresh(); return result;},
                    method.equals("refreshUI")?String.class:boolean.class);
        }
        installer.hook(PAGES,"setEditMode",chain->{
            Panel state=owner((View)chain.getThisObject());
            if (state!=null && (Boolean)chain.getArg(0)) state.restore(true);
            Object result=chain.proceed(); scheduleRefresh(); return result;
        },boolean.class);
        installer.hook(GRID,"removeAllViews",chain->{
            View view=(View)chain.getThisObject();
            Panel state=owner(view);
            if (state!=null && state.binding!=null && state.binding.grid==view) state.restore(true);
            return chain.proceed();
        });
        installer.hook(View.class.getName(),"setVisibility",chain->{
            if (hidden.isEmpty()) return chain.proceed();
            View view=(View)chain.getThisObject();
            if (!Boolean.TRUE.equals(writingVisibility.get()) && hidden.containsKey(view)) {
                hidden.put(view,(Integer)chain.getArg(0));
                return chain.proceed(new Object[]{View.GONE});
            }
            return chain.proceed();
        },int.class);
        installer.hook(PAGES,"onMeasure",chain->{
            Panel state=owner((View)chain.getThisObject());
            if (state == null) return chain.proceed();
            settings.accept(((View)chain.getThisObject()).getContext());
            int currentMode = mode.getAsInt();
            if (currentMode != 2 && lastMode == currentMode && !state.active && state.binding == null) {
                return chain.proceed();
            }
            Object[] args=chain.getArgs().toArray();
            try {
                if (lastMode!=currentMode) { idle.restoreAll(); lastMode=currentMode; }
                state.prepare();
                if (state.active && state.binding!=null) {
                    Binding b=state.binding;
                    calculateCells.invoke(b.grid,View.MeasureSpec.getSize((Integer)args[0]),View.MeasureSpec.getSize((Integer)args[1]));
                    int rows=Math.max(gridRows.getInt(null),state.rows);
                    int height=rows*(cellHeight.getInt(b.grid)+gapY.getInt(b.grid))-gapY.getInt(b.grid)
                            +b.grid.getPaddingTop()+b.grid.getPaddingBottom()
                            +((View)chain.getThisObject()).getPaddingTop()+((View)chain.getThisObject()).getPaddingBottom();
                    if (height>0) args[1]=View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY);
                }
            } catch (ReflectiveOperationException | RuntimeException error) {
                log.accept("Cannot prepare playback network layout",error); state.restore(true);
            }
            return chain.proceed(args);
        },int.class,int.class);
        installer.hook(GRID,"onMeasure",chain->{
            ViewGroup grid=(ViewGroup)chain.getThisObject(); Panel state=owner(grid);
            if (state!=null && state.active) state.hideMedia(grid);
            Object result=chain.proceed();
            if (state!=null && state.active && state.binding!=null && state.binding.grid==grid) {
                try { state.measureProjection(); }
                catch (ReflectiveOperationException | RuntimeException error) {
                    log.accept("Cannot project playback network cells",error); state.restore(true);
                }
            }
            return result;
        },int.class,int.class);
    }

    void refresh() {
        if (Looper.myLooper()!=Looper.getMainLooper()) { handler.post(this::refresh); return; }
        for (WeakReference<Panel> ref:new ArrayList<>(panels.values())) {
            Panel state=ref.get(); if (state==null) continue;
            View panel=state.owner.get(); if (panel==null) continue;
            if (mode.getAsInt()!=2) state.restore(true);
            panel.requestLayout();
        }
        startPolling();
    }
    private void scheduleRefresh() {
        if (queued || mode.getAsInt()!=2) return;
        queued=true;
        handler.postDelayed(()->{queued=false; for (WeakReference<Panel> ref:new ArrayList<>(panels.values())) {
            Panel state=ref.get(); if (state==null) continue;
            View panel=state.owner.get(); if (panel!=null && panel.isAttachedToWindow()) {
                try { if (state.active!=state.shouldPlay()) panel.requestLayout(); }
                catch (ReflectiveOperationException | RuntimeException error) { log.accept("Cannot update network playback state",error); }
            }
        } startPolling();},64);
    }
    private void startPolling() {
        if (polling || mode.getAsInt()!=2) return;
        boolean attached=false, shown=false;
        for (View panel:panels.keySet()) {
            if (panel != null && panel.isAttachedToWindow()) {
                attached = true;
                if (panel.isShown()) shown = true;
            }
        }
        if (!attached) return;
        polling=true; handler.postDelayed(()->{polling=false;scheduleRefresh();}, shown ? 1000 : 4000);
    }
    private Panel panel(View view) { WeakReference<Panel> ref=panels.get(view); return ref==null?null:ref.get(); }
    private Panel owner(View view) {
        for (View current=view;current!=null;current=current.getParent() instanceof View parent?parent:null) {
            Panel state=panel(current); if (state!=null) return state;
        }
        return null;
    }
    private View find(View view,Class<?> type) {
        if (type.isInstance(view)) return view;
        if (view instanceof ViewGroup group) for (int i=0;i<group.getChildCount();i++) {
            View found=find(group.getChildAt(i),type); if (found!=null) return found;
        }
        return null;
    }
    private int row(Object lp) throws IllegalAccessException { return (useTmp.getBoolean(lp)?tmpY:cellY).getInt(lp); }
    private int column(Object lp) throws IllegalAccessException { return (useTmp.getBoolean(lp)?tmpX:cellX).getInt(lp); }
    private void visibility(View view,int value) {
        Boolean previous=writingVisibility.get(); writingVisibility.set(true);
        try { view.setVisibility(value); }
        finally { if (previous==null) writingVisibility.remove(); else writingVisibility.set(previous); }
    }

    private final class Panel implements View.OnAttachStateChangeListener {
        final WeakReference<View> owner;
        WeakReference<Object> factory;
        Object controller;
        View media;
        Binding binding;
        boolean active;
        int rows;
        final Set<View> masked=Collections.newSetFromMap(new WeakHashMap<>());
        final Map<View,NetworkPlaybackGeometry.Cell> projection=new IdentityHashMap<>();
        Panel(View panel,Object factory) { owner=new WeakReference<>(panel);this.factory=new WeakReference<>(factory); }
        Object pages() throws IllegalAccessException { View panel=owner.get();return panel==null?null:panelPages.get(panel); }
        boolean shouldPlay() throws ReflectiveOperationException {
            View panel=owner.get(); Object pages=pages();
            if (mode.getAsInt()!=2 || panel==null || pages==null || edit.getBoolean(pages)) return false;
            // The attached native controller handles buffering, audio fallback and blocked
            // sessions. Unrelated active sessions must not reveal an empty media card.
            return controller!=null && (Boolean)isPlaying.invoke(controller);
        }
        void prepare() throws ReflectiveOperationException {
            Object pages=pages();
            if (mode.getAsInt()!=2 || pages==null || edit.getBoolean(pages)) { restore(true); return; }
            if (binding==null || binding.wrapper.getParent()!=binding.grid) {
                restore(true);
                for (int p=0;p<(Integer)pageCount.invoke(pages) && binding==null;p++) {
                    ViewGroup grid=(ViewGroup)pageAt.invoke(pages,p);
                    if (grid==null || temporary.getBoolean(grid)) continue;
                    for (int i=0;i<grid.getChildCount();i++) {
                        View wrapper=grid.getChildAt(i), network=find(wrapper,networkType);
                        if (wrapper.getVisibility()==View.GONE || network==null || !(network.getParent() instanceof FrameLayout parent)) continue;
                        Object lp=wrapper.getLayoutParams();
                        if (!paramsType.isInstance(lp) || !locked.getBoolean(lp) || useTmp.getBoolean(lp)
                                || spanX.getInt(lp)!=2 || spanY.getInt(lp)!=2 || row(lp)<0) continue;
                        binding=new Binding(grid,wrapper,network,parent);
                        break;
                    }
                }
            }
            if (binding==null) { restoreHidden(); active=false; return; }
            if (media==null) {
                Object creator=factory.get(); View panel=owner.get();
                if (creator==null || panel==null) return;
                creating=true;
                try {
                    controller=create.invoke(creator,panel);media=(View)getView.invoke(controller);
                    // Flyme's base init only creates its background; QsMediaView does not
                    // override it or require a QSTile. Its native foreground uses state 1.
                    initTile.invoke(media,new Object[]{null});
                    setTileMode.invoke(media,tileMode.get(binding.network));
                    Object initial=tileState.newInstance();tileStateValue.setInt(initial,1);
                    tileStateChanged.invoke(media,initial);
                    init.invoke(controller);
                }
                catch (ReflectiveOperationException | RuntimeException error) {
                    media=null;controller=null;throw error;
                }
                finally { creating=false; }
            }
            setTileMode.invoke(media,tileMode.get(binding.network));
            boolean next=shouldPlay();
            if (!next) {
                if (media.getParent()!=binding.parent) {
                    if (media.getParent() instanceof ViewGroup old) old.removeView(media);
                    visibility(media,View.GONE);
                    binding.parent.addView(media,new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
                }
                restore(false); startPolling(); return;
            }
            // Reject transient reorder coordinates before changing any parents or visibility.
            for (int i=0;i<binding.grid.getChildCount();i++) {
                View child=binding.grid.getChildAt(i);if(child==binding.row)continue;
                Object lp=child.getLayoutParams();
                if (!paramsType.isInstance(lp) || !locked.getBoolean(lp) || useTmp.getBoolean(lp)) { restore(false); return; }
            }
            active=true;
            binding.showRow();
            int targetIndex=Math.min(binding.index,binding.parent.getChildCount());
            if (media.getParent()!=binding.parent) {
                if (media.getParent() instanceof ViewGroup old) old.removeView(media);
                binding.parent.addView(media,targetIndex,new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
            } else if (binding.parent.indexOfChild(media)!=targetIndex) {
                binding.parent.removeView(media);
                binding.parent.addView(media,Math.min(binding.index,binding.parent.getChildCount()),
                        new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
            }
            visibility(media,View.VISIBLE);
            split.setHorizontal(binding.network,true);
            for (int p=0;p<(Integer)pageCount.invoke(pages);p++) {
                ViewGroup grid=(ViewGroup)pageAt.invoke(pages,p);if(grid!=null)hideMedia(grid);
            }
            project(); startPolling();
        }
        void hideMedia(ViewGroup grid) {
            for (int i=0;i<grid.getChildCount();i++) {
                View wrapper=grid.getChildAt(i);
                if (binding!=null && (wrapper==binding.wrapper || wrapper==binding.row)) continue;
                if (find(wrapper,mediaType)==null) continue;
                hidden.putIfAbsent(wrapper,wrapper.getVisibility()); masked.add(wrapper);visibility(wrapper,View.GONE);
            }
        }
        void restoreHidden() {
            for (View view:new ArrayList<>(masked)) {Integer saved=hidden.remove(view);if(saved!=null)visibility(view,saved);}
            masked.clear();
        }
        void project() throws ReflectiveOperationException {
            projection.clear(); ArrayList<NetworkPlaybackGeometry.Cell> cells=new ArrayList<>();ArrayList<View> children=new ArrayList<>();int network=-1;
            for (int i=0;i<binding.grid.getChildCount();i++) {
                View child=binding.grid.getChildAt(i);if(child==binding.row || child.getVisibility()==View.GONE)continue;
                Object lp=child.getLayoutParams();if(!paramsType.isInstance(lp))continue;
                int id=children.size();children.add(child);if(child==binding.wrapper)network=id;
                cells.add(new NetworkPlaybackGeometry.Cell(id,column(lp),row(lp),spanX.getInt(lp),spanY.getInt(lp)));
            }
            if (network<0) throw new IllegalStateException("Network wrapper is no longer visible");
            Map<Integer,NetworkPlaybackGeometry.Cell> result=NetworkPlaybackGeometry.project(cells,network);
            rows=0;
            for (Map.Entry<Integer,NetworkPlaybackGeometry.Cell> entry:result.entrySet()) {
                projection.put(entry.getKey()==NetworkPlaybackGeometry.NETWORK_ROW?binding.row:children.get(entry.getKey()),entry.getValue());
                rows=Math.max(rows,entry.getValue().bottom());
            }
        }
        void measureProjection() throws ReflectiveOperationException {
            // Native onMeasure has just reset each pixel rectangle from native cells.
            split.setHorizontal(binding.network,true);
            for (Map.Entry<View,NetworkPlaybackGeometry.Cell> entry:projection.entrySet()) {
                View view=entry.getKey();if(view.getParent()!=binding.grid)continue;
                ViewGroup.MarginLayoutParams lp=(ViewGroup.MarginLayoutParams)view.getLayoutParams();
                NetworkPlaybackGeometry.Cell c=entry.getValue();
                pixelX.setInt(lp,c.x()*(cellWidth.getInt(binding.grid)+gapX.getInt(binding.grid))+lp.leftMargin);
                pixelY.setInt(lp,c.y()*(cellHeight.getInt(binding.grid)+gapY.getInt(binding.grid))+lp.topMargin);
                lp.width=c.width()*cellWidth.getInt(binding.grid)+(c.width()-1)*gapX.getInt(binding.grid)-lp.leftMargin-lp.rightMargin;
                lp.height=c.height()*cellHeight.getInt(binding.grid)+(c.height()-1)*gapY.getInt(binding.grid)-lp.topMargin-lp.bottomMargin;
                view.measure(View.MeasureSpec.makeMeasureSpec(Math.max(0,lp.width),View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(Math.max(0,lp.height),View.MeasureSpec.EXACTLY));
            }
        }
        void restore(boolean detach) {
            active=false;projection.clear();restoreHidden();
            if (media!=null) {
                visibility(media,View.GONE);
                resetVisualTransform(media);
                if (detach && media.getParent() instanceof ViewGroup parent)parent.removeView(media);
            }
            if (binding!=null) {
                try { binding.restore();resetVisualTransform(binding.network);split.setHorizontal(binding.network,false); }
                catch (ReflectiveOperationException | RuntimeException error) {log.accept("Cannot restore playback network card",error);}
            }
            if (detach) binding=null;
        }
        private void resetVisualTransform(View view) {
            if (view==null) return;
            view.setAlpha(1f);
            view.setScaleX(1f);
            view.setScaleY(1f);
            view.resetPivot();
        }
        @Override public void onViewAttachedToWindow(View view) {view.requestLayout();startPolling();}
        @Override public void onViewDetachedFromWindow(View view) {restore(true);}
    }
    private final class Binding {
        final ViewGroup grid;
        final View wrapper,network;
        final FrameLayout parent,row;
        final int index;
        final ViewGroup.LayoutParams original;
        Binding(ViewGroup grid,View wrapper,View network,FrameLayout parent) {
            this.grid=grid;this.wrapper=wrapper;this.network=network;this.parent=parent;
            index=parent.indexOfChild(network);original=network.getLayoutParams();row=new FrameLayout(network.getContext());
            row.setClipChildren(false);row.setClipToPadding(false);
        }
        void showRow() throws ReflectiveOperationException {
            if (network.getParent()!=row) {
                if(network.getParent() instanceof ViewGroup old)old.removeView(network);
                row.addView(network,new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
            }
            if (row.getParent()!=grid) {
                Object lp=wrapper.getLayoutParams();
                grid.addView(row,(ViewGroup.LayoutParams)cellParams.newInstance(0,row(lp),4,1,"flyme_mod_playback_network",pageIndex.getInt(lp)));
            }
        }
        void restore() {
            if (network.getParent()==row) {
                row.removeView(network);parent.addView(network,Math.min(index,parent.getChildCount()),original);
            }
            if (row.getParent() instanceof ViewGroup holder)holder.removeView(row);
        }
    }
}
