package com.seagull.clocksec;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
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
    private static final String KEYGUARD_STATUS_BAR_CLASS =
            "com.android.systemui.statusbar.phone.MiuiKeyguardStatusBarView";

    private static final Pattern HHMM = Pattern.compile("(?<!\\d)(\\d{1,2}):(\\d{2})(?!\\d|:)");
    private static final Pattern ALREADY = Pattern.compile("(?<!\\d)\\d{1,2}:\\d{2}:(\\d{2})(?!\\d)");

    /** RECEIVER_NOT_EXPORTED = 4，API 33+ 常量，监听系统广播无需导出 */
    private static final int RECEIVER_NOT_EXPORTED = 4;

    /**
     * 整秒后正向偏移 10ms：
     * 覆盖单调时钟 (uptimeMillis) 与墙上时钟 (currentTimeMillis) 的毫秒截断与实测抖动（1~5ms），
     * 避免落在 .999ms 处导致跳秒，同时将相对真实时间的固定相位偏移控制在 10ms 以内。
     */
    private static final long TICK_PHASE_MS = 10L;

    /** 预生成 00~59 与 :00~:59 字符串，避免每秒格式化分配对象 */
    private static final String[] TWO_DIGITS = new String[60];
    private static final String[] COLON_SECONDS = new String[60];

    static {
        for (int i = 0; i < 60; i++) {
            char hi = (char) ('0' + (i / 10));
            char lo = (char) ('0' + (i % 10));
            TWO_DIGITS[i] = new String(new char[]{hi, lo});
            COLON_SECONDS[i] = new String(new char[]{':', hi, lo});
        }
    }

    /**
     * 所有见过的 clock 实例，弱引用。
     * 单个实例专属的 Runnable 会随 View 树重建失效（旧实例被回收后链就断了），
     * 所以采用「一个主循环 + 一个弱引用集合」，新实例由 updateTime/attach 自动入集合。
     */
    private final Set<Object> clocks = Collections.newSetFromMap(new WeakHashMap<Object, Boolean>());

    private volatile String processName;
    private volatile boolean screenOn = true;
    private volatile boolean screenGateInstalled;
    private volatile long tickCount;

    private boolean loopScheduled;
    private Handler handler;
    private Method updateTime;
    private volatile XposedInterface.Invoker<?, Method> invoker;

    // 反射缓存：用于在 MiuiClock.updateTime() 执行前将共享 mCalendar 原子同步到当前时间戳，
    // 彻底杜绝跨分钟或刚亮屏解锁时 HH:mm 与 :ss 不同步
    private Field controllerField;
    private Field calendarField;
    private Field demoModeField;
    private Method setTimeInMillisMethod;

    private final Runnable globalTick = new Runnable() {
        @Override
        public void run() {
            long startMs = System.currentTimeMillis();
            List<Object> snapshot;
            synchronized (clocks) {
                if (!screenOn || clocks.isEmpty()) {
                    loopScheduled = false;
                    return;
                }
                // 保持 loopScheduled = true，防止 inv.invoke(c) -> registerClock(self) 同步重入时误判循环未启动
                loopScheduled = true;
                snapshot = new ArrayList<>(clocks);
            }
            try {
                XposedInterface.Invoker<?, Method> inv = invoker;
                if (screenOn && inv != null) {
                    for (Object c : snapshot) {
                        if (c instanceof View) {
                            View v = (View) c;
                            // 仅刷新已挂载且自身为 VISIBLE 的时钟（跳过横屏等长期 GONE 占位控件，
                            // 同时兼容父容器隐藏导致 isShown()==false 的通知栏/桌面状态栏时钟）
                            if (v.isAttachedToWindow() && v.getVisibility() == View.VISIBLE) {
                                try {
                                    tickCount++;
                                    inv.invoke(c);
                                } catch (Throwable ignored) {
                                    // 单个时钟实例刷新失败不影响其余实例
                                }
                            }
                        }
                    }
                }
            } finally {
                synchronized (clocks) {
                    if (screenOn && !clocks.isEmpty()) {
                        long nextTarget = ((startMs / 1000L) + 1L) * 1000L + TICK_PHASE_MS;
                        long nowAfter = System.currentTimeMillis();
                        long delay = nextTarget - nowAfter;
                        if (delay < 1L) {
                            delay = 1L;
                        } else if (delay > 1000L + TICK_PHASE_MS) {
                            // 应对系统时间回拨，防止定时器长时间停摆
                            delay = 1000L - (nowAfter % 1000L) + TICK_PHASE_MS;
                        }
                        scheduleTickLocked(delay);
                    } else {
                        loopScheduled = false;
                    }
                }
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
            initCalendarSyncReflection(clock);
            updateTime = clock.getDeclaredMethod("updateTime");
            updateTime.setAccessible(true);

            hook(updateTime)
                    .setId("miuiclock_seconds")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept(chain -> {
                        Object self = chain.getThisObject();
                        long nowMs = System.currentTimeMillis();
                        syncControllerCalendar(self, nowMs);
                        Object result = chain.proceed();
                        if (self instanceof TextView) {
                            TextView tv = (TextView) self;
                            CharSequence before = tv.getText();
                            CharSequence after = injectSeconds(before, nowMs);
                            if (after != null && after != before && !TextUtils.equals(after, before)) {
                                tv.setText(after);
                            }
                            registerClock(self);
                        }
                        return result;
                    });

            invoker = getInvoker(updateTime);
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
                                XposedInterface.Invoker<?, Method> inv = invoker;
                                if (inv != null) {
                                    inv.invoke(self);
                                }
                            } catch (Throwable ignored) {
                                // 首次刷新失败无妨，主循环下一轮会补
                            }
                        }
                        return result;
                    });
            log(Log.INFO, TAG, "event=attach_hook_registered target=" + CLOCK_CLASS + ".onAttachedToWindow");

            // 关键：锁屏时 HomeStatusBarViewBinderInjector.hideClock() 会把桌面 MiuiClock 自身
            // 设为 INVISIBLE（被主循环跳过以省电）；解锁调用 showClock() -> setPolicyVisibility(0)
            // -> updateClockVisibility() 恢复可见时，原方法不会调用 updateTime()。
            // 在恢复 VISIBLE 的同一帧内同步刷新一次，实现零旧时间闪现且隐藏期零轮询开销。
            try {
                Method updateVis = clock.getDeclaredMethod("updateClockVisibility");
                updateVis.setAccessible(true);
                hook(updateVis)
                        .setId("miuiclock_visibility")
                        .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                        .intercept(chain -> {
                            Object self = chain.getThisObject();
                            int beforeVis = (self instanceof View) ? ((View) self).getVisibility() : View.GONE;
                            Object result = chain.proceed();
                            if (self instanceof View) {
                                View v = (View) self;
                                if (beforeVis != View.VISIBLE && v.getVisibility() == View.VISIBLE) {
                                    registerClock(self);
                                    XposedInterface.Invoker<?, Method> inv = invoker;
                                    if (inv != null) {
                                        try {
                                            inv.invoke(self);
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                }
                            }
                            return result;
                        });
                log(Log.INFO, TAG, "event=visibility_hook_registered target=" + CLOCK_CLASS + ".updateClockVisibility");
            } catch (Throwable t) {
                log(Log.ERROR, TAG, "event=visibility_hook_failed", t);
            }
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "event=install_failed", t);
        }

        installKeyguardStatusBarClockHook(param.getClassLoader());
    }

    private void initCalendarSyncReflection(Class<?> clockClass) {
        try {
            Field cf = clockClass.getDeclaredField("mMiuiStatusBarClockController");
            cf.setAccessible(true);
            Class<?> ctrlClass = cf.getType();
            Field calF = ctrlClass.getDeclaredField("mCalendar");
            calF.setAccessible(true);
            Field demoF = ctrlClass.getDeclaredField("mDemoMode");
            demoF.setAccessible(true);
            Method setTime = calF.getType().getMethod("setTimeInMillis", long.class);
            setTime.setAccessible(true);
            controllerField = cf;
            calendarField = calF;
            demoModeField = demoF;
            setTimeInMillisMethod = setTime;
        } catch (Throwable ignored) {
            // 反射不可用时自动降级，不影响主流程
        }
    }

    private void syncControllerCalendar(Object clock, long nowMs) {
        Field cf = controllerField;
        Field calF = calendarField;
        Method setTime = setTimeInMillisMethod;
        if (clock == null || cf == null || calF == null || setTime == null) {
            return;
        }
        try {
            Object ctrl = cf.get(clock);
            if (ctrl == null) {
                return;
            }
            Field demoF = demoModeField;
            if (demoF != null && demoF.getBoolean(ctrl)) {
                return;
            }
            Object cal = calF.get(ctrl);
            if (cal != null) {
                setTime.invoke(cal, nowMs);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 启用锁屏左上角状态栏自带的 MiuiClock（app:id/keyguard_clock），
     * 无需侵入式修改锁屏艺术大时钟排版，兼容全部 HyperOS 锁屏样式与景深壁纸，且息屏/AOD 自动隐藏零额外开销。
     */
    private void installKeyguardStatusBarClockHook(ClassLoader cl) {
        try {
            Class<?> ksb = cl.loadClass(KEYGUARD_STATUS_BAR_CLASS);
            Method setShowClock = ksb.getDeclaredMethod("setKeyguardStatusBarClock", boolean.class);
            setShowClock.setAccessible(true);
            XposedInterface.Invoker<?, Method> setShowInvoker = getInvoker(setShowClock);

            hook(setShowClock)
                    .setId("keyguard_statusbar_clock_force_show")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept(chain -> chain.proceed(new Object[]{Boolean.TRUE}));

            Method ksbAttach = ksb.getDeclaredMethod("onAttachedToWindow");
            ksbAttach.setAccessible(true);
            hook(ksbAttach)
                    .setId("keyguard_statusbar_attach")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        Object self = chain.getThisObject();
                        if (self != null) {
                            try {
                                setShowInvoker.invoke(self, Boolean.TRUE);
                            } catch (Throwable ignored) {
                                // 忽略单次初始化失败
                            }
                        }
                        return result;
                    });

            log(Log.INFO, TAG, "event=keyguard_clock_hook_registered target=" + KEYGUARD_STATUS_BAR_CLASS);
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "event=keyguard_clock_hook_failed", t);
        }
    }

    private void registerClock(Object clock) {
        if (!screenGateInstalled && clock instanceof View) {
            installScreenGate(((View) clock).getContext());
        }
        boolean started = false;
        synchronized (clocks) {
            if (!clocks.contains(clock)) {
                clocks.add(clock);
            }
            if (handler == null) {
                handler = new Handler(Looper.getMainLooper());
            }
            if (invoker == null && updateTime != null) {
                invoker = getInvoker(updateTime);
            }
            if (screenOn && !loopScheduled) {
                scheduleTickLocked(0L);
                started = true;
            }
        }
        if (started) {
            log(Log.INFO, TAG, "event=loop_started clock=" + clock.getClass().getName());
        }
    }

    private void scheduleTickLocked(long delayMs) {
        if (handler == null) {
            handler = new Handler(Looper.getMainLooper());
        }
        handler.removeCallbacks(globalTick);
        if (screenOn && !clocks.isEmpty()) {
            loopScheduled = true;
            handler.postDelayed(globalTick, delayMs);
        } else {
            loopScheduled = false;
        }
    }

    private void cancelTickLocked() {
        loopScheduled = false;
        if (handler != null) {
            handler.removeCallbacks(globalTick);
        }
    }

    /**
     * 屏幕熄灭时彻底取消主循环（零唤醒），亮屏时立即触发刷新并恢复按整秒+10ms对齐。
     */
    private void installScreenGate(Context ctx) {
        if (screenGateInstalled || ctx == null) {
            return;
        }
        synchronized (this) {
            if (screenGateInstalled) {
                return;
            }
            Context appCtx = ctx.getApplicationContext();
            if (appCtx == null) {
                appCtx = ctx;
            }
            try {
                PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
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
                    if (intent == null) {
                        return;
                    }
                    String action = intent.getAction();
                    boolean on;
                    if (Intent.ACTION_SCREEN_ON.equals(action)) {
                        on = true;
                    } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                        on = false;
                    } else {
                        return;
                    }
                    if (on == screenOn) {
                        return;
                    }
                    screenOn = on;
                    log(Log.INFO, TAG, "event=screen state=" + (on ? "on" : "off")
                            + " count=" + tickCount);
                    synchronized (clocks) {
                        if (on) {
                            scheduleTickLocked(0L);
                        } else {
                            cancelTickLocked();
                        }
                    }
                }
            };

            boolean registered = false;
            try {
                Context.class.getMethod("registerReceiver", BroadcastReceiver.class,
                                IntentFilter.class, int.class)
                        .invoke(appCtx, receiver, filter, RECEIVER_NOT_EXPORTED);
                registered = true;
            } catch (Throwable t) {
                try {
                    appCtx.registerReceiver(receiver, filter);
                    registered = true;
                } catch (Throwable t2) {
                    log(Log.ERROR, TAG, "event=screen_gate_failed", t2);
                }
            }
            screenGateInstalled = true;
            log(Log.INFO, TAG, "event=screen_gate_installed registered=" + registered
                    + " initial_screen_on=" + screenOn);
        }
    }

    private static CharSequence injectSeconds(CharSequence base, long nowMs) {
        if (base == null || base.length() == 0) {
            return base;
        }
        int sec = (int) ((nowMs / 1000L) % 60L);
        if (sec < 0) {
            sec += 60;
        }
        String s = base.toString();

        Matcher already = ALREADY.matcher(s);
        if (already.find()) {
            int secStart = already.start(1);
            int secEnd = already.end(1);
            String ss = TWO_DIGITS[sec];
            if (s.regionMatches(secStart, ss, 0, 2)) {
                return base;
            }
            if (base instanceof Spanned) {
                SpannableStringBuilder ssb = new SpannableStringBuilder(base);
                ssb.replace(secStart, secEnd, ss);
                return ssb;
            }
            return s.substring(0, secStart) + ss + s.substring(secEnd);
        }

        Matcher m = HHMM.matcher(s);
        if (!m.find()) {
            return base;
        }
        int insertPos = m.end();
        String suffix = COLON_SECONDS[sec];
        if (base instanceof Spanned) {
            SpannableStringBuilder ssb = new SpannableStringBuilder(base);
            ssb.insert(insertPos, suffix);
            return ssb;
        }
        return s.substring(0, insertPos) + suffix + s.substring(insertPos);
    }
}
