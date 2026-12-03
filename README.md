# 真实使用时长（UsagePlus）

一个 LSPosed 模块：在 system_server 里直接采集系统的应用切换 / 亮屏 / 锁屏事件，计算每个应用
**真实的前台使用时长**（只在「亮屏 + 已解锁 + 应用处于前台」时计时），并把结果保存在本机、用
自带的界面展示。支持副屏归因（可切换查看主屏/副屏）与分屏并行计时（总时长按时间去重）。

- 包名：`com.dsh.usageplus`
- 版本：1.4.0（versionCode 5）
- 适用：Android 9+（本机 Android 17 / HyperOS 4 已验证可安装、可展示）
- 依赖：LSPosed（本机为 LSPosed/Vector 2.2 + Zygisk）
- 仓库：<https://github.com/shink10345/UsagePlus>
- 更新日志：[CHANGELOG.md](CHANGELOG.md)

![主界面](docs/screenshot-main.jpg)

## 系统进程桥（为游戏坞，1.3.0 起）

同一个 system_server 注入里还装了一组 **只服务 `com.dsh.gamedock`** 的钩子（原 `SysProcHook`）：

- 只对游戏坞 uid 的调用临时 `Binder.clearCallingIdentity()` 提权，拿到全量
  `getRunningAppProcesses()` 与其它进程的真实 PSS；
- `/proc` 补全 AMS 不管理的原生进程（surfaceflinger / logd / zygote…）；
- 列表里带 `dsh:sysproc` 标记项 + 协议版本；
- 结果缓存 3 秒（列表与内存批次），轮询/连续刷新不会反复占用 system_server binder 线程；
- 其它应用调用得到的仍是系统原本的过滤结果。

游戏坞「设置 → 数据 → 系统进程」会显示来源「LSPosed · 系统框架」。
合并后 **不需要再单独安装 SysProcHook**；本模块的作用域仍是「系统框架」。
系统升级后需要复查 `ActivityManagerService` 的两个方法名。

## 进程行为记录（1.4.0 起）

除了 Activity/UsageStats 事件，模块每 3 秒在 system_server 里采样一次 AMS 进程表，
再用 `/proc/<pid>` 补齐深字段：ppid、进程状态、线程数、RSS、`oom_score_adj`、启动时间。

- 产出事件：进程启动、进程退出、importance 类别变化（前台/可见 → 服务 → 缓存）；
- 某个包的**最后一个进程确认退出**（连续两次采样缺失）时，立刻关闭该包仍打开的计时片段，
  不再等 `ACTIVITY_STOPPED`——有些 ROM 杀进程/崩溃不会补发该事件；
- 事件写入 App 私有库 `proc_events`，诊断页可查看最近 12 条；
- 设置里可关闭「记录进程行为」（默认开启）；
- 只读接口（system / root / 自身 / `com.dsh.gamedock`）：
  - `content call --uri content://com.dsh.usageplus.provider --method procs` → 最近进程快照 JSON；
  - `content call ... --method events --arg 100` → 最近进程行为事件 JSON。
- 系统进程不产生行为事件，避免噪音；普通应用（uid ≥ 10000）才记录。

## 为什么不是直接读 UsageStats

系统的 `UsageStatsManager` 以固定粒度落盘、会合并/平滑，并且把「锁屏但 Activity 仍处于
resumed」「息屏继续播放」也算进去，得到的不是真实前台时长。本模块不依赖 UsageStats 的统计
结果，而是在事件产生的源头（`UsageStatsService` 收到事件的唯一入口）截获**原始事件**，自己
维护状态机计时：

- 维护一个 resume 栈：`ACTIVITY_RESUMED` 入栈、`PAUSED/STOPPED/DESTROYED` 出栈，**栈顶**的
  Activity 计入（因此弹窗、悬浮层、副屏等「多 resume」场景退出后能回到下面的应用继续计时）；
- 只有 `PowerManager.isInteractive() == true` 且 `KeyguardManager.isKeyguardLocked() == false` 时才累计；
- 息屏、锁屏、切换应用、关机都会闭合当前片段（segment）。

## 工作原理

```
ActivityTaskManagerService.updateActivityUsageStats()
        └─ ActivityManagerService.updateActivityUsageStats()
              └─ UsageStatsService.LocalService.reportEvent(component, userId, event, ...)
                    └─ UsageStatsService.reportEventOrAddToQueue(userId, UsageEvents.Event)   ← Hook 点
                          └─ (原逻辑不变) 继续写入系统 UsageStats
```

