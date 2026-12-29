# Concord 接口核验与架构契约（Stage 0）

本文档基于 `concord-net/concord` 实际源码（`third_party/concord`）与生成的 `schema/api.json` 编写，并参考了 `concord-net/FlClash` 的 Android 接入实现，作为 `concord-surge` 阶段 1–3 原生 Android 客户端（Kotlin + Jetpack Compose + 双进程 `:core` 隔离）的直接落地契约。

---

## 1. 本机编译环境与版本记录

所有工具链均已在本机（macOS Apple Silicon）就绪并完成实测编译：

| 组件 | 实测版本 | 精确路径 |
|---|---|---|
| **JDK 17** | OpenJDK `17.0.21.1` (Homebrew) | `/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home` |
| **Android SDK** | API `36` (`platforms/android-36`), Build-Tools `36.1.0`, `cmdline-tools/latest` | `/Users/zky/Library/Android/sdk` |
| **Android NDK** | `28.2.13676358` (`r28c`，与 Concord CI 一致) | `/Users/zky/Library/Android/sdk/ndk/28.2.13676358` |
| **Rust (Concord 激活)** | `rustc 1.100.0 (0ef1bc386 2026-11-09)`（由 `third_party/concord/rust-toolchain.toml` 自动锁定） | `/Users/zky/.cargo/bin/rustc` (`rustup 1.29.3`) |
| **Rust (系统默认)** | `rustc 1.100.1 (20ddd0171 2026-11-25)` | `/Users/zky/.cargo/bin/rustc` |
| **Rust Android Target** | `aarch64-linux-android`（在 `1.100.0` 与 `stable` 均已安装） | `~/.rustup/toolchains/1.100.0-aarch64-apple-darwin/lib/rustlib/aarch64-linux-android` |
| **CMake** | `cmake version 4.5.2`（`boring-sys` / `aws-lc-sys` 必需） | `/opt/homebrew/bin/cmake` |
| **ADB** | Homebrew `android-platform-tools` | `/opt/homebrew/bin/adb` |
| **Go (可选，仅 tsnet)** | `go1.27.4 darwin/arm64`（注：`crates/tsnet/go/go.mod` 要求 `go1.27.5`，详见 §3.2） | `/opt/homebrew/bin/go` |

---

## 2. 锁定的 Concord 版本与 `libconcord.so` 构建校验

### 2.1 源码锁定策略
- **方式**：使用 Git Submodule 固定在 `third_party/concord`（上游 `https://github.com/concord-net/concord.git`）。
- **原因**：`concord` 仓库自带 `Cargo.lock`、`rust-toolchain.toml` 与大量本地 `vendor/` 补丁（`boring`、`quinn`、`rustls`、`shadowsocks`、`tun-rs`、`tokio` 等），submodule 可以原子锁定精确 commit 并保证 `cargo build --locked` 100% 可复现。
- **锁定 Commit**：`7305c410cbba7d09e75aef7f9e74c8cf85f375c3`（`refactor(engine): save a host's profile as it was given`，版本 `0.1.1`，GPL-3.0-or-later）。

### 2.2 构建配置与启用 Features
- **构建包**：`concord-android`（`third_party/concord/bins/android/Cargo.toml`，`crate-type = ["cdylib", "rlib"]`）。
- **启用 Features**：
  - `concord-common`: `["io"]`
  - `concord-engine`: `["script"]`（启用 QuickJS MITM/DNS 脚本引擎）
  - `concord-proxy`: `["server"]`（由 `concord-engine` 传递启用）
  - `concord-ffi`: 默认无 `listen` feature（纯回调 FFI，不含 Unix Socket listener）
  - `tracing` / `log`: `["release_max_level_debug"]`
- **内嵌 CA 根证书**：`scripts/build-concord-android.sh` 在构建期间下载并校验 Concord CI 锁定的 Mozilla CA Bundle（`cacert-2026-09-25.pem`，SHA-256 `a41b5d356aea97a529fe27e0f7316d2f9d946d75927476cf9cf1b90637d00505`）写入 `assets/ca-certificates.crt`，构建结束后通过 `trap` 自动 `git checkout -- assets/ca-certificates.crt` 保持 submodule 工作区干净。
- **编译 Profile**：`--release --locked`（workspace 配置：`opt-level = "z"` + 数据路径热 crate `opt-level = 3` + `lto = "fat"` + `codegen-units = 1` + `strip = true` + `BORING_BSSL_RUST_CPPLIB=c++_static` + `CFLAGS/CXXFLAGS=-DNDEBUG`）。

### 2.3 实测产物验证（`arm64-v8a`）
执行 `./scripts/build-concord-android.sh` 耗时约 4m 08s，产物位于 `native/jniLibs/arm64-v8a/libconcord.so`（已被 `.gitignore` 忽略，不提交入库）：

- **体积**：`43,574,192 bytes`（`41.56 MiB`，低于 Concord CI `arm64-v8a` 预算 `46,000,000 bytes`）
- **SHA-256**：`eba1061aba1104ca9a8824b10055392d57b2b87f65da557a620159992f6903a7`
- **`file` 校验**：
  ```text
  ELF 64-bit LSB shared object, ARM aarch64, version 1 (SYSV), dynamically linked, stripped
  ```
- **`llvm-readelf -d` 动态依赖（NEEDED）**：仅依赖 4 个 Android 系统 NDK 库，**无 `libc++_shared.so`、无 Go 运行时依赖**：
  ```text
  Shared library: [liblog.so]
  Shared library: [libdl.so]
  Shared library: [libm.so]
  Shared library: [libc.so]
  ```
