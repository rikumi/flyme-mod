package dev.rikumi.flymemod;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class CollapsedTileRowHooks {
    static final String ROW_TAG="flyme_mod_collapsed_switch_row";
    private static final Map<View,String> TILE_SPECS=new WeakHashMap<>();
    static String specOf(View view){return TILE_SPECS.get(view);}
    private static final String IMPL="com.flyme.systemui.qs.MzQSImpl";
    private static final String MINI="com.flyme.systemui.controlcenter.phone.MzQQSPanel";
    private static final String CONTROLLER=MINI+"Controller";
    private static final String QS="com.android.systemui.shade.QuickSettingsControllerImpl";
    private final ClassLoader loader;
    private final Consumer<Context> settings;
    private final BooleanSupplier enabled, rowAnimation;
    private final BiConsumer<String,Throwable> log;
    private final Field miniView, miniRecords, panelRecords, panelListening, host, implController, implMini, shade, qsPlugin;
    private final Field recordTile, recordView, callback, posX,posY,posPage,posWidth,posHeight;
    private final Field squareLabelVisible, squareIconSize, tileSideView;
    private final Method squareGetIcon, squareGetLabelContainer, squareApplyConstraints;
    private final boolean stepOsSquareTile;
    private final Method getTiles, getSpec, getPosition, panelAdd, setTile, setListening, removeCallback, classics, value;
    private final Method viewPosition, setupAnimation, updateMin, getHeight, setHeight;
    private final Constructor<?> record, square;
    private final Class<?> component, positionsClass;
    private final Method positionsInstance;
    private final Object positionsCompanion;
    private final Map<Object,WeakReference<State>> states=new WeakHashMap<>();
    private final Map<View,WeakReference<State>> panelLookup=new WeakHashMap<>();
    private final Map<Object,WeakReference<State>> implLookup=new WeakHashMap<>();
    private final Map<Object,WeakReference<State>> owned=new WeakHashMap<>();
    private int cachedMarginHId = -1, cachedMarginVId = -1, cachedIconSizeId = -1;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private boolean queued;
    private java.util.function.Function<View,int[]> gridGeometry = ignored -> null;
    void setGridGeometry(java.util.function.Function<View,int[]> source) { gridGeometry = source; }

    CollapsedTileRowHooks(ClassLoader loader,Consumer<Context> settings,BooleanSupplier enabled,
            BooleanSupplier rowAnimation,BiConsumer<String,Throwable> log) throws ReflectiveOperationException {
        this.loader=loader;this.settings=settings;this.enabled=enabled;this.rowAnimation=rowAnimation;this.log=log;
        Class<?> impl=loader.loadClass(IMPL), controller=loader.loadClass(CONTROLLER), panel=loader.loadClass(MINI);
        miniView=field(controller,"mView");miniRecords=controller.getField("mRecords");host=controller.getField("host");
        panelRecords=panel.getField("mRecords");panelListening=panel.getField("mListening");
        implController=StepOsCompat.field(impl,"mMzQQSPanelController","mStepOSQQSPanelController");implMini=impl.getField("mQSPanelMini");shade=impl.getField("mShadeInteractor");
        component=loader.loadClass("com.flyme.systemui.qs.dagger.MzQsFragmentComponent");
        Class<?> tile=loader.loadClass("com.android.systemui.plugins.qs.QSTile");
        Class<?> nativeRecord=loader.loadClass("com.android.systemui.qs.QSPanelControllerBase$TileRecord");
        record=nativeRecord.getConstructor();setTile=nativeRecord.getMethod("setTile",tile);
        recordTile=nativeRecord.getField("tile");recordView=nativeRecord.getField("tileView");callback=nativeRecord.getField("callback");
        Class<?> cb=loader.loadClass("com.android.systemui.plugins.qs.QSTile$Callback");
        setListening=tile.getMethod("setListening",Object.class,boolean.class);removeCallback=tile.getMethod("removeCallback",cb);
        getSpec=tile.getMethod("getTileSpec");getTiles=host.getType().getMethod("getTiles");
        panelAdd=panel.getMethod("addTile",nativeRecord);
        Class<?> effect=loader.loadClass("com.android.systemui.haptics.qs.QSLongPressEffect");
        Class<?> squareType=loader.loadClass("com.flyme.systemui.qs.tileimpl.SquareQSTileViewImpl");
        square=squareType.getConstructor(Context.class,boolean.class,effect);
        viewPosition=squareType.getMethod("setPosition",int.class);setupAnimation=squareType.getMethod("setupTileAnimation",boolean.class);
        stepOsSquareTile = StepOsCompat.isStepOsSystemUi(loader);
        Field fLv = null, fIs = null, fSv = null;
        Method mIcon = null, mLc = null, mAc = null;
        if (stepOsSquareTile) {
            try {
                fLv = StepOsCompat.declaredField(squareType, "labelVisible", null);
                fIs = StepOsCompat.declaredField(squareType, "iconSize", null);
                fSv = StepOsCompat.declaredField(squareType.getSuperclass(), "sideView", null);
                mIcon = squareType.getMethod("getIcon");
                mLc = squareType.getMethod("getLabelContainer");
                mAc = squareType.getMethod("applyConstraints");
            } catch (ReflectiveOperationException ignored) {}
        }
        squareLabelVisible = fLv; squareIconSize = fIs; tileSideView = fSv;
        squareGetIcon = mIcon; squareGetLabelContainer = mLc; squareApplyConstraints = mAc;
        positionsClass=loader.loadClass("com.flyme.systemui.controlcenter.qs.TilePositionManager");
        positionsCompanion=positionsClass.getField("Companion").get(null);
        positionsInstance=positionsCompanion.getClass().getMethod("getInstance",Context.class);
        getPosition=positionsClass.getMethod("getTileDisplayPosition",String.class);
        Class<?> position=getPosition.getReturnType();
        posX=position.getField("cellX");posY=position.getField("cellY");posPage=position.getField("pageIndex");
        posWidth=position.getField("spanX");posHeight=position.getField("spanY");
        classics=shade.getType().getMethod("isClassicsMode");
        value=loader.loadClass("kotlinx.coroutines.flow.StateFlow").getMethod("getValue");
        Class<?> qs=loader.loadClass(QS);qsPlugin=qs.getField("mQs");
        updateMin=qs.getMethod("updateMinHeight");getHeight=qs.getMethod("getExpansionHeight");setHeight=qs.getMethod("setExpansionHeight",float.class);
    }

    void install(SignalHooks.Installer installer,Consumer<Method> deoptimize) throws ReflectiveOperationException {
        for(String name:new String[]{CONTROLLER,MINI,"com.flyme.systemui.controlcenter.phone.MzQSPanel",
                "com.flyme.systemui.controlcenter.phone.MzQSPanelController",IMPL,QS})
            for(Method method:loader.loadClass(name).getDeclaredMethods())
                if(method.getName().equals("onTilesChanged") || method.getName().equals("onDensityOrFontScaleChanged")
                        || method.getName().equals("updateMinHeight") || method.getName().equals("onLayoutChange")
                        || (name.equals(MINI)&&method.getName().equals("addTile"))
                        || (name.equals(IMPL)&&method.getName().equals("setQsExpansion")))deoptimize.accept(method);
        installer.hook(IMPL,"onComponentCreated",chain->{
            Object result=chain.proceed();Object owner=chain.getThisObject(), controller=implController.get(owner);
            if(controller!=null){State state=state(controller);state.owner=new WeakReference<>(owner);implLookup.put(owner,new WeakReference<>(state));state.update();}
            return result;
        },component,Bundle.class);
        installer.hook(CONTROLLER,"setTiles",chain->{
            State state=state(chain.getThisObject());state.clear();
            Object result=chain.proceed();state.update();return result;
        },Collection.class);
        installer.hook(CONTROLLER,"onViewDetached",chain->{
            State state=state(chain.getThisObject());state.clear();return chain.proceed();
        });
        installer.hook(CONTROLLER,"onViewAttached",chain->{Object result=chain.proceed();state(chain.getThisObject()).update();return result;});
        installer.hook(MINI,"addTileToLayout",chain->{
            Object rec=chain.getArg(0);WeakReference<State> ref=owned.get(rec);State state=ref==null?null:ref.get();
            if(state==null)return chain.proceed();
            View view=(View)recordView.get(rec);
            state.row.addView(view,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.MATCH_PARENT,1f));
            ((List<Object>)panelRecords.get(chain.getThisObject())).add(rec);
            return null;
        },record.getDeclaringClass());
        installer.hook("com.flyme.systemui.controlcenter.phone.MzQSPanelController","setTiles",chain->{
            Object result=chain.proceed();scheduleRefresh();return result;
        },Collection.class);
        for(String method:new String[]{"refreshPages","setEditMode"})
            installer.hook("com.flyme.systemui.controlcenter.qs.PagedUnifiedTileLayout",method,chain->{
                Object result=chain.proceed();scheduleRefresh();return result;
            },boolean.class);
        installer.hook("android.widget.LinearLayout","onMeasure",chain->{
            if(panelLookup.isEmpty())return chain.proceed();
            State state=findPanel((View)chain.getThisObject());
            if(state!=null)state.measure(View.MeasureSpec.getSize((Integer)chain.getArg(0)));
            return chain.proceed();
        },int.class,int.class);
        installer.hook("android.widget.LinearLayout","onLayout",chain->{
            Object result=chain.proceed();
            if(panelLookup.isEmpty())return result;
            State state=findPanel((View)chain.getThisObject());
            if(state!=null){state.laidOutExtent=state.desiredExtent();state.syncMinimum();}
            return result;
        },boolean.class,int.class,int.class,int.class,int.class);
        installer.hook(CONTROLLER,"setQsExpansion",chain->{
            Object result=chain.proceed();State state=state(chain.getThisObject());
            if(!rowAnimation.getAsBoolean()) {
                float amount=Math.max(0f,Math.min(1f,(1f-(Float)chain.getArg(0)-.57f)/.43f));
                state.row.setScaleX(.85f+.15f*amount);state.row.setScaleY(.85f+.15f*amount);
            }
            return result;
        },float.class);
        installer.hook(IMPL,"getQsMinExpansionHeight",chain->{
            int original=(Integer)chain.proceed();State state=findImpl(chain.getThisObject());
            if(state==null || !state.combined())return original;
            return CollapsedTileSelection.pendingMinimum(original,state.desiredExtent(),state.laidOutExtent);
        });
        installer.hook(QS,"setExpansionHeight",chain->{
            if(implLookup.isEmpty())return chain.proceed();
            Object controller=chain.getThisObject();State state=findImpl(qsPlugin.get(controller));
            if(state==null)return chain.proceed();
            if(state.qs.get()!=controller)state.qs=new WeakReference<>(controller);
            int desired = state.desiredExtent();
            if(state.syncing || (!state.managed && desired==0) || desired==state.laidOutExtent)return chain.proceed();
            float before=((Number)getHeight.invoke(controller)).floatValue();
            state.syncing=true;
            try{updateMin.invoke(controller);}finally{state.syncing=false;}
            float after=((Number)getHeight.invoke(controller)).floatValue();
            return before!=after && ((Float)chain.getArg(0))==before?chain.proceed(new Object[]{after}):chain.proceed();
        },float.class);
    }

    void refresh() {
        for(WeakReference<State> ref:new ArrayList<>(states.values())){
            State state=ref.get();if(state==null)continue;
            try{state.update();state.syncMinimum();}
            catch(ReflectiveOperationException | RuntimeException error){log.accept("Cannot refresh collapsed switch row",error);}
        }
    }
    private void scheduleRefresh(){if(queued)return;queued=true;handler.post(()->{queued=false;refresh();});}
    private State state(Object controller) throws ReflectiveOperationException {
        WeakReference<State> ref=states.get(controller);State state=ref==null?null:ref.get();
        if(state==null){
            LinearLayout panel = (LinearLayout)miniView.get(controller);
            state=new State(controller,panel);
            WeakReference<State> stateRef = new WeakReference<>(state);
            states.put(controller,stateRef);
            panelLookup.put(panel,stateRef);
        }
        return state;
    }
    private State findPanel(View panel){
        WeakReference<State> ref=panelLookup.get(panel);
        return ref==null?null:ref.get();
    }
    private State findImpl(Object impl){
        if(impl==null)return null;
        WeakReference<State> ref=implLookup.get(impl);
        return ref==null?null:ref.get();
    }
    private static Field field(Class<?> type,String name) throws NoSuchFieldException {
        for(Class<?> current=type;current!=null;current=current.getSuperclass()) {
            try{Field f=current.getDeclaredField(name);f.setAccessible(true);return f;}catch(NoSuchFieldException ignored){}
        }
        throw new NoSuchFieldException(type.getName()+"."+name);
    }
    private final class State implements View.OnAttachStateChangeListener {
        final WeakReference<Object> controller;
        final WeakReference<LinearLayout> panel;
        WeakReference<Object> owner=new WeakReference<>(null),qs=new WeakReference<>(null);
        final LinearLayout row;
        final List<Object> records=new ArrayList<>();
        List<CollapsedTileSelection.Tile> selected=List.of();
        int gap,height,laidOutExtent;
        boolean updating,syncing,managed;
        State(Object controller,LinearLayout panel){
            this.controller=new WeakReference<>(controller);this.panel=new WeakReference<>(panel);
            row=new LinearLayout(panel.getContext());row.setOrientation(LinearLayout.HORIZONTAL);row.setTag(ROW_TAG);
            row.setClipChildren(false);row.setClipToPadding(false);row.setVisibility(View.GONE);
            panel.addView(row,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0));
            panel.addOnAttachStateChangeListener(this);
        }
        boolean combined() throws ReflectiveOperationException {Object impl=owner.get();return impl!=null&&Boolean.TRUE.equals(value.invoke(classics.invoke(shade.get(impl)))) ;}
        int desiredExtent(){return row.getVisibility()==View.GONE?0:height+gap;}
        List<CollapsedTileSelection.Tile> selection() throws ReflectiveOperationException {
            Object c=controller.get();LinearLayout mini=panel.get();if(c==null||mini==null)return List.of();
            Object manager=positionsInstance.invoke(positionsCompanion,mini.getContext());
            List<CollapsedTileSelection.Tile> options=new ArrayList<>();
            for(Object tile:(Collection<?>)getTiles.invoke(host.get(c))){
                String spec=(String)getSpec.invoke(tile);Object p=getPosition.invoke(manager,spec);
                if(p!=null)options.add(new CollapsedTileSelection.Tile(tile,spec,posPage.getInt(p),posX.getInt(p),posY.getInt(p),posWidth.getInt(p),posHeight.getInt(p)));
            }
            return CollapsedTileSelection.firstFour(options);
        }
        void update() throws ReflectiveOperationException {
            LinearLayout mini=panel.get();Object c=controller.get();if(updating||mini==null||c==null)return;
            settings.accept(mini.getContext());updating=true;
            try{
                List<CollapsedTileSelection.Tile> next=enabled.getAsBoolean()&&combined()?selection():List.of();
                boolean same=next.size()==selected.size();
                for(int i=0;same&&i<next.size();i++)same=next.get(i).tile()==selected.get(i).tile()&&next.get(i).spec().equals(selected.get(i).spec());
                if(!same){
                    clear();
                    try{
                        for(int i=0;i<next.size();i++){
                            Object tile=next.get(i).tile(),rec=record.newInstance();View view=(View)square.newInstance(mini.getContext(),false,null);
                            TILE_SPECS.put(view,next.get(i).spec());
                            setTile.invoke(rec,tile);recordView.set(rec,view);viewPosition.invoke(view,i);setupAnimation.invoke(view,true);
                            if (stepOsSquareTile) {
                                centerStepOsSquareIcon(view);
                                view.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> centerStepOsSquareIcon(v));
                            }
                            records.add(rec);owned.put(rec,new WeakReference<>(this));
                            panelAdd.invoke(mini,rec);((List<Object>)miniRecords.get(c)).add(rec);
                            setListening.invoke(tile,mini,panelListening.getBoolean(mini));
                        }
                        if(!next.isEmpty())for(int i=next.size();i<4;i++)
                            row.addView(new View(mini.getContext()),new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.MATCH_PARENT,1f));
                        selected=next;
                    }catch(ReflectiveOperationException | RuntimeException error){clear();throw error;}
                }
                row.setVisibility(records.isEmpty()?View.GONE:View.VISIBLE);
                if(!records.isEmpty())managed=true;
                measure(mini.getMeasuredWidth());mini.requestLayout();
            }finally{updating=false;}
        }
        void measure(int width){
            LinearLayout mini=panel.get();if(mini==null||records.isEmpty())return;
            android.content.res.Resources res = mini.getResources();
            if (cachedMarginHId < 0) {
                cachedMarginHId = res.getIdentifier("qs_tile_margin_horizontal","dimen","com.android.systemui");
                cachedMarginVId = res.getIdentifier("qs_tile_margin_vertical","dimen","com.android.systemui");
                cachedIconSizeId = res.getIdentifier("qs_icon_size","dimen","com.android.systemui");
            }
            int nextGap=cachedMarginHId==0?Math.round(16*res.getDisplayMetrics().density):res.getDimensionPixelSize(cachedMarginHId);
            int nextVertical=cachedMarginVId==0?nextGap:res.getDimensionPixelSize(cachedMarginVId);
            int available=width-mini.getPaddingLeft()-mini.getPaddingRight();
            int nextHeight=available>3*nextGap?(available-3*nextGap)/4:height;
            if(nextHeight<=0){nextHeight=cachedIconSizeId==0?Math.round(72*res.getDisplayMetrics().density):3*res.getDimensionPixelSize(cachedIconSizeId);}
            int[] expanded=gridGeometry.apply(mini);
            if(expanded!=null) {nextGap=expanded[2];nextVertical=expanded[3];nextHeight=expanded[1];}
            gap=nextVertical;height=nextHeight;
            LinearLayout.LayoutParams lp=(LinearLayout.LayoutParams)row.getLayoutParams();
            if(lp.height!=height||lp.topMargin!=gap){lp.height=height;lp.topMargin=gap;row.setLayoutParams(lp);}
            for(int i=0;i<row.getChildCount();i++){
                View view=row.getChildAt(i);LinearLayout.LayoutParams p=(LinearLayout.LayoutParams)view.getLayoutParams();
                int start=i==0?0:nextGap;
                if(p.getMarginStart()!=start){p.setMarginStart(start);view.setLayoutParams(p);}
            }
        }
        void clear() throws ReflectiveOperationException {
            Object c=controller.get();LinearLayout mini=panel.get();
            for(Object rec:new ArrayList<>(records)){
                Object tile=recordTile.get(rec),cb=callback.get(rec);
                if(cb!=null)removeCallback.invoke(tile,cb);
                if(mini!=null){setListening.invoke(tile,mini,false);((List<?>)panelRecords.get(mini)).remove(rec);}
                if(c!=null)((List<?>)miniRecords.get(c)).remove(rec);
                owned.remove(rec);
            }
            records.clear();selected=List.of();row.removeAllViews();row.setVisibility(View.GONE);
        }
        void syncMinimum() throws ReflectiveOperationException {
            Object controller=qs.get();if(controller==null||syncing||!managed)return;
            syncing=true;
            try{float before=((Number)getHeight.invoke(controller)).floatValue();updateMin.invoke(controller);float after=((Number)getHeight.invoke(controller)).floatValue();if(before!=after)setHeight.invoke(controller,after);}
            finally{syncing=false;}
        }
        @Override public void onViewAttachedToWindow(View view){scheduleRefresh();}
        @Override public void onViewDetachedFromWindow(View view){try{clear();}catch(ReflectiveOperationException error){log.accept("Cannot detach collapsed switch row",error);}}
    }

    private void centerStepOsSquareIcon(View squareView) {
        if (!stepOsSquareTile || squareView == null || squareGetIcon == null) return;
        try {
            if (squareLabelVisible != null && squareLabelVisible.getBoolean(squareView)) {
                squareLabelVisible.setBoolean(squareView, false);
            }
            if (squareGetLabelContainer != null) {
                View lc = (View) squareGetLabelContainer.invoke(squareView);
                if (lc != null) {
                    if (lc.getParent() instanceof ViewGroup p) p.removeView(lc);
                    lc.setVisibility(View.GONE);
                }
            }
            if (tileSideView != null) {
                View sv = (View) tileSideView.get(squareView);
                if (sv != null && sv.getVisibility() != View.GONE) {
                    sv.setVisibility(View.GONE);
                }
            }
            View icon = (View) squareGetIcon.invoke(squareView);
            if (icon != null && squareIconSize != null) {
                int target = squareIconSize.getInt(squareView);
                if (target > 0) {
                    ViewGroup.LayoutParams lp = icon.getLayoutParams();
                    if (lp != null && (lp.width != target || lp.height != target)) {
                        lp.width = target;
                        lp.height = target;
                        icon.setLayoutParams(lp);
                        if (squareApplyConstraints != null) squareApplyConstraints.invoke(squareView);
                    }
                    // Also directly center icon & its inner mIcon if ConstraintLayout already laid out
                    int vw = squareView.getWidth(), vh = squareView.getHeight();
                    if (vw > 0 && vh > 0 && icon.getWidth() > 0 && icon.getHeight() > 0) {
                        int left = (vw - icon.getWidth()) / 2;
                        int top = (vh - icon.getHeight()) / 2;
                        if (icon.getLeft() != left || icon.getTop() != top) {
                            icon.layout(left, top, left + icon.getWidth(), top + icon.getHeight());
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
    }
}
