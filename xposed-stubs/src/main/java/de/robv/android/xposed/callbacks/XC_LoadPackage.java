package de.robv.android.xposed.callbacks;

/** Compile-only stub. */
public abstract class XC_LoadPackage {
    private XC_LoadPackage() {
        throw new UnsupportedOperationException("Stub!");
    }

    public static final class LoadPackageParam {
        public String packageName;
        public String processName;
        public ClassLoader classLoader;
        public boolean isFirstApplication;

        private LoadPackageParam() {
            throw new UnsupportedOperationException("Stub!");
        }
    }
}