- **`llvm-nm -D --defined-only` 导出符号**：
  ```text
  0000000000d61874 T concord_adopt_fd
  0000000000d618e8 T concord_close
  0000000000d61934 T concord_init_dart_api
  0000000000d61a5c T concord_open
  0000000000d61b28 T concord_open_callback
  0000000000d61bdc T concord_send
  0000000000c06dd4 T concord_set_platform_host
  0000000000c06ea8 T concord_start
  ```
- **导出契约文件（已入库）**：
  - C 头文件：`native/include/concord.h`
  - JSON-RPC Schema：`native/schema/api.json`

---

## 3. 六大核心问题源码级核验结论

### 3.1 C ABI 与 JNI 接入

> 源码依据：`bins/android/src/abi.rs`、`bins/android/src/core.rs`、`crates/ffi/src/abi.rs`、`crates/ffi/src/hub.rs`、`crates/embed/src/lib.rs`、`crates/proto/src/registry.rs`。

1. **导出 C ABI（无原生 `concord.h`，由本仓库沉淀到 `native/include/concord.h`）**：
   - `libconcord.so` **不包含任何 JNI 符号**，仅导出纯 C ABI；宿主需编写薄 JNI 胶水层（推荐参考 FlClash 的 `libcore_jni.so`，用 Rust `jni` crate 或 C++ NDK 编写并动态链接 `libconcord.so`）。
   - 核心 6 个函数（另 2 个 `concord_init_dart_api` / `concord_open` 为 Dart FFI 专用，原生 Android 无需调用）：
     ```c
     int32_t  concord_start(void (*on_thread_start)(void *ctx), void *ctx);
     int32_t  concord_set_platform_host(const ConcordPlatformHost *host);
     uint64_t concord_open_callback(
         bool (*deliver)(void *ctx, const uint8_t *data, size_t len),
         void *ctx,
         void (*release)(void *ctx)
     );
     int32_t  concord_send(uint64_t session, const uint8_t *data, size_t len);
     void     concord_close(uint64_t session);
     uint64_t concord_adopt_fd(int32_t fd);
     ```
2. **生命周期与线程附加**：
   - `concord_start` 是进程级一次性初始化（`OnceLock`，重复调用只返回状态；不支持进程内重启核心，完全销毁需重启 `:core` 进程）。
   - `on_thread_start` 在每个 Tokio worker 线程启动前执行，JNI 胶水层在此调用 `JavaVM::attach_current_thread`，避免每次回调反复 attach/detach。同时应在 `JNI_OnLoad` 中预缓存 Java 回调类的 `jclass`/`jmethodID`（因为 Tokio 线程附加到 JVM 时使用系统 ClassLoader，无法查找 App 类）。
3. **JSON-RPC 2.0 帧传输与流控（替代旧 `FfiFrameChannel`）**：
   - `concord_open_callback` 打开一个逻辑 RPC 会话（可同时开多个独立会话，互不干扰）。
   - 上行通过 `concord_send(session, utf8_json_bytes, len)` 发送单条完整 JSON 帧（上限 `maxMessage = 64 MiB`）；下行由核心工作线程串行调用 `deliver(ctx, data, len)`，**回调内严禁阻塞**，返回 `false` 即自动关闭会话并释放所有订阅，随后调用 `release(ctx)` 释放 `GlobalRef`。
   - 每个会话第一条请求必须为 `core.hello`（`protocol: {min: 1, max: 1}`），随后由 `:core` 主控调用 `core.init`（`{home, sdkInt}`）→ `config.apply` → `engine.start` / `tun.start`。
   - **流式背压协议**（`crates/proto/src/registry.rs`、`schema/api.json`）：
     - 所有 `*.watch` / `delay.run` / `engine.state` 返回 `{sub, snapshot?}`，默认初始信用 `defaultCredit = 4`、批聚合窗口 `defaultBatchMs = 16`、单批上限 `maxBatchBytes = 51200`。
     - 服务端推送 `{"method":"$/event","params":{"sub":...,"events":[...],"dropped":N}}` 或 `{"method":"$/resync","params":{"sub":...}}`（仅 `Resync` 策略流）。
     - 客户端每消费一批发送 `{"method":"$/credit","params":{"sub":...,"n":1}}` 补充信用，退订发送 `{"method":"$/cancel","params":{"sub":...}}`。
     - 三种溢出策略：`Latest`（`traffic.watch`/`proxy.watch`/`engine.state`/`route.watch`/`mesh.watch`）、`DropOldest`（`log.watch`/`dns.watch`）、`Resync`（`connection.watch`/`events.watch`/`delay.run`）。
4. **内存回收与压力控制**：
   - `core.releaseMemory`（`crates/engine/src/oom/host.rs`）：释放 `PacketBuf` 共享池、`StreamBuffer` 共享池、TUN 缓冲区池，并调用 `concord_platform::release_free_memory()`（Android 上触发 `mallopt`/`malloc_trim` 归还空闲页）。
   - `core.setPressure`（`{level: 0..=3}`）：动态调整 MITM 压力等级：`0=NONE`，`1=NO_SCRIPTS`（暂停脚本），`2=NO_BODIES`（停止缓存正文并触发 `CaptureStore::shed()` 立即丢弃已抓正文），`3=RELAY`（MITM 全量直通不解密）。
   - `core.stats`：返回实时 `rss`、连接/DNS/规则/MITM/TUN/runtime 内存统计，便于自测 `:core` PSS 预算。

---

### 3.2 Android `VpnService` 与防回环 + `tsnet`/裁剪核验

