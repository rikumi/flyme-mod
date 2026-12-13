package dev.rikumi.flymemod;

import android.content.Context;
import android.graphics.PointF;
import android.graphics.Point;
import android.view.MotionEvent;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class BackGestureSmartHooks {
    private final Class<?> handler, view, listener;
    private final Consumer<Context> settings;
    private final BooleanSupplier enabled;
    private final BiConsumer<String,Throwable> log;
    private final Field context, allowed, crossed, down, slop, animation, plugin, leftEdge, trackpad;
    private final Field handlingEnabled, useML, uiThread, edgeLeft, edgeRight, mlWidth;
    private final Method pilfer, updateML, executor, viewContext;
    private final Field startX, startY, triggerBackFlag, dragSlopPassed, swipeThreshold, leftPanel, listenerOwner;
    private final Method cancelGesture, cancelBack, vibrationEffect, vibrate;
    private final Field displaySize, leftInset, rightInset, vibrator, releaseVibration;
    private volatile Method cachedThresholdCrossed;
    private volatile Class<?> cachedBackAnimationClass;
    private volatile Object cachedVibrationEffect;
    private final float[] firstMoveScratch = new float[2];
    private final Map<Object, HandlerState> handlerStates = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<Object, ViewState> viewStates = Collections.synchronizedMap(new WeakHashMap<>());

    private static final class HandlerState {
        long serviceDownTime = Long.MIN_VALUE;
        int firstMoveVerdict; // 0 = undecided, 1 = accepted, -1 = rejected
    }

    private static final class ViewState {
        Object handlerOwner;
        int firstMoveVerdict; // 0 = undecided, 1 = accepted, -1 = rejected
        boolean hasBounds;
        float leftBound, rightBound;
    }

    private HandlerState handlerState(Object owner) {
        synchronized (handlerStates) {
            HandlerState state = handlerStates.get(owner);
            if (state == null) {
                state = new HandlerState();
                handlerStates.put(owner, state);
            }
            return state;
        }
    }

    private ViewState viewState(Object owner) {
        synchronized (viewStates) {
            ViewState state = viewStates.get(owner);
            if (state == null) {
                state = new ViewState();
                viewStates.put(owner, state);
            }
            return state;
        }
    }

    BackGestureSmartHooks(ClassLoader loader, Consumer<Context> settings, BooleanSupplier enabled,
                          BiConsumer<String,Throwable> log) throws ReflectiveOperationException {
        this.settings=settings; this.enabled=enabled; this.log=log;
        handler=loader.loadClass("com.android.systemui.navigationbar.gestural.EdgeBackGestureHandler");
        context=handler.getField("mContext"); allowed=handler.getField("mAllowGesture");
        crossed=handler.getField("mThresholdCrossed"); down=handler.getField("mDownPoint");
        slop=handler.getField("mTouchSlop"); animation=handler.getField("mBackAnimation");
        plugin=handler.getField("mEdgeBackPlugin");
        leftEdge=handler.getField("mIsOnLeftEdge"); trackpad=handler.getField("mIsTrackpadThreeFingerSwipe");
        handlingEnabled=handler.getField("mIsGestureHandlingEnabled"); useML=handler.getField("mUseMLModel");
        uiThread=handler.getField("mUiThreadContext"); executor=uiThread.getType().getMethod("getExecutor");
        edgeLeft=handler.getField("mEdgeWidthLeft"); edgeRight=handler.getField("mEdgeWidthRight");
        mlWidth=handler.getField("mMLEnableWidth");
        displaySize=handler.getField("mDisplaySize"); leftInset=handler.getField("mLeftInset"); rightInset=handler.getField("mRightInset");
        vibrator=handler.getField("mVibrator"); releaseVibration=handler.getField("mEdgeBackVibrateFeedBack");
        Class<?> effect=loader.loadClass("android.os.VibrationEffect");
        vibrationEffect=effect.getMethod("get",int.class);
        vibrate=vibrator.getType().getMethod("vibrate",effect);
        updateML=handler.getMethod("updateMLModelState");
        handler.getDeclaredMethod("getBackGesturePredictionsCategory",int.class,int.class,int.class);
        pilfer=handler.getDeclaredMethod("pilferPointers"); pilfer.setAccessible(true);
        view=loader.loadClass("com.flyme.systemui.navigationbar.gestural.EdgeBackView");
        viewContext=view.getMethod("getContext");
        if(view.getMethod("whetherTriggerBack",MotionEvent.class).getReturnType()!=void.class)
            throw new NoSuchMethodException("whetherTriggerBack must return void");
        startX=view.getField("mStartX"); startY=view.getField("mStartY");
        triggerBackFlag=view.getField("mTriggerBack");
        dragSlopPassed=view.getField("mDragSlopPassed"); swipeThreshold=view.getField("mSwipeThreshold");
        leftPanel=view.getField("mIsLeftPanel");
        cancelGesture=handler.getMethod("cancelGesture",MotionEvent.class);
        cancelBack=view.getMethod("cancelBack");
        listener=loader.loadClass(handler.getName()+"$SystemUIGestureListener");
        Field outer=null;
        for(Field field:listener.getDeclaredFields()) if(field.getType()==handler) { outer=field; break; }
        if(outer==null)throw new NoSuchFieldException("SystemUIGestureListener outer handler");
        outer.setAccessible(true); listenerOwner=outer;
    }

    void install(SignalHooks.Installer installer, Consumer<Method> deoptimize) throws ReflectiveOperationException {
        // These callers previously relied on deoptimization in the now-disabled width hook.
        deoptimize.accept(handler.getDeclaredMethod("onMotionEvent",MotionEvent.class));
        deoptimize.accept(handler.getDeclaredMethod("onInputEvent",android.view.InputEvent.class));
        deoptimize.accept(handler.getDeclaredMethod("lambda$updateGestureEvent$18",MotionEvent.class));
        deoptimize.accept(handler.getDeclaredMethod("isWithinTouchRegion",MotionEvent.class));
        deoptimize.accept(handler.getDeclaredMethod("updateIsEnabledInner"));
        deoptimize.accept(handler.getClassLoader().loadClass(handler.getName()+"$4")
                .getDeclaredMethod("onPropertiesChanged",handler.getClassLoader().loadClass("android.provider.DeviceConfig$Properties")));
        deoptimize.accept(listener.getDeclaredMethod("onGesturePreTriggerBefore",int.class,MotionEvent.class));
        deoptimize.accept(listener.getDeclaredMethod("onGesturePreTrigger",int.class,MotionEvent.class));
        deoptimize.accept(listener.getDeclaredMethod("onGestureTriggered",int.class,MotionEvent.class));
        deoptimize.accept(view.getDeclaredMethod("handleMoveEvent",MotionEvent.class));
        deoptimize.accept(view.getDeclaredMethod("onMotionEvent",MotionEvent.class));
        installer.hook(handler.getName(),"updateMLModelState",chain -> {
            Object owner=chain.getThisObject(); prepare(owner);
            if(!enabled.getAsBoolean())return chain.proceed();
            synchronized(owner) {
                boolean wasHandling=handlingEnabled.getBoolean(owner), wasML=useML.getBoolean(owner);
                // Let the native disabled branch release the classifier and clear its vocabulary.
                handlingEnabled.setBoolean(owner,false);
                try {
                    Object result=chain.proceed();
                    if(wasML)log.accept("SystemUI back gesture ML disabled and classifier released",null);
                    return result;
                } finally { handlingEnabled.setBoolean(owner,wasHandling); }
            }
        });
        installer.hook(handler.getName(),"getBackGesturePredictionsCategory",chain -> {
            prepare(chain.getThisObject());
            // Also cover admission before updateMLModelState and an in-flight model load.
            return enabled.getAsBoolean()?-1:chain.proceed();
        },int.class,int.class,int.class);
        installer.hook(handler.getName(),"isWithinTouchRegion",chain -> {
            Object owner=chain.getThisObject(); prepare(owner);
            return chain.proceed();
        },MotionEvent.class);
        installer.hook(listener.getName(),"onGesturePreTrigger",chain -> {
            int type=(Integer)chain.getArg(0);
            MotionEvent event=(MotionEvent)chain.getArg(1);
            if((type==3 || type==4) && event.getActionMasked()==MotionEvent.ACTION_DOWN)
                handlerState(listenerOwner.get(chain.getThisObject())).serviceDownTime=event.getDownTime();
            return chain.proceed();
        },int.class,MotionEvent.class);
        installer.hook(listener.getName(),"onGestureCanceled",chain -> {
            int type=(Integer)chain.getArg(0);
            if(type==3 || type==4) handlerState(listenerOwner.get(chain.getThisObject())).serviceDownTime=Long.MIN_VALUE;
            return chain.proceed();
        },int.class);
        installer.hook(handler.getName(),"onMotionEvent",chain -> {
            Object owner=chain.getThisObject();
            MotionEvent event=(MotionEvent)chain.getArg(0);
            int action=event.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN) prepare(owner);
            boolean on=enabled.getAsBoolean();
            HandlerState hState=handlerState(owner);
            if(action==MotionEvent.ACTION_DOWN) {
                Object ownedView=plugin.get(owner);
                if(view.isInstance(ownedView)) viewState(ownedView).handlerOwner=owner;
                hState.firstMoveVerdict=0;
                if(event.getDownTime()!=hState.serviceDownTime) hState.serviceDownTime=Long.MIN_VALUE;
            } else if(on && action==MotionEvent.ACTION_MOVE) {
                if(hState.firstMoveVerdict==0) {
                    boolean fromService=event.getDownTime()==hState.serviceDownTime;
                    PointF origin=(PointF)down.get(owner);
                    float moveSlop=fromService?0f:slop.getFloat(owner);
                    if(BackGestureMotion.firstDisplacement(event,origin.x,origin.y,false,moveSlop,firstMoveScratch)) {
                        // Flyme forwards MOVE only after system_server accepts the real first sample.
                        boolean horizontal=fromService || (trackpad.getBoolean(owner)
                                ? BackGestureDirectionPolicy.isHorizontalFirstMove(firstMoveScratch[0],firstMoveScratch[1])
                                : BackGestureDirectionPolicy.isInwardFirstMove(firstMoveScratch[0],firstMoveScratch[1],leftEdge.getBoolean(owner)));
                        hState.firstMoveVerdict=horizontal?1:-1;
                        if(!horizontal && allowed.getBoolean(owner)) cancelGesture.invoke(owner,event);
                    }
                }
                int verdict=hState.firstMoveVerdict;
                if(verdict!=0) {
                    Object currentPlugin=plugin.get(owner);
                    if(view.isInstance(currentPlugin)) {
                        ViewState vState=viewState(currentPlugin);
                        vState.handlerOwner=owner;
                        vState.firstMoveVerdict=verdict;
                    }
                    if(verdict>0 && allowed.getBoolean(owner) && !crossed.getBoolean(owner)) {
                        PointF origin=(PointF)down.get(owner);
                        float dx=event.getX()-origin.x, dy=event.getY()-origin.y;
                        float s=slop.getFloat(owner);
                        if(dx*dx+dy*dy>s*s) {
                            Object backAnimation=animation.get(owner);
                            if(backAnimation==null) pilfer.invoke(owner);
                            else invokeThresholdCrossed(backAnimation);
                            crossed.setBoolean(owner,true);
                        }
                    }
                }
            }
            try { return chain.proceed(); }
            finally {
                if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) {
                    hState.firstMoveVerdict=0;
                    hState.serviceDownTime=Long.MIN_VALUE;
                }
            }
        },MotionEvent.class);
        installer.hook(view.getName(),"onMotionEvent",chain -> {
            Object owner=chain.getThisObject();
            MotionEvent event=(MotionEvent)chain.getArg(0);
            int action=event.getActionMasked();
            boolean on=enabled.getAsBoolean();
            ViewState vState=viewState(owner);
            if(!on && action!=MotionEvent.ACTION_DOWN) return chain.proceed();
            synchronized(owner) {
                if(action==MotionEvent.ACTION_DOWN) {
                    vState.firstMoveVerdict=0;
                    Object handlerOwner=vState.handlerOwner;
                    if(handlerOwner!=null) {
                        vState.leftBound=edgeLeft.getInt(handlerOwner)+leftInset.getInt(handlerOwner);
                        vState.rightBound=((Point)displaySize.get(handlerOwner)).x-edgeRight.getInt(handlerOwner)-rightInset.getInt(handlerOwner);
                        vState.hasBounds=true;
                    } else {
                        vState.hasBounds=false;
                    }
                }
                else if(on && action==MotionEvent.ACTION_MOVE && vState.firstMoveVerdict==0) {
                    if(BackGestureMotion.firstDisplacement(event,startX.getFloat(owner),startY.getFloat(owner),false,swipeThreshold.getFloat(owner),firstMoveScratch)) {
                        vState.firstMoveVerdict=BackGestureDirectionPolicy.isInwardFirstMove(firstMoveScratch[0],firstMoveScratch[1],leftPanel.getBoolean(owner))?1:-1;
                    }
                }
                if(on && action==MotionEvent.ACTION_UP) updateBoundary(owner,vState,event,false);
                Object handlerOwner=vState.handlerOwner;
                boolean suppress=on && action==MotionEvent.ACTION_UP && handlerOwner!=null;
                boolean previous=suppress && releaseVibration.getBoolean(handlerOwner);
                if(suppress)releaseVibration.setBoolean(handlerOwner,false);
                try { return chain.proceed(); }
                finally {
                    if(suppress)releaseVibration.setBoolean(handlerOwner,previous);
                    if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) {
                        vState.firstMoveVerdict=0;
                        vState.hasBounds=false;
                    }
                }
            }
        },MotionEvent.class);
        // Admission inside the native 12dp band must never bypass our final verdict.
        installer.hook(view.getName(),"triggerBack",chain -> {
            Object owner=chain.getThisObject();
            if(enabled.getAsBoolean()) {
                ViewState vState=viewState(owner);
                if(vState.firstMoveVerdict<=0 || !vState.hasBounds || !triggerBackFlag.getBoolean(owner)) {
                    triggerBackFlag.setBoolean(owner,false);
                    cancelBack.invoke(owner);
                    return null;
                }
            }
            return chain.proceed();
        });
        installer.hook(view.getName(),"whetherTriggerBack",chain -> {
            Object owner=chain.getThisObject(); settings.accept((Context)viewContext.invoke(owner));
            if(!enabled.getAsBoolean())return chain.proceed();
            MotionEvent event=(MotionEvent)chain.getArg(0);
            ViewState vState=viewState(owner);
            synchronized(owner) {
                if(vState.firstMoveVerdict<0) {
                    triggerBackFlag.setBoolean(owner,false);
                    return null;
                }
                if(vState.firstMoveVerdict<=0)return null;
                updateBoundary(owner,vState,event,true);
                return null;
            }
        },MotionEvent.class);
        log.accept("SystemUI side gesture hooks registered: enabled="+enabled.getAsBoolean()+" ML bypass independent of width",null);
    }

    private void invokeThresholdCrossed(Object backAnimation) throws ReflectiveOperationException {
        Class<?> cls=backAnimation.getClass();
        Method method=cachedThresholdCrossed;
        if(method==null || cachedBackAnimationClass!=cls) {
            method=cls.getMethod("onThresholdCrossed");
            cachedThresholdCrossed=method;
            cachedBackAnimationClass=cls;
        }
        method.invoke(backAnimation);
    }

    private void updateBoundary(Object owner, ViewState vState, MotionEvent event, boolean feedback) throws ReflectiveOperationException {
        Object handlerOwner=vState.handlerOwner;
        if(!vState.hasBounds || handlerOwner==null) {
            triggerBackFlag.setBoolean(owner,false);
            return;
        }
        boolean wasOutside=triggerBackFlag.getBoolean(owner);
        boolean outside=vState.firstMoveVerdict>0
                && (leftPanel.getBoolean(owner)?event.getX()>vState.leftBound:event.getX()<vState.rightBound);
        triggerBackFlag.setBoolean(owner,outside);
        if(outside)dragSlopPassed.setBoolean(owner,true);
        if(feedback && outside && !wasOutside) {
            Object effect=cachedVibrationEffect;
            if(effect==null) {
                effect=vibrationEffect.invoke(null,31025);
                cachedVibrationEffect=effect;
            }
            vibrate.invoke(vibrator.get(handlerOwner),effect);
        }
    }

    private void prepare(Object owner) throws IllegalAccessException {
        handlerState(owner);
        settings.accept((Context)context.get(owner));
    }

    void refresh() {
        ArrayList<Object> current;
        synchronized(handlerStates) { current=new ArrayList<>(handlerStates.keySet()); }
        for(Object owner:current) {
            try {
                ((Executor)executor.invoke(uiThread.get(owner))).execute(() -> {
                    try { updateML.invoke(owner); }
                    catch(ReflectiveOperationException error) { log.accept("Cannot refresh back gesture ML policy",error); }
                });
            } catch(ReflectiveOperationException error) { log.accept("Cannot schedule back gesture ML policy",error); }
        }
    }

    static double distance(float x,float y,float startX,float startY) {
        return Math.hypot(x-startX,y-startY);
    }
}
