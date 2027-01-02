# TODO

## ~~首次启动时 GeoIP 下载阻塞核心~~（已解决）

- **现象**：全新安装后首次启动，代理页一直显示“正在读取”，更多页的 IPv6、内存预设等没有值。
- **原因**：默认配置含 `GEOIP,CN` 规则，本地没有 `geoip.metadb` 时，`config.apply` 会先从 GitHub 下载约 8.6 MB 的文件。下载期间 `CoreRuntime.ensureReadyLocked` 一直占着 `lifecycleMutex`，最长 90 秒（`APPLY_TIMEOUT_MS`），其他读取都在排队。
- **已解决**：
  1. `ProfileStore.blankProfileYaml()` 移除首次安装默认模板中的 `GEOIP,CN,DIRECT` 规则（全新安装尚未添加代理节点时本就直连），避免冷启动同步下载约 8.6 MB `geoip.metadb`，也无需增大 APK 体积。
  2. `CoreRuntime` / `CoreLifecycleCoordinator` 将单一 `lifecycleMutex` 拆分为快速 `rpcInitMutex`（`concord_start` + `core.hello` + `core.init`）与慢速 `applyMutex`（`config.apply`），设置页与只读概览不再被最长 90 秒的远程规则集/GeoIP 下载阻塞。

## ~~大字体下「保留条数」的值被截断~~（已解决）

- **现象**：系统字体 1.3 倍时，更多页「保留条数」显示为“请求 500 · DNS 5…”，点进去能看全。
- **位置**：`android/app/src/main/java/io/concordsurge/ui/MoreScreen.kt`、`android/app/src/main/java/io/concordsurge/ui/Components.kt`
- **已解决**：在 `SurgeGroupedRow` 引入 `shouldStackGroupedRowValue(...)` 动态字体自适应排版规则，当系统字号倍率 `>= 1.2x` 且值较长（或单行文本超长）时自动将右侧值换行到次级整行展示，大字体下完整呈现「请求 500 · DNS 500」等文案不再省略截断。