> 源码依据：`bins/android/src/platform.rs`、`bins/android/src/core.rs`、`crates/api/src/control/tun.rs`、`crates/engine/src/host.rs`、`crates/tsnet/build.rs`、`crates/tsnet/src/dylib.rs`。

1. **TUN fd 移交协议**：
   - Android `VpnService.Builder.establish()?.detachFd()` 获得裸 `fd`（务必 `setBlocking(false)`）。
   - 先调用 `concord_set_platform_host(&host)` 注册 `VpnService` 回调，再调用 `handle = concord_adopt_fd(fd)` 将 `fd` 所有权移交 Concord（由 Rust `OwnedFd` 托管关闭，Java 侧不可再 close）。
   - 调用 JSON-RPC `tun.start`：
     ```json
     {
       "source": { "kind": "inherited", "handle": 1 },
       "mtu": 9000,
       "address": ["172.19.0.1/30", "fdfe:dcba:9876::1/126"],
       "dns": ["172.19.0.2"],
       "congestionController": "bbr"
     }
     ```
   - 停止时调用 `tun.stop`，随后 `concord_set_platform_host(NULL)` 释放 `VpnService` 全局引用。
   - **重要细节**：`start_inherited_tun` 会自动调用 `self.env.sockets.protect_held().await` 对 VPN 建立前 `protect` 返回 `false`（`Protection::Deferred`）的已有 socket 重新执行保护，且若 `engine` 尚未运行会自动启动监听。
2. **防回环 `protect(fd)` 与 App 归属回调**：
   - `HostProfile::android()` 将 `loopback_guard = false`，完全依赖宿主 `ConcordPlatformHost.protect(fd)`（即 `VpnService.protect(fd)`）。
   - 同一个 `ConcordPlatformHost` 结构体还注册了 `resolve_uid(protocol, source, target)`（API >= 29 由 Kotlin 调 `ConnectivityManager.getConnectionOwnerUid`；API <= 28 时 Concord 自身走 `/proc/net/{tcp,udp}`）和 `resolve_package(uid, buf, cap)`（Kotlin 调 `PackageManager.getPackagesForUid` 并做本地 `ConcurrentHashMap` 缓存）。
3. **`tsnet` / Go 依赖核验**：
   - `concord-tsnet` **不会静态编译进 `libconcord.so`**！它是一个按需 `dlopen`（`libloading`）的外部动态库 `libconcord_tsnet.so`，只有当配置启用 `mesh.tailscale` 时才尝试加载。
   - `crates/tsnet/build.rs` 在未设置 `CONCORD_TSNET_REQUIRED=1` 时，若本机 Go 版本与 `crates/tsnet/go/go.mod` 指定的 `toolchain go1.27.5` 不一致，仅输出 `cargo:warning` 并跳过 Go 编译，不影响纯 Rust `libconcord.so` 产出。
   - **结论**：只要 APK 不打包 `libconcord_tsnet.so`，`:core` 进程**零 Go 运行时、零额外体积与内存开销**。
4. **Cargo Features 裁剪评估**：
   - `bins/android/Cargo.toml` 当前**未定义任何 crate-level optional feature**，其依赖硬编码了 `concord-engine = { features = ["script"] }`（QuickJS 仅占约 ~320 KiB–1 MiB，支持 Surge/Loon/QX 脚本与 `SCRIPT` 规则）与 `concord-proxy = { features = ["server"] }`。
   - 若未来需要极致压缩 `.so` 体积，可评估在 `third_party/concord` 侧通过轻量 patch 给 `bins/android` 增加 `default = ["script"]` 或去掉 `concord-proxy/server` 与 `easytier-core`，但当前 `41.56 MiB` 单 ABI 与运行时纯按需分配内存（未使用的协议/脚本引擎不占常驻堆内存）完全满足 `:core` 25–50 MB PSS 目标，**阶段 0–1 建议保持上游 `bins/android` 零 patch** 以降低升级维护成本。

---

### 3.3 网络请求可观测性（Surge / Egern 核心视图）

> 源码依据：`crates/tunnel/src/table.rs`、`crates/api/src/bus.rs`、`crates/api/src/watch.rs`、`crates/common/src/conn.rs`、`native/schema/api.json`。

1. **接口清单**：
   - `connection.watch`（流式，`policy = Resync`，单订阅队列上限 `8192` 条事件）：
     - 参数：`{ counters?: bool (默认 true), credit?, maxBatchMs?, maxBatchBytes? }`
     - 初始 `snapshot`：`ConnectionSnapshot { connections: ConnectionInfo[] }`（**仅含当前活跃连接**）
     - 增量事件 `ConnectionDelta { opened: ConnectionInfo[], closed: u64[], counters: ConnectionCounter[], ended: ConnectionEnd[] }`
     - **失败连接也完整上报**：拨号失败的连接（`failure != null`）会在同一个 delta 中同时出现在 `opened` 和 `closed`（且 `ended.reason == "failed"`）。
   - `connection.close`（`{ id?: u64 }`，传 `id` 关闭单条，不传则关闭全部活跃连接）。
   - `traffic.watch`（总/代理实时速率与累计流量）与 `usage.take` / `usage.ack`（按 15 分钟时间槽、App、域名、节点聚合的流量账本）。
