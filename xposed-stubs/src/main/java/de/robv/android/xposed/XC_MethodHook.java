package de.robv.android.xposed;

import java.lang.reflect.Member;

/** Compile-only stub. */
public abstract class XC_MethodHook {
    public XC_MethodHook() {
    }

    public XC_MethodHook(int priority) {
    }

    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
    }

    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
    }

    public static final class MethodHookParam {
        public Member method;
        public Object thisObject;
        public Object[] args;

        private MethodHookParam() {
            throw new UnsupportedOperationException("Stub!");
        }

        public Object getResult() {
            throw new UnsupportedOperationException("Stub!");
        }

        public void setResult(Object result) {
            throw new UnsupportedOperationException("Stub!");
        }

        public Throwable getThrowable() {
            throw new UnsupportedOperationException("Stub!");
        }

        public boolean hasThrowable() {
            throw new UnsupportedOperationException("Stub!");
        }
    }

    public class Unhook {
        private Unhook() {
            throw new UnsupportedOperationException("Stub!");
        }

        public void unhook() {
            throw new UnsupportedOperationException("Stub!");
        }
    }
}