`UsageTracker`（纯 Java，无 Android 依赖）把事件流变成时间片段：

| 事件 | 处理 |
| --- | --- |
| `ACTIVITY_RESUMED` | 关闭上一个 Activity 的片段，开启新片段 |
| `ACTIVITY_PAUSED / STOPPED / DESTROYED` | 仅当它是最上层 Activity 时关闭片段 |
| `SCREEN_ON/OFF`、`USER_PRESENT` 广播、`SCREEN_INTERACTIVE` 等 | 更新屏幕/锁屏门控 |
| 定时看门狗（15s） | 重新读取 PowerManager/KeyguardManager，纠正漏掉的广播 |

片段通过 `ContentResolver.call()` 推送到模块 App 的 `IngestProvider`（仅接受 system/root/自身
UID），写入 App 私有 SQLite（`usage.db`），界面从数据库按天聚合。推送在以下时机发生：每次
片段闭合后 1.5s（防抖）、息屏时、App 主动发 `SYNC` 广播时；失败保留在 system_server 内存中
30s 后重试。

```
system_server (Hook)  ──ContentResolver.call("ingest", JSON)──▶  App IngestProvider ──▶ SQLite
        ▲                                                              │
        └────────────── 广播 SYNC / SETTINGS（带签名权限）◀────────────┘
```

## 目录

```
app/src/main/java/com/dsh/usageplus/
  ModuleEntry.java      LSPosed 入口（仅处理 android/system_server）
  HookRuntime.java      Hook 安装、事件解析、屏幕状态、推送、设置
  UsageTracker.java     计时状态机（纯 Java，可单测）
  Protocol.java         两端共享常量
  IngestProvider.java   接收片段的 ContentProvider
  UsageStore.java       SQLite 存储与按天聚合
  MainActivity.java     界面（今日总时长、排行、详情、设置、诊断）
  UsageAdapter.java / BarView.java / WeekChartView.java / Ui.java / Format.java / Settings.java
app/src/main/res, assets/xposed_init, AndroidManifest.xml
stubs/                  Xposed API 编译桩（不打包进 APK）
tests/TrackerTest.java  计时状态机的 JVM 测试
build.sh                无 Gradle 构建脚本
dist/UsagePlus-1.0.apk  已签名产物
```

## 构建

```bash
cd usageplus && ./build.sh
```

脚本只用到 `/opt/android-sdk` 的 `android-36/android.jar` 与 `build-tools-35`（aapt2/d8/zipalign/
apksigner），不依赖 Gradle 和网络。本容器是 arm64 而 SDK 二进制是 x86_64，脚本里用
`qemu-x86_64-static` + `QEMU_CPU=max` 调用 aapt2/zipalign（默认 binfmt 会因指令集崩溃）。

单测：

```bash
javac -d /tmp/t app/src/main/java/com/dsh/usageplus/UsageTracker.java tests/TrackerTest.java
java -cp /tmp/t TrackerTest     # ALL TESTS PASSED
```

## 安装与启用

```bash
adb install -r dist/UsagePlus-1.0.apk
```

LSPosed 管理器里勾选模块 -> 作用域选「系统框架」(android) -> 重启手机。

本机已通过 LSPosed 自带 CLI 完成（无需点界面）：

```bash
/data/adb/lspd/cli modules enable com.dsh.usageplus
/data/adb/lspd/cli scope set com.dsh.usageplus android/0
```

作用域生效需要重启（模块注入 system_server 发生在开机时）。

## 验证

- 计时状态机：`TrackerTest` 覆盖应用切换、息屏/亮屏、锁屏门控、旧 Activity 迟到的 PAUSED、
  重复 RESUMED、延迟重放事件，全部通过。
- 数据通路：用 `content call --method ingest` 以 root 身份写入测试片段，App 数据库读到 6 条片段、
  5 个应用、合计 250 分钟，界面按天正确聚合（见 `docs/screenshot-main.jpg`）。
- Hook 点：反编译本机 `services.jar` 确认 `UsageStatsService.reportEventOrAddToQueue(UsageEvents$Event,int)`
  存在，且 `UsageEvents.Event` 的 `getEventType/getPackageName/getClassName/getInstanceId/getTimeStamp`
  均可用；事件常量与 AOSP 一致。

重启后可用日志确认 Hook 是否装上：

```bash
adb logcat -s UsagePlus
# 期望看到: UsagePlus: installed; hooks=1 service=com.android.server.usage.UsageStatsService
```