2. **`ConnectionInfo` 原生字段完整性**：
   - **基础与元数据**：`id` (u64 自增)、`start` (Unix ms)、`network` (`tcp`/`udp`)、`sourceIp`/`sourcePort`、`destinationIp`/`destinationPort`、`host`、`sniffHost`、`inboundType`/`inboundName`、`dnsMode` (`normal`/`fake-ip`/`redir-host`/`hosts`)、`remoteDestination`、`sourceGeoIp`/`destinationGeoIp`、`sourceAsn`/`destinationAsn`。
   - **规则与策略组决策链**：
     - `rule`（命中的规则类型）、`rulePayload`（规则内容）、`ruleIndex`（在 `rule.list` 中的 0-based 下标；兜底/直连/子规则入口时为 `null`）
     - `chains`（完整策略组决策链，**出口节点在前**，如 `["HK-01", "🇭🇰 香港", "PROXY"]`）、`providerChains`
     - `specialRules` / `specialProxy` / `rematchName`
   - **精准微秒级时间线（`ConnectionTiming`）**：
     - `accepted` (Unix ms)，以及相对于 `accepted` 的微秒偏移：`dnsStart`、`dnsEnd`、`routed`、`dialStart`、`connected`（TCP 建连）、`tls`（出站 TLS/QUIC 握手）、`dialEnd`（出站就绪）、`targetTls`（MITM 目标 TLS 握手）、`decrypted`（MITM 客户端解密完成）。
   - **状态、耗时与失败/关闭原因**：
     - 拨号失败：`failure { kind: timeout|refused|unreachable|dns|handshake|other, message }`
     - 连接关闭：`ended { id, reason: local|remote|finished|timeout|reset|core|error|failed, endedAt (Unix ms), message }`
   - **跨模块关联 ID**：
     - `dnsQueries: u64[]` — 关联到 `dns.watch` 的 `DnsEntry.id`（仅在有 `dns.watch` 订阅且非 fake-ip/hosts 时填充）
     - `mitm: bool`、`mitmRefused: bool` — 关联 `mitm.exchanges({ connection: id })`
   - **Android App 归属（原生闭环）**：
     - `uid: u32?`、`process: string?`（包名，由 `ConcordPlatformHost.resolve_uid` + `resolve_package` 在内核建连时回填，**无需 Android 侧事后反查连接五元组**；App 展示名与图标由 UI/缓存层通过 `PackageManager` 按包名映射即可）。
3. **关键限制（必须由 `:core` 补齐）**：
   - **Concord 无内置连接历史 Ring Buffer**：`ConnTable` 仅维护当前活跃连接 `DashMap`（以及为 MITM 保留的 `closed_ids` 序号映射）。一旦连接关闭，仅通过 `connection.watch` 推送一次 `closed`+`ended` 后即从内存移除。
   - **因此 `:core` 必须常驻订阅 `connection.watch`**（建议在无 UI 展示时传 `counters: false` 省电省 CPU，或打开请求页时按需开启 `counters: true`），在 Kotlin 层维护定长环形历史缓冲区（如默认 2,000 条，可配置上限与清空）。

---

### 3.4 DNS 查询可观测性

> 源码依据：`crates/dns/src/record.rs`、`crates/dns/src/resolver.rs`、`crates/dns/src/enhance.rs`、`crates/dns/src/msg.rs`、`crates/api/src/bus.rs`。

1. **接口清单**：
   - `dns.watch`（流式，`policy = DropOldest`，无初始 snapshot，单订阅队列上限 `1024`）
   - `dns.query`（主动单次诊断查询，返回完整 `DnsQueryResult`，包含 `rcode`、`questions`、`answers`/`authorities`/`additionals`，其中每条 `DnsRecord` **带有精确 `ttl`**）
   - `dns.clearCache`、`dns.flushFakeIp`
2. **`DnsEntry` 原生字段**：
   - `id: u64`（进程内单调递增，与 `ConnectionInfo.dnsQueries` 对应）
   - `domain: string`、`type: string`（如 `A`、`AAAA`、`HTTPS`、`SVCB`、`TXT`、`TYPE65280`）
   - `initiator: string`（`app` | `rule` | `direct` | `proxy` | `other`）
   - `upstream: string`（实际命中的上游服务器地址，报错时为空）
   - `cached: bool`（是否命中缓存）
   - `answers: string[]`（IP/CNAME/RDATA 文本，由 `msg::answer_text` 格式化）
   - `rcode: string`（`NOERROR`/`NXDOMAIN`/`SERVFAIL` 等）、`error: string`
   - `delay: i64`（毫秒）、`time: i64`（Unix 毫秒）
3. **关键源码核验发现（重要 Gap！）**：
   - **无历史缓冲且按需生产**：`EventBus.wants_dns()` 在无订阅者时返回 `false`，此时内核不会构造/发送 DNS 事件，且 `ConnectionInfo.dnsQueries` 也会为空。`:core` 需保持一个常驻 `dns.watch` 订阅并写入定长 Ring Buffer。
   - **`fake-ip`、`hosts` 静态映射与 DNS Script 应答不会发出 `dns.watch` 事件**：在 `crates/dns/src/enhance.rs` 中，`fake_reply()`、`HostAnswer::Ips/Cname`、`script_reply()` 直接返回应答，未调用 `Trace::emit()`（只有真正进入 `Group::exchange_asked` 的缓存命中或上游查询才发出 `dns.watch`）。
   - **`DnsEntry` 不含 `ttl` 字段**：流式 `dns.watch` 的 `answers` 为纯字符串列表（无每条记录的 TTL）；只有主动调 `dns.query` 时才返回 `ttl`。

---

### 3.5 MITM 抓包能力与内存池约束

> 源码依据：`crates/mitm/src/ca.rs`、`crates/mitm/src/leave.rs`、`crates/mitm/src/capture.rs`、`crates/mitm/src/body_pool.rs`、`crates/mitm/src/limits.rs`、`crates/config/src/mitm/mod.rs`、`crates/api/src/control/mitm.rs`。

