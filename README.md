# StatusBarSec

HyperOS / MIUI 状态栏时钟显秒的 LSPosed 模块。状态栏原生只显示 `HH:mm`，本模块 Hook 状态栏时钟控件把秒补进去，并让息屏时不再空转刷新。

## 功能

- 状态栏时钟实时显秒：`20:19:03`
- 息屏自动停止刷新，亮屏立即恢复
- 跨分钟边界、12/24 小时制、控制中心大时钟均正常
- 不修改系统资源，不动 `MiuiClock` 原有逻辑，只在其 `updateTime()` 返回后追加秒数

## 原理

HyperOS 4 的状态栏时钟控件是 `com.android.systemui.statusbar.views.MiuiClock`，而非死代码 `statusbar.policy.Clock`（后者无人引用，改 `clock_seconds` 不会生效）。

模块在 `com.android.systemui` 进程内做三件事：

1. Hook `MiuiClock.updateTime()`，方法返回后对 `getText()` 正则匹配 `(\d{1,2}:\d{2})(?!\d)`，命中则插入 `:ss`
2. Hook `MiuiClock.onAttachedToWindow()`，把实例登记进弱引用集合并立即刷新一次
3. 单主循环按整秒对齐（`1000 - now % 1000`）驱动 tick，仅屏幕点亮时执行；收到 `SCREEN_OFF` 后降为 5 秒一次空巡检，息屏期间零 `updateTime` 调用

## 构建

依赖 JDK 8、Android SDK build-tools 29.0.3、Python。

```bash
bash build.sh
# 产物: build/ClockSec.apk
```

链路是手写的 aapt2 → javac → d8 → zipalign → apksigner，不依赖 Gradle。`stub/` 下是 libxposed API 最小桩，只参与编译、不进 dex。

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
