package io.github.libxposed.api;

public interface XposedModuleInterface {

    interface ModuleLoadedParam {
        String getProcessName();
    }

    interface PackageLoadedParam {
        String getPackageName();
    }

    interface PackageReadyParam extends PackageLoadedParam {
        ClassLoader getClassLoader();
    }

    interface SystemServerStartingParam {
        ClassLoader getClassLoader();
    }

    default void onModuleLoaded(ModuleLoadedParam param) {
    }

    default void onPackageLoaded(PackageLoadedParam param) {
    }

    default void onPackageReady(PackageReadyParam param) {
    }

    default void onSystemServerStarting(SystemServerStartingParam param) {
    }
}
