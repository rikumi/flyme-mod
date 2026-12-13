package dev.rikumi.flymemod;

import java.lang.reflect.Executable;
import java.util.Arrays;
import java.util.List;
import io.github.libxposed.api.XposedInterface;

final class ImageDrawHookChain implements XposedInterface.Hooker {
    private volatile XposedInterface.Hooker[] hooks = new XposedInterface.Hooker[0];
    private final ThreadLocal<Call> reusable = new ThreadLocal<>();

    synchronized boolean add(XposedInterface.Hooker hook) {
        XposedInterface.Hooker[] next = Arrays.copyOf(hooks, hooks.length + 1);
        next[next.length - 1] = hook;
        hooks = next;
        return next.length == 1;
    }

    @Override public Object intercept(XposedInterface.Chain chain) throws Throwable {
        XposedInterface.Hooker[] active = hooks;
        if (active.length == 0) return chain.proceed();
        if (active.length == 1) return active[0].intercept(chain);
        Call pooled = reusable.get();
        if (pooled != null && !pooled.inUse) {
            pooled.reset(chain, active);
            try { return pooled.proceed(); }
            finally { pooled.release(); }
        }
        if (pooled == null) {
            pooled = new Call();
            reusable.set(pooled);
            pooled.reset(chain, active);
            try { return pooled.proceed(); }
            finally { pooled.release(); }
        }
        Call nested = new Call();
        nested.reset(chain, active);
        try { return nested.proceed(); }
        finally { nested.release(); }
    }

    private static final class Call implements XposedInterface.Chain {
        XposedInterface.Chain original;
        XposedInterface.Hooker[] hooks;
        boolean inUse;
        int next;
        boolean receiverChanged;
        Object receiver;
        Object[] args;

        void reset(XposedInterface.Chain original, XposedInterface.Hooker[] hooks) {
            this.original = original;
            this.hooks = hooks;
            this.inUse = true;
            this.next = 0;
            this.receiverChanged = false;
            this.receiver = null;
            this.args = null;
        }

        void release() {
            this.original = null;
            this.hooks = null;
            this.receiver = null;
            this.args = null;
            this.receiverChanged = false;
            this.next = 0;
            this.inUse = false;
        }

        public Executable getExecutable() { return original.getExecutable(); }
        public Object getThisObject() { return receiverChanged ? receiver : original.getThisObject(); }
        public List<Object> getArgs() { return args == null ? original.getArgs() : Arrays.asList(args); }
        public Object getArg(int index) { return args == null ? original.getArg(index) : args[index]; }

        public Object proceed() throws Throwable {
            int index = next;
            if (index == hooks.length) {
                if (receiverChanged) return args == null ? original.proceedWith(receiver)
                        : original.proceedWith(receiver, args);
                return args == null ? original.proceed() : original.proceed(args);
            }
            next = index + 1;
            try { return hooks[index].intercept(this); }
            finally { next = index; }
        }

        public Object proceed(Object[] replacement) throws Throwable {
            Object[] previous = args;
            args = replacement;
            try { return proceed(); }
            finally { args = previous; }
        }

        public Object proceedWith(Object replacement) throws Throwable {
            Object previous = receiver;
            boolean changed = receiverChanged;
            receiver = replacement;
            receiverChanged = true;
            try { return proceed(); }
            finally { receiver = previous; receiverChanged = changed; }
        }

        public Object proceedWith(Object replacement, Object[] arguments) throws Throwable {
            Object[] previous = args;
            args = arguments;
            try { return proceedWith(replacement); }
            finally { args = previous; }
        }
    }
}