1. **CA 证书生命周期与信任校验门控（极关键！）**：
   - 存储位置：`$home/mitm/ca.crt` 与 `$home/mitm/ca.key`（ECDSA P-256，有效期 10 年，签发叶子证书使用统一 ECDSA P-256 密钥以降低签发开销，叶子有效期 45 天 / 15 天自动续期）。
   - RPC 接口：
     - `mitm.certificate`：查询当前 CA（返回 `{ pem, fingerprint, subject, not-before, not-after }` 或 `null`）
     - `mitm.generateCertificate`：生成/轮换新 CA（自动淘汰旧 CA 叶子与 TLS 会话，用户需重新安装信任）
     - `mitm.issueCertificate({ host })`：签发测试叶子 PEM，用于 Android 端调用 `TrustManagerFactory` 校验系统/用户证书存储是否已信任该 CA！
   - **信任门控机制（`leave.rs` + `MitmTrust.kt`）**：
     - Clash YAML 的 `mitm.decrypt-tls` 控制是否解密 TLS；若 YAML 设置了 `mitm.ca-fingerprint`，则只有在 `config.apply` / `config.patch` 的 `options.mitmTrustedCa` 传入匹配的 CA 指纹时，内核才会执行 HTTPS 解密（否则自动降级直通，避免未装证书导致全网 TLS 报错）。
     - 若 YAML 未设置 `ca-fingerprint` 且 `decrypt-tls: true`，则为 `Section::Open`，只要 `$home/mitm/ca.crt` 存在即解密。**推荐采用与 FlClash 一致的指纹校验模式**，启动前在 Android 侧校验 `KeyStore("AndroidCAStore")` 并传入 `options.mitmTrustedCa`。
2. **MITM 配置方式（Clash YAML `mitm:` 段，原生兼容 Surge 语法）**：
   - `mitm.enable: true`、`mitm.decrypt-tls: true`、`mitm.h2: true`、`mitm.auto-quic-block: true`
   - `mitm.hostname: ["*.example.com", "-api.apple.com"]`（支持通配符与 `-` 排除）、`mitm.hostname-disabled`
   - `mitm.url-rewrite`、`mitm.header-rewrite`、`mitm.body-rewrite`（支持正则与 `jq`）、`mitm.map-local`、`mitm.request-body-mock`、`mitm.script`、`mitm.modules`（原生支持 Surge `.sgmodule`、Loon 插件、QX 片段、Stash `.stoverride`）
   - 实时抓包开关：**无需重载配置**，通过 `config.patch({ options: { mitmCapture: true/false } })` 即时开关（关闭时自动清空 `CaptureStore` 释放内存）。
3. **抓包查询与 Header/Body 精确 API**：
   - `mitm.query`（分页/增量拉取全局抓包列表，单页最大 `64` 条）：支持按 `statuses`、`methods`、`kinds`（json/html/image/media 等）、`hosts`、`apps`、`rewritten`、`slowMs`、`text`、`from`/`to` 过滤，以及 `before` 游标分页、`since` 增量版本号、`facets` 统计、`rateFrom` 速率桶、`median-duration`。
   - `mitm.exchanges({ connection: u64 })`：按 `connection.watch` 的连接 ID 查该连接下的全部 HTTP/HTTPS 交易摘要（非常适合在请求详情页嵌入 HTTP 子交易列表）。
   - `mitm.exchange({ id: i64 })`：获取单条交易完整详情（`request-header`、`response-header`、`proto`、`reason`、`ttfb`、`duration`、`original-url`、`actions` 改写记录、`route` 规则链、`answer` 本地响应/拒绝原因）。
   - `mitm.body({ id: i64, response: bool })`：获取请求或响应正文，返回 `{ data: base64, truncated: bool, encoding: string }`（内核已自动尝试解压 gzip/br/zstd；仅当无法解码或留存原编码时 `encoding` 非空）。
4. **内存池限制与 Android PSS 防爆基线（重大坑点！）**：
   - Concord 的 `HostProfile::android()` 当前使用 `ResourceProfile::default()`（**不像 iOS 那样内置 44 MiB 硬上限**）。
   - 未显式配置 `mitm.limits` 时的引擎默认值（`crates/mitm/src/limits.rs`）：
     - `capture-entries = 2000`、`capture-bytes = 64 MiB`
     - `max-body-size = 10 MiB`、`body-buffer = 80 MiB`（`BodyPool` 跨重载 FIFO 字节配额）
     - `certificate-cache = 1024`、`script-concurrency = 4`、`script-memory = 480 MiB`
   - **落地方案（确保 `:core` 稳定在 25–50 MB PSS）**：
     1. `:core` 在应用配置时默认注入保守 `mitm.limits`（用户可在设置里按需调大）：
        - `capture-entries: 500`、`capture-bytes: 8388608` (8 MiB)
        - `max-body-size: 2097152` (2 MiB)、`body-buffer: 8388608` (8 MiB)
        - `certificate-cache: 256`、`script-concurrency: 2`、`script-memory: 25165824` (24 MiB)
     2. 通过 `options.memoryWatchdog = true`、`memoryLimit = 67108864` (64 MiB)、`memorySafetyMargin = 12582912` (12 MiB) 启用内核内置 OOM Watchdog（超阈自动清池、`malloc_trim`、并在危机时保护进程不被系统 LMK 强杀）。
     3. 在 `VpnService` 中监听 `onTrimMemory`/`onLowMemory` + 抓包开启时每 15s 轮询 `ActivityManager.getMemoryInfo`（应对 Android 14+ 减少 running trim 回调，参考 FlClash `MemoryPressureModule.kt`），动态下发 `core.setPressure(1|2|3)` 与 `core.releaseMemory()`。

