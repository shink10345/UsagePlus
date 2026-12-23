# 更新日志

本项目从 1.1.0 起按语义化版本（MAJOR.MINOR.PATCH）推进：每次改动同步更新
`AndroidManifest.xml` / `build.sh` 中的版本号与本文件，并在 GitHub 打 `vX.Y.Z` tag 发布 Release。

## 1.4.2 — 2026-12-23

### 修复

- 开机时 App provider 尚未注册导致的 `flush failed · Unknown authority` 不再记为异常：
  改为等待 provider、每 30 秒重试（只记录一次普通日志），App 启动后自动恢复；
  新增 `ProviderWait` 判定与 JVM 测试。

### 性能

- 进程监控的 `/proc` 深字段与全量快照 JSON 降频：已知进程每 5 轮（约 15 秒）重读一次，
  新进程仍首轮立即深读；快照只在深读轮或有事件时构建。
- 熄屏时进程采样从 3 秒放宽到 15 秒，亮屏后恢复。
- 新增 `tools/test.sh` 一键跑全部纯逻辑 JVM 测试。

### 诊断

- **Hook 健康诊断**：上报并展示 Activity Hook / UsageStats Hook 安装状态、系统 SDK 与指纹；
  缺失时给出针对性的排查提示。
- **最近异常留痕**：新增 `ErrorLog`（最多 50 条、60 秒内同位置同类型合并），
  关键 catch 的异常写入诊断页，不再无声吞掉。

## 1.4.1 — 2026-12-03

### 修复

- 进程快照的启动时间不再依赖 `/proc/uptime`（system_server 下被 SELinux 拒绝，`st` 曾恒为 0），
  改用 `SystemClock.elapsedRealtime()` 与 `/proc/<pid>/stat` 的 starttime 计算。

## 1.4.0 — 2026-12-03

### 新增

- **进程行为记录**：system_server 每 3 秒采样 AMS 进程表 + `/proc` 深字段
  （ppid/状态/线程/RSS/oom_score_adj/启动时间），记录进程启动、退出和 importance
  类别变化；包最后一个进程确认退出时立即收尾计时。
- 只读接口 `procs`（最近进程快照）、`events`（进程行为事件）；诊断页可查看最近事件。
- 设置项「记录进程行为」，默认开启。

### 变更

- 计时收尾增加进程级兜底：不再完全依赖 `ACTIVITY_STOPPED`。
- 进程事件写入 SQLite `proc_events`，保留 30 天。

## 1.3.0 — 2026-12-03

### 新增

- **系统进程桥**：把原独立模块 `SysProcHook` 合并进 UsagePlus。system_server 注入时同时安装
  `ActivityManagerService.getRunningAppProcesses / getProcessMemoryInfo` 钩子，**只对
  `com.dsh.gamedock` 生效**，返回全量进程、真实 PSS，并用 `/proc` 补全原生系统进程。
- 列表缓存 3 秒（进程列表与内存批次），游戏坞连续刷新/轮询不会反复扫 `/proc`。

### 变更

- 游戏坞不再需要单独安装/启用 `com.dsh.sysproc.hook`；本模块的作用域保持
  「系统框架」，UsagePlus 原有计时逻辑不受影响。

## 1.2.0 — 2026-12-03

### 新增

- **副屏统计**：活动事件改由 `ActivityTaskManagerService` 采集，片段记录 `displayId`；
  设置里开启「副屏独立统计」后，主界面出现「全部 / 主屏 / 副屏」切换，总时长与排行随范围变化。
- **分屏 / 多窗口并行计时**：同时处于 resumed 的应用各自计时（不再只算“最近一次 resumed”），
  并行时段按时间轴去重，顶部总时长不会因为分屏超过真实时间。
- `summary` 接口支持可选参数 `;display=main|secondary|all`（默认 `all`，游迹无需改动）。

### 变更

- Activity 事件改由 `ActivityTaskManagerService.updateActivityUsageStats` 采集（带 displayId），
  `UsageStatsService` 钩子只保留屏幕 / 锁屏 / 关机事件；若前者不可用会自动回退到旧路径。
- 数据库升级到 v2，新增 `d`（displayId）列，旧数据按主屏处理。
- 设置、详情、诊断、清空确认统一为主界面的卡片式风格（圆角面板、开关、主色按钮）。

### 修复

- 副屏与主屏交替使用时，不再因为“另一屏最近 resumed”而中断本屏应用的计时。

## 1.1.0 — 2026-12-03

### 新增

- 设置项「按秒刷新（实时计时）」：列表每秒刷新，把当前应用尚未结算的时长实时累加，
  总时长与对应应用行显示到秒；关闭后仅在打开/切回本页时刷新。
- 只读汇总接口 `summary`，供同工作区「游迹 / GameDock」读取：
  `content call --uri content://com.dsh.usageplus.provider --method summary --arg '<from>:<to>'`，
  返回 `Bundle{summary="pkg:ms|pkg:ms", ok=true}`。
- `com.dsh.gamedock` 可直接读取汇总（只读；写入仍限 system/root/自身）。
- 标题副文案跟随「仅统计亮屏且已解锁」设置变化，避免文案与实际口径不一致。

### 修复

- 计时状态机改为 resume 栈：弹窗、副屏、多 resume 场景下不再提前结束下层应用的计时。
- `summary` 按查询区间裁剪：跨 `from/to` 的片段只计重叠部分；同时规避 SQLite
  文本/数字亲和性导致的统计偏差。
- `summary` 在查询区间覆盖「现在」时补上未结算片段，避免「今日真实时长」滞后于当前会话。
- Provider 状态回写由 `apply()` 改为 `commit()`，避免短命 Provider 进程丢状态、
  界面误显示「未连接」。
- 修正 Xposed 入口 `handleLoadPackage` 的参数类型为 `XC_LoadPackage.LoadPackageParam`，
  修复注入时的 `AbstractMethodError`。

### 已知限制

- 分屏/多窗口只统计最近一次 resumed 的应用；副屏（如 DSHA 虚拟屏）上的应用在系统层面
  同样是 resumed，可能被计入。
- 需要 LSPosed 作用域「系统框架(android)」；修改 Hook 侧代码后需重启手机生效。

## 1.0.0 — 2026-12-02

### 新增

- 首版：在 system_server Hook `UsageStatsService.reportEventOrAddToQueue`，以
  「亮屏 + 已解锁 + 应用在前台」为准记录真实前台片段。
- 模块 App：今日总时长与排行、单应用近 7 天柱状图、设置（亮屏解锁门控 / 包含系统应用）、
  清空统计、诊断页。
- 片段经 ContentProvider 落库 SQLite（`usage.db`），支持按天聚合与历史查询。
