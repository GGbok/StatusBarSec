# StatusBarSec

> README 由 `github-auto-push` 初始化。人工维护的内容请写在 `seagull:auto` 区块之外，区块内会在每次推送前自动刷新。

<!-- seagull:auto:begin 由 github-auto-push 自动生成，请勿手改本区块 -->

## 项目概览

- 仓库：[GGbok/StatusBarSec](https://github.com/GGbok/StatusBarSec)
- 文件数：11
- 主要语言：Java 36% / 其它 27% / XML 18% / Shell 9%
- 最近更新：2026-12-08 11:48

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
└── build.sh
```

<!-- seagull:auto:end -->