App 底部状态行显示「● 已连接 · 同步于 xx:xx:xx」即表示 system_server 已经开始推送数据；
长按标题可查看诊断信息（事件数、片段数、待发送数、Hook 错误等）。

## 界面

| 排行 | 设置 | 未启用时 |
| --- | --- | --- |
| ![](docs/screenshot-main.jpg) | ![](docs/screenshot-settings.jpg) | ![](docs/screenshot-empty.jpg) |

设置里有三项：

- **仅统计亮屏且已解锁的时间**：关闭后只要应用在前台就计时（含锁屏/息屏）；
- **在列表中包含系统应用**：只影响列表显示；
- **按秒刷新（实时计时）**：默认开启，列表每秒刷新，并把当前正在使用应用的未结算时长
  实时累加（总时长与对应行显示到秒，其余仍按分钟显示）；关闭后只在打开/切回本页时刷新。

另有「清空全部统计数据」用于清空本机历史。

## 对外只读接口（供「游迹 / GameDock」使用）

同工作区的 `com.dsh.gamedock`（游迹 0.45.27+）通过 root 调用本模块的只读汇总：

```bash
content call --uri content://com.dsh.usageplus.provider --method summary --arg '<from>:<to>'
# -> Bundle{summary="pkg:ms|pkg:ms", ok=true}
```

- 区间 `[from, to)`（epoch 毫秒），每个应用只计与区间重叠的部分，跨边界的片段会裁到边界；
- 可选范围后缀：`;display=main|secondary|all`（默认 all），不传时与旧版行为一致；
- 当 `to` 覆盖「现在」且存在未结算片段时，会把当前会话实时计入（和模块界面一致）；
- 调用者限 system / root / 自身；`com.dsh.gamedock` 也允许直接读取（只读；写入仍限 system/root/自身）；
- 参数非法或 `to <= from` 返回 `ok=false`；无数据时 `summary` 为空串。

游迹侧的 `core/RealUsage` 以 `su -c` 发起调用、按 `summary=` … `, ok=` 解析并缓存 60 秒。

## 如何验证数据真实性

模块不自己造数据，只消费系统 `UsageStatsService` 收到的同一批事件。可以用系统自己的记录对照：

```bash
# 系统记录的近 24h 事件（包名 + 时间 + ACTIVITY_RESUMED/PAUSED）
adb shell dumpsys usagestats | grep -E 'ACTIVITY_(RESUMED|PAUSED)'
```

实测对照（2026-12-03 08:40–09:00，本机）：

| 应用 | 模块记录 | 系统 usagestats 推算 | 差 |
| --- | --- | --- | --- |
| dsh.android.client | 617.8 s | 617.0 s | +0.8 s |
| com.miui.home | 74.1 s | 76.0 s | -1.9 s |
| com.android.fileexplorer | 8.2 s | 8.0 s | +0.2 s |
| com.miui.securitycenter | 4.0 s | 4.0 s | +0.1 s |

另外：02:00–07:00 本机息屏睡眠期间几乎没有任何片段，说明「亮屏 + 解锁」门控确实生效；
片段起止时间与系统事件逐秒吻合（如 08:41:29→08:41:36 vs 08:41:29→08:41:37）。

## 版本策略

从 1.1.0 起按语义化版本推进：每次改动同步更新 `AndroidManifest.xml` 与 `build.sh` 里的
`versionCode/versionName`、[CHANGELOG.md](CHANGELOG.md)，构建后在 GitHub 打 `vX.Y.Z` tag 并发布
Release（附带 APK）。`tools/bump-version.sh <版本号>` 改版本号，`tools/release.sh` 负责构建、
打 tag、推送并创建 Release（DRY_RUN=1 可预演）。

- MAJOR：对外契约（Provider 方法 / 数据格式）不兼容变更；
- MINOR：新增功能或设置项；
- PATCH：修复类改动。

## 已知取舍

- 分屏/多窗口：同时 resumed 的应用会**各自计时**，顶部「今日总使用」按时间轴去重，
  因此不会超过真实时间；应用排行里各应用仍是各自时长（并行时段会同时增加）。
- 多用户场景只跟踪一个「当前」Activity，切换用户时可能少计几秒。
- 数据只存在本机 App 私有目录，不上传；卸载会删除历史数据。
- 如果模块 App 被强行停止，system_server 的推送会失败并在内存里累积（上限 5000 条），
  重新打开 App 后会继续补推。
- 关闭「仅统计亮屏且已解锁」后，只要应用在前台就计时（含锁屏/息屏），与系统 UsageStats 接近。
