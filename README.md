# StatusBarSec

HyperOS / MIUI 状态栏时钟显秒的 LSPosed 模块。状态栏原生只显示 `HH:mm`，本模块 Hook 状态栏时钟控件把秒补进去，并让息屏时不再空转刷新。

## 功能

- 桌面状态栏、通知栏/控制中心、锁屏左上角状态栏时钟实时显秒：`20:19:03`
- 息屏自动彻底停表（零唤醒），亮屏、解锁、切换通知中心瞬间同步刷新，无旧时间闪现
- `startMs` 锚定整秒 `+10ms` 定时调度 + `mCalendar` 单时间戳原子同步，消除跳秒与跨分钟时间撕裂
- 保留原有 `Spannable` 富文本样式，12/24 小时制、控制中心大时钟均正常
- 不修改系统资源，不破坏锁屏大时钟与景深壁纸排版，兼容全部 HyperOS 锁屏样式

## 原理

HyperOS 4 的状态栏时钟控件是 `com.android.systemui.statusbar.views.MiuiClock`，而非死代码 `statusbar.policy.Clock`（后者无人引用，改 `clock_seconds` 不会生效）。

模块在 `com.android.systemui` 进程内做四件事：

1. Hook `MiuiClock.updateTime()`：执行前将控制器共享 `mCalendar` 同步至同一次采集的 `nowMs`，返回后对 `getText()` 匹配 `HH:mm`（或原地更新已有 `:ss`），使用预生成静态秒表零分配注入 `:ss` 并保留 `Spanned` 样式
2. Hook `MiuiClock.onAttachedToWindow()` 与 `MiuiClock.updateClockVisibility()`：新实例挂载或从 `INVISIBLE/GONE` 恢复 `VISIBLE`（如解锁回桌面、横竖屏切换）时立即同步刷新一次，避免首帧闪现旧时间
3. Hook `MiuiKeyguardStatusBarView.setKeyguardStatusBarClock(boolean)` 与 `onAttachedToWindow()`：启用锁屏左上角原生 `MiuiClock`（`app:id/keyguard_clock`），隐藏原位运营商文字，息屏/AOD 自动隐藏且零额外定时器
4. 单主循环按 `startMs` 锚定每整秒 `+10ms` 驱动 tick，仅刷新 `isAttachedToWindow() && getVisibility() == View.VISIBLE` 的实例；使用 `ApplicationContext` + `RECEIVER_NOT_EXPORTED` 监听 `SCREEN_ON/OFF`，收到 `SCREEN_OFF` 后立即 `removeCallbacks` 彻底停表

## 构建

依赖 JDK 8+、Android SDK build-tools 29.0.3、Python。

```bash
bash build.sh
# 产物: build/ClockSec.apk
```

链路是手写的 aapt2 → javac → d8 → zipalign → apksigner，不依赖 Gradle。`stub/` 下是 libxposed API 最小桩，只参与编译、不进 dex；调试签名默认持久化在 `.clocksec-debug.keystore`（已忽略入库），重复构建可直接 `adb install -r` 覆盖安装。

## 安装

```bash
adb push build/ClockSec.apk /data/local/tmp/
adb shell su -c "pm install -r /data/local/tmp/ClockSec.apk"
```

在 LSPosed 管理器里启用模块，作用域勾选 `com.android.systemui`，然后重启 SystemUI 或重启设备。

## 卸载

LSPosed 管理器关闭模块 → `killall com.android.systemui`；或直接卸载 `com.seagull.clocksec`。

## 环境

- 目标：HyperOS 4.0 / Android 17 (SDK 37)，Xiaomi 25019PNF3C (`xuanyuan`)，SystemUI `17.03.260226.r`
- LSPosed v2.2.1 (7912)，KernelSU
- libxposed API 102

<!-- seagull:auto:begin 由 github-auto-push 自动生成，请勿手改本区块 -->

## 项目概览

- 仓库：[GGbok/StatusBarSec](https://github.com/GGbok/StatusBarSec)
- 文件数：12
- 主要语言：Java 33% / 其它 25% / XML 16% / Markdown 8%
- 最近更新：2026-12-08 11:49

## 构建 / 运行

- `bash build.sh`  （入口：`build.sh`）

## 目录结构

```
├── app/
│   └── src/
│       └── main/
│           ├── java/
│           │   └── com/
│           │       └── seagull/
│           │           └── clocksec/
│           │               └── ModuleEntry.java
│           ├── res/
│           │   └── values/
│           │       └── strings.xml
│           ├── resources/
│           │   └── META-INF/
│           │       └── xposed/
│           │           ├── java_init.list
│           │           ├── module.prop
│           │           └── scope.list
│           └── AndroidManifest.xml
├── stub/
│   └── io/
│       └── github/
│           └── libxposed/
│               └── api/
│                   ├── XposedInterface.java
│                   ├── XposedModule.java
│                   └── XposedModuleInterface.java
├── .gitignore
├── README.md
└── build.sh
```

<!-- seagull:auto:end -->
