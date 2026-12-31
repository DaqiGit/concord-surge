# TODO

## 首次启动时 GeoIP 下载阻塞核心

- **现象**：全新安装后首次启动，代理页一直显示“正在读取”，更多页的 IPv6、内存预设等没有值。
- **原因**：默认配置含 `GEOIP,CN` 规则，本地没有 `geoip.metadb` 时，`config.apply` 会先从 GitHub 下载约 8.6 MB 的文件。下载期间 `CoreRuntime.ensureReadyLocked` 一直占着 `lifecycleMutex`，最长 90 秒（`APPLY_TIMEOUT_MS`），其他读取都在排队。
- **已验证**：真机上把 `geoip.metadb` 放进 `files/concord/` 后，各页立即有数据。
- **建议**：把 `geoip.metadb` 打包进 APK，首次启动时释放到核心目录（安装包最多增大约 8.6 MB）。

## 大字体下「保留条数」的值被截断

- **现象**：系统字体 1.3 倍时，更多页「保留条数」显示为“请求 500 · DNS 5…”，点进去能看全。
- **位置**：`android/app/src/main/java/io/concordsurge/ui/MoreScreen.kt`