---

### 3.6 协议支持与配置热重载行为

> 源码依据：`crates/config/src/proxy/parse.rs`、`crates/config/src/proxy/kind.rs`、`crates/proxy/src/snell/mod.rs`、`crates/config/src/proxy/parse/wireguard.rs`、`crates/engine/src/engine/install.rs`、`crates/engine/src/engine/tun.rs`。

1. **协议支持核验清单**：
   - **Snell**：原生支持 **v1 / v2 / v3 / v4 / v5（映射到 v4 协议族） / v6**；v3+ 支持 UDP；v6 支持 `mode` 与 `userkey`；支持 `obfs-mode`（`tls`/`http` 仅限 v1–v5，`shadow-tls`/`jls` 全版本；`restls` 暂未实现会明确报错隔离）。
   - **VLESS**：原生支持 **REALITY**（`reality-opts: { public-key, short-id }`）、XTLS Vision、VLESS Encryption、ECH、浏览器 TLS 指纹（BoringSSL），支持 `tcp`/`ws`/`grpc`/`h2`/`http`/`xhttp`/`httpupgrade`（注意：`ws` 上忽略 `reality-opts` 并回退普通 TLS）。
   - **Hysteria2** & **Hysteria (v1)**：原生支持（基于 vendored `quinn` + `salamander` 混淆 + 端口跳跃 + 带宽参数）。
   - **TUIC**：原生支持（v4/v5，QUIC + 拥塞控制）。
   - **Trojan** / **Shadowsocks (SS, 含 2022 + obfs/v2ray-plugin/shadow-tls/jls/gost-plugin)** / **SSR** / **VMess**：全部原生支持。
   - **WireGuard**：原生支持（单 peer 与多 `peers`、IPv4/IPv6、`reserved`、`mtu`、`remote-dns-resolve`、以及完整的 **AmneziaWG** 混淆参数 `amnezia-wg-option`）。
   - **其他支持协议**：`anytls`、`naive`（NaiveProxy，mihomo 不支持）、`masque`、`openvpn`、`mieru`、`ssh`、`shadowquic`、`trusttunnel`、`gost-relay`、`easytier`、`socks5`、`http`、`direct`、`reject`、`dns`、`rematch`。
   - **单节点隔离（Quarantine）**：某个节点配置写错或不受支持时，Concord 会将其隔离并在 `ConfigApplyResult.warnings` 中返回结构化告警，**不会导致整份配置加载失败**。
   - **辅助转换 RPC**：内核原生提供 `validate.proxies`、`validate.filters`、`convert.subscription`、`convert.encodeLinks`、`convert.decodeLinks`、`profile.inspect`、`proxy.definition`，非常适合阶段 2/3 实现节点手动编辑、URI 导入导出与实时表单校验！
2. **配置热重载行为（`config.apply` vs `config.patch`）**：
   - **`config.apply`（全量应用 Clash YAML 文件）**：
     - 支持 `whole`（传入 YAML 文件路径 + 可选 `sha256` 乐观锁 + `selection` 策略组记忆 + `options` + `host`）、`replay`（从 `$home` 极速重放上次已保存的配置，适合 Always-on VPN 冷启动）、`fallback`。
     - **Android TUN 不中断**：`crates/engine/src/engine/tun.rs` 中 `reconcile_tun` 检测到 `host_owns_tun() == true` 时直接返回，**不会销毁或重建 Android `VpnService` 的 TUN fd**。
     - **活跃连接行为**：正常热重载仅替换路由/DNS/出站运行时，**不会强行关闭已有活跃连接**（仅在配置加载失败退回 `fallback` 拒绝全部流量时调用 `close_all_connections()`）；新连接立即走新配置；DNS 缓存/Fake-IP 池通过 `Resolver::patch_from` 平滑迁移不丢映射；策略组选择可通过 `selection` 参数或 `$home` 持久化文件保留。
     - **监听端口热切换**：`hand_over_listeners` 平滑切换 mixed/http/socks 端口与认证凭据。
   - **`config.patch`（轻量热改）**：
     - 无需重写整个 YAML，支持实时修改 `mode`（`rule`/`global`/`direct`）、`allowLan`、`mixedPort`、`ipv6`、`logLevel`、`findProcessMode`、`tcpConcurrent`、`unifiedDelay`、`options`（含 `mitmCapture`、`mitmTrustedCa`、`memoryWatchdog`/`memoryLimit`）等。

---

## 4. 对比 Surge / Egern 目标的 Gap 清单

