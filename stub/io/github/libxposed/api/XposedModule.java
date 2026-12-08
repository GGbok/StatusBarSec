package io.github.libxposed.api;

import java.lang.reflect.Executable;
import java.lang.reflect.Method;

public abstract class XposedModule implements XposedInterface, XposedModuleInterface {

    @Override
    public int getApiVersion() {
        return 0;
    }

    @Override
    public String getFrameworkName() {
        return "";
    }

    @Override
    public String getFrameworkVersion() {
        return "";
    }

    @Override
    public HookBuilder hook(Executable origin) {
        return null;
    }

    @Override
    public Invoker<?, Method> getInvoker(Method method) {
        return null;
    }

    @Override
    public void log(int priority, String tag, String msg) {
    }

    @Override
    public void log(int priority, String tag, String msg, Throwable tr) {
    }
}
