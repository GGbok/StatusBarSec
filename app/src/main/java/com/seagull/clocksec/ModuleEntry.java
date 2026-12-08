package com.seagull.clocksec;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

public final class ModuleEntry extends XposedModule {

    private static final String TAG = "ClockSec";
    private static final String PKG = "com.android.systemui";
    private static final String PROC = "com.android.systemui";
    private static final String CLOCK_CLASS = "com.android.systemui.statusbar.views.MiuiClock";

    private static final Pattern HHMM = Pattern.compile("(?<!\\d)(\\d{1,2}):(\\d{2})(?!\\d|:)");
    private static final Pattern ALREADY = Pattern.compile("\\d{1,2}:\\d{2}:\\d{2}");

    /** RECEIVER_EXPORTED = 2，API 33 才有该常量，用字面量 + 反射调用以兼容 android.jar 29 编译 */
    private static final int RECEIVER_EXPORTED = 2;

    /** 息屏后的主循环间隔：不做任何事，只降频巡检，开销可忽略 */
    private static final long IDLE_INTERVAL_MS = 5000L;

    /**
     * 所有见过的 clock 实例，弱引用。
     * 单个实例专属的 Runnable 会随 View 树重建失效（旧实例被回收后链就断了），
     * 所以改成「一个主循环 + 一个弱引用集合」，新实例由 updateTime 自动入集合。
     */
    private final Set<Object> clocks = Collections.newSetFromMap(new WeakHashMap<Object, Boolean>());

    private volatile String processName;
    private volatile boolean screenOn = true;
    private volatile long tickCount;

    private boolean screenGateInstalled;
    private boolean loopStarted;
    private Handler handler;
    private Method updateTime;
    private XposedInterface.Invoker<?, Method> invoker;

    private final Runnable globalTick = new Runnable() {
        @Override
        public void run() {
            List<Object> snapshot;
            synchronized (clocks) {
                snapshot = new ArrayList<>(clocks);
            }
            try {
                if (screenOn) {
                    for (Object c : snapshot) {
                        if (c instanceof View && ((View) c).isShown()) {
                            tickCount++;
                            invoker.invoke(c);
                        }
                    }
                }
            } catch (Throwable ignored) {
                // 单次刷新失败不影响循环
            } finally {
                boolean awake = screenOn && !snapshot.isEmpty();
                long delay = awake ? (1000L - (System.currentTimeMillis() % 1000L)) : IDLE_INTERVAL_MS;
                handler.postDelayed(this, delay);
            }
        }
    };

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        processName = param.getProcessName();
        log(Log.INFO, TAG, "event=module_loaded process=" + processName
                + " api=" + getApiVersion()
                + " framework=" + getFrameworkName() + "/" + getFrameworkVersion());
    }

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
        if (!PKG.equals(param.getPackageName()) || !PROC.equals(processName)) {
            return;
        }
        try {
            Class<?> clock = param.getClassLoader().loadClass(CLOCK_CLASS);
            updateTime = clock.getDeclaredMethod("updateTime");
            updateTime.setAccessible(true);

            hook(updateTime)
                    .setId("miuiclock_seconds")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept(chain -> {
                        Object self = chain.getThisObject();
                        Object result = chain.proceed();
                        if (self instanceof TextView) {
                            TextView tv = (TextView) self;
                            CharSequence before = tv.getText();
                            CharSequence after = injectSeconds(before);
                            if (after != null && !after.equals(before)) {
                                tv.setText(after);
                            }
                            registerClock(self);
                        }
                        return result;
                    });

            log(Log.INFO, TAG, "event=hook_registered target=" + CLOCK_CLASS + ".updateTime");

            // 关键：updateTime 只有系统每分钟调一次，新实例接不上会一直没秒。
            // 在 attach 时注册实例并立即刷新一次，保证解锁/重建后 1 秒内就显秒。
            Method attach = clock.getDeclaredMethod("onAttachedToWindow");
            attach.setAccessible(true);
            hook(attach)
                    .setId("miuiclock_attach")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        Object self = chain.getThisObject();
                        if (self instanceof TextView) {
                            registerClock(self);
                            try {
                                updateTime.invoke(self);
                            } catch (Throwable ignored) {
                                // 首次刷新失败无妨，主循环下一轮会补
                            }
                        }
                        return result;
                    });
            log(Log.INFO, TAG, "event=attach_hook_registered target=" + CLOCK_CLASS + ".onAttachedToWindow");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "event=install_failed", t);
        }
    }

    private void registerClock(Object clock) {
        if (clock instanceof View) {
            installScreenGate(((View) clock).getContext());
        }
        boolean first;
        synchronized (clocks) {
            clocks.add(clock);
            if (handler == null) {
                handler = new Handler(Looper.getMainLooper());
            }
            if (invoker == null) {
                invoker = getInvoker(updateTime);
            }
            first = !loopStarted;
            loopStarted = true;
        }
        if (first) {
            handler.post(globalTick);
            log(Log.INFO, TAG, "event=loop_started clock=" + clock.getClass().getName());
        }
    }

    /**
     * 屏幕熄灭时全局循环降频到 5 秒一次空巡检，亮屏时立即恢复 1 秒对齐整秒。
     * View.isShown() 只反映视图树可见性，不反映屏幕开关状态，所以必须单独监听 SCREEN_ON/OFF。
     */
    private void installScreenGate(Context ctx) {
        if (screenGateInstalled || ctx == null) {
            return;
        }
        synchronized (this) {
            if (screenGateInstalled) {
                return;
            }
            try {
                PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                screenOn = pm == null || pm.isInteractive();
            } catch (Throwable ignored) {
                screenOn = true;
            }

            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_SCREEN_OFF);

            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    boolean on = Intent.ACTION_SCREEN_ON.equals(intent.getAction());
                    if (on == screenOn) {
                        return;
                    }
                    screenOn = on;
                    log(Log.INFO, TAG, "event=screen state=" + (on ? "on" : "off")
                            + " count=" + tickCount);
                    Handler h = handler;
                    if (on && h != null) {
                        // 亮屏立刻刷新一次，不等下一轮巡检
                        h.removeCallbacks(globalTick);
                        h.post(globalTick);
                    }
                }
            };

            try {
                Context.class.getMethod("registerReceiver", BroadcastReceiver.class,
                                IntentFilter.class, int.class)
                        .invoke(ctx, receiver, filter, RECEIVER_EXPORTED);
            } catch (Throwable t) {
                ctx.registerReceiver(receiver, filter);
            }
            screenGateInstalled = true;
            log(Log.INFO, TAG, "event=screen_gate_installed initial_screen_on=" + screenOn);
        }
    }

    private static CharSequence injectSeconds(CharSequence base) {
        if (base == null) {
            return null;
        }
        String s = base.toString();
        if (ALREADY.matcher(s).find()) {
            return base;
        }
        Matcher m = HHMM.matcher(s);
        if (!m.find()) {
            return base;
        }
        int sec = Calendar.getInstance().get(Calendar.SECOND);
        String ss = String.format(Locale.ROOT, "%02d", sec);
        int end = m.end();
        return s.substring(0, end) + ":" + ss + s.substring(end);
    }
}