| 目标能力 | Concord 原生提供 | Gap / 限制 | 阶段 1–3 补齐责任方 |
|---|---|---|---|
| **请求列表（活跃 + 历史）** | `connection.watch` 实时流（含失败拨号、规则、策略链、微秒时间线、关闭原因） | **无内置历史 Ring Buffer**，连接关闭后即从内存移除 | **`:core` 层**：常驻订阅 `connection.watch`，维护定长 Ring Buffer（如 2,000–5,000 条）供 `:app` 分页/过滤查询 |
| **App 图标与名称** | 原生通过 `ConcordPlatformHost` 填入 `uid` 与 `process`（包名） | 无本地化应用名与图标 | **`:app` 层**：按包名缓存 `PackageManager.getApplicationLabel` + `getApplicationIcon`（LRU 内存缓存） |
| **规则命中链细节** | `rule`、`rulePayload`、`ruleIndex`、`chains`、`providerChains`、`rematchName`、`specialRules` | 入口为 `SUB-RULE` 时 `ruleIndex` 为 `null`；无“未命中规则遍历过程” | **`:app` 层**：展示完整 `rule` + `rulePayload` + `chains` 反转可视化（`入口组 → 子组 → 出口节点`）；`ruleIndex != null` 时支持跳转到规则列表高亮 |
| **请求耗时瀑布图** | `ConnectionTiming` 微秒级 10 阶段时间戳（DNS/路由/TCP/TLS/MITM） | 需客户端将微秒偏移换算为各阶段耗时条 | **`:app` 层**：基于 `ConnectionTiming` + `endedAt` 绘制 Surge/Egern 风格时间线瀑布图 |
| **DNS 查询记录** | `dns.watch`（域名、QTYPE、initiator、上游、缓存命中、answers、rcode、error、delay） | 1. 无历史缓冲；<br>2. **`fake-ip` / `hosts` / DNS script 不上报**；<br>3. **`DnsEntry` 无 TTL** | **`:core` 层**：常驻订阅 `dns.watch` 写 Ring Buffer（2,000 条），并在 UI 明确标注 `Fake-IP` 连接（从 `ConnectionInfo.dnsMode == "fake-ip"` 识别）；如需查 TTL，详情页提供“实时 `dns.query` 探测”按钮 |
| **HTTPS MITM 抓包** | 完整 CA 生成/导出/测试签发、Header/Body 查看、过滤搜索、`mitm.exchanges` 按连接关联 | 1. Android 需系统/用户信任引导（Android 7+ 非 Root 应用默认不信任用户 CA）；<br>2. 默认内存池偏大（64 MiB capture + 80 MiB body buffer） | **`:core` + `:app`**：实现 CA 导出 `.crt` + 一键跳转安装 + `mitm.issueCertificate` 自动检测信任状态；默认注入低内存 `mitm.limits` + 内存压力联动 |
| **手动节点/策略组/规则管理** | 完整 Clash YAML 引擎 + `validate.proxies` / `convert.decodeLinks` / `convert.encodeLinks` / `proxy.select` / `delay.run` | 内核不提供单个节点/规则的增量 CRUD RPC，配置文件由宿主管理 | **`:app` + `:core`**：使用原生 Clash YAML 作为单一真相源（SSOT），通过 Kotlin YAML AST/编辑器生成合法 YAML 并校验（`config.validate` / `validate.proxies`），保存后调 `config.apply` 无感热重载 |
| **后台 PSS 25–50 MB 控制** | Rust 低内存底座 + `core.releaseMemory` + `core.setPressure` + OOM Watchdog | `HostProfile::android()` 默认无硬上限；无 UI 时若一直开 `counters: true` 会增加唤醒 | **`:core` 进程隔离**：UI 进程退后台后可被系统回收，仅留纯原生 `:core`（无 Compose/图片缓存）；无 UI 连接时关闭 `counters` 采样并执行 `core.releaseMemory` |

---

## 5. 阶段 1 双进程工程目录结构与 IPC 架构建议

### 5.1 推荐 Gradle 多模块目录结构

```text
concord-surge/
├── third_party/concord/                 # Git submodule (上游 Rust 内核)
├── scripts/
│   └── build-concord-android.sh         # 编译 libconcord.so + 导出契约
├── native/
│   ├── include/concord.h                # C ABI 契约头（已入库）
│   ├── schema/api.json                  # JSON-RPC 2.0 Schema（已入库）
│   └── jniLibs/arm64-v8a/libconcord.so  # 本地构建产物（gitignored）
├── core-jni/                            # 极薄 Rust JNI 胶水 crate -> libconcord_jni.so
│   ├── Cargo.toml                       # 仅依赖 jni crate，动态链接 libconcord.so
│   └── src/lib.rs                       # JNI_OnLoad + FrameReceiver + PlatformHost 桥接
├── android/                             # Android Gradle 根工程
│   ├── settings.gradle.kts
│   ├── build.gradle.kts
│   ├── gradle/libs.versions.toml
│   ├── shared/                          # 跨进程共享模型 + AIDL / IPC 协议定义（纯 Kotlin，零 Compose）
│   ├── core/                            # :core 进程模块（android:process=":core"）
│   │   ├── ConcordVpnService.kt         # VpnService + protect/resolveUid/resolvePackage + TUN 托管
│   │   ├── CoreRuntime.kt               # JNI 加载 + JSON-RPC 会话管理 + Watchdog/TrimMemory
│   │   ├── ObservabilityStore.kt        # 活跃连接 + 请求历史/DNS Ring Buffer（有界内存）
│   │   └── CoreIpcService.kt            # 向 :app 暴露控制与实时流订阅的绑定服务
│   └── app/                             # 主 UI 进程（Jetpack Compose + Material 3）
│       ├── ui/dashboard/                # 开关、流量曲线、延迟与状态
│       ├── ui/requests/                 # Surge/Egern 风格请求流 + 详情时间线 + MITM 交易
│       ├── ui/dns/                      # DNS 查询记录 + 实时 dns.query 诊断
│       ├── ui/proxies/                  # 策略组切换、测速、手动节点/订阅管理
│       ├── ui/rules/                    # 规则列表与编辑
│       └── ui/mitm/                     # CA 证书管理、信任检测、MITM Host & 抓包开关
└── docs/
    └── concord-interface.md             # 本文档
```

### 5.2 `:app` ↔ `:core` 进程间 IPC 协议建议

