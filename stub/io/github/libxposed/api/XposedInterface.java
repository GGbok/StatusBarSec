package io.github.libxposed.api;

import java.lang.reflect.Executable;
import java.lang.reflect.Method;

public interface XposedInterface {

    int PRIORITY_DEFAULT = 50;
    int PRIORITY_LOWEST = Integer.MIN_VALUE;
    int PRIORITY_HIGHEST = Integer.MAX_VALUE;

    interface Chain {
        Object getThisObject();

        Object proceed() throws Throwable;

        Object proceed(Object[] args) throws Throwable;
    }

    interface Hooker {
        Object intercept(Chain chain) throws Throwable;
    }

    interface HookHandle {
        void unhook();

        String getId();
    }

    interface HookBuilder {
        HookBuilder setPriority(int priority);

        HookBuilder setExceptionMode(ExceptionMode mode);

        HookBuilder setId(String id);

        HookHandle intercept(Hooker hooker);
    }

    enum ExceptionMode {
        DEFAULT,
        PROTECTIVE,
        PASSTHROUGH
    }

    interface Invoker<T, U extends Executable> {
        Object invoke(Object thisObject, Object... args) throws Throwable;
    }

    HookBuilder hook(Executable origin);

    Invoker<?, Method> getInvoker(Method method);

    int getApiVersion();

    String getFrameworkName();

    String getFrameworkVersion();

    void log(int priority, String tag, String msg);

    void log(int priority, String tag, String msg, Throwable tr);
}