在对比 **纯 Android Binder/AIDL** 与 **LocalServerSocket（或启用 `concord-ffi/listen` Unix Socket）** 后，阶段 1 推荐采用 **混合双通道（Binder 控制 + 专用大载荷分页/FD 传输）**：

1. **为什么不直接让 `:app` 跨进程直连 Concord 的 `concord_listen` Unix Socket？**
   - 原因一：`:core` 需要维护 **请求历史 Ring Buffer** 与 **DNS 历史 Ring Buffer**（Concord 本身不保存历史），且 `:app` 进程可能随时被用户划掉或被系统回收，而 `:core` 必须持续记录；如果 `:app` 直接连 Concord，历史状态仍需额外 IPC 从 `:core` 读取。
   - 原因二：`bins/android` 默认未启用 `concord-ffi/listen` feature，保持上游零 patch 最稳妥。
2. **推荐 IPC 分层设计**：
   - **主控制与状态通道（AIDL `ICoreService` + `ICoreCallback`）**：
     - 走 Android 原生 `bindService`（绑定到 `android:process=":core"`），天然具备进程保活解耦、死锁/死亡通知（`linkToDeath`）、同 UID 权限隔离（`android:exported="false"`）。
     - 负责：启停 VPN、应用/热改配置（`config.apply`/`config.patch`）、策略组选节点（`proxy.select`）、测速（`delay.run`）、MITM CA 管理、以及推送轻量增量事件（流量速率、状态变化、连接/DNS 摘要 delta）。
     - **严禁直接通过 Binder 传输大体积 MITM Body**（Android Binder 事务缓冲区整进程共享仅 1 MB，超 200 KB 极易触发 `TransactionTooLargeException`）。
   - **大载荷读取通道（`ParcelFileDescriptor` 匿名管道 / 共享内存 `SharedMemory`）**：
     - 获取 `mitm.body`（最大 2–10 MiB）或导出完整 YAML/抓包 HAR 时，`:core` 通过 `ParcelFileDescriptor.createPipe()` 或 `android.os.SharedMemory` 将字节流安全零拷贝传递给 `:app`，彻底规避 Binder 1 MB 限制。
   - **UI 感知按需降频（省内存 + 省电）**：
     - 当 `:app` 退后台或 `unbindService` 时，`:core` 自动：
       1. 将 `connection.watch` 降级为 `counters: false`（仍保留连接开关与历史记录，但停止高频字节计数唤醒）；
       2. 暂停 `traffic.watch`（仅在通知栏需要网速时保留 1–2s 间隔）；
       3. 触发一次轻量 `core.releaseMemory()`，确保后台常驻 `:core` 进程 PSS 稳控在 **25–50 MB** 区间。

4. **引擎、VPN 与本地代理的配合（迭代 2）**：
   - `tun.start` 会自行启动引擎和监听端口，`tun.stop` 会一并停止。VPN 运行时不能调用 `engine.stop`。
   - 无 VPN 的本地代理由 `ICoreService.startLocalProxy()` / `stopLocalProxy()` 控制。配置没有端口时返回 `data = "no_local_port"`，界面引导写入 `mixed-port`。
   - VPN 停止后，若本地代理仍需运行，则重新 `engine.start`；否则不保留任何端口。
   - `CoreStatus.engine` 来自 `engine.state` 流，包含监听地址和 `faults`。监听地址由配置推算，已故障的服务会剔除。
5. **配置文本的读写约束（迭代 2）**：
   - 所有 YAML 读取都经过 `SafeYaml`，规避 snakeyaml-engine 在缓冲区边界拆开 emoji 的崩溃。解析失败抛 `YamlParseException`，对外以 `yamlParseError` 呈现，不返回空列表。
   - `saveRulesListJson(rules, baseDigest)` 需带上所编辑列表的 `rulesDigest`，配置已变化时拒绝保存。
   - `YamlEditGuard` 在写入前比较修改前后的结构，未打算修改的顶层键若有变化则取消保存。

---

## 6. 需要提前知晓的坑点与决策点

1. **Android 7+ 非 Root 设备 HTTPS MITM 信任限制**：Android 系统默认仅让明确配置 `network_security_config` 的 App（或浏览器）信任用户 CA；对大多数第三方 App 进行 HTTPS MITM 抓包仍需 Root（Magisk Move Certificates / System CA）或目标 App 自行信任用户证书。客户端应在 MITM 引导页明确提示，并通过 `mitm.issueCertificate` + `AndroidCAStore` 自动检测当前信任状态。
2. **Fake-IP 模式下的 DNS 观测取舍**：Concord 在 `fake-ip` 模式下不向 `dns.watch` 发送 Fake-IP 分配事件，且 `ConnectionInfo.dnsQueries` 为空。若用户极度看重每个域名都出现在 DNS 记录页，需在 UI 层说明（或提供 `redir-host` 模式切换选项，或者在未来评估是否向上游提交 PR 补充 fake-ip/hosts 观测事件）。
3. **Go `tsnet` 版本漂移**：当前 `crates/tsnet/go/go.mod` 严格校验 `toolchain go1.27.5`（本机为 `go1.27.4`）。因阶段 0–3 不需要 Tailscale Mesh，构建脚本默认跳过 Go 编译，确保零 Go 运行时与最小体积。若后续需要 Tailscale Mesh，再升级 Go 至匹配版本并随 APK 打包 `libconcord_tsnet.so`。
4. **首版单 ABI (`arm64-v8a`)**：现代真机均为 `arm64-v8a`，单 ABI 约 41.6 MiB；后续如需在 x86_64 模拟器调试，扩展 `scripts/build-concord-android.sh` 增加 `--target x86_64-linux-android` 参数即可。
