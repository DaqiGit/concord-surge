# Concord Surge 设计规范：潮 2.0（Luminous Precision / 光潮）

> 视觉、材质、动效与交互规范。运行时 Token 在 [ConcordTheme.kt](android/app/src/main/java/io/concordsurge/ui/theme/ConcordTheme.kt)、[MorandiPalettes.kt](android/app/src/main/java/io/concordsurge/ui/theme/MorandiPalettes.kt) 与 [SurgeDesignSystem.kt](android/app/src/main/java/io/concordsurge/ui/theme/SurgeDesignSystem.kt)，共用组件在 `SurgeSurfaceKit.kt` 和 `Components.kt`。文档与代码同步演进。

Surge 是涌浪，网络是精密仪器。深色如曜石映光，浅色如素瓷含影；常规界面克制清朗，语义遥测色一眼辨明快慢、加密与故障。

---

## 1. 视觉与材质系统

### 1.1 分层材质与高光描边（Specular Depth）

卡片不再依赖在深色底上不可见的纯黑阴影，而是通过单 pass `Modifier.surgeCardMaterial`（`drawWithCache`，零重组）建立清晰物理层次：

- **微幅顶光渐变面**（`cardSheenTop -> cardSheenBottom`）：3–5% 垂直明度渐变，赋予卡片阳极氧化/素瓷质感。
- **定向 1px 顶光高光边**（`specularTop -> specularBottom`）：顶部承接柔光、底部淡出；在深色曜石画布上自然浮起，不靠粗硬边框。
- **染色投影**（`cardShadow`）：浅色下携带主题色相，深色下为柔和暗影。
- **分组懒列表**（`Modifier.surgeGroupedRow(isFirst, isLast)`）：首行承接顶光边、中段仅留极细侧边、尾行闭合底边，多行合为一张无缝卡片，且新行插入顶部时中段行不触发无效重组。
- **液态玻璃浮层**（`glassFill` + `surgeSpecularRim`）：仅用于悬浮导航胶囊坞（`SurgeDock`）与悬浮轻提示（`ConcordSnackbarHost`），透出滚动呼吸感，绝不置于密集正文或表格之后。

### 1.2 默认配色：潮汐 2.0（Obsidian / Porcelain Alabaster）

| 层 | Token | 深（曜石） | 浅（素瓷） |
| :--- | :--- | :--- | :--- |
| 画布 | `background` | `#070B10` | `#EFF3F7` |
| 弹层底 | `sheetBackground` | `#0C1219` | `#EAF0F5` |
| 卡片 | `surfaceContainer` | `#10161E` | `#FFFFFF` |
| 内嵌 | `surfaceContainerHigh` | `#17202B` | `#E8EEF4` |
| 轨道 | `surfaceContainerHighest` | `#222E3C` | `#D5DFEA` |
| 墨 | `onSurface` / `primary` | `#EDF3F8` | `#0E1822` |
| 次墨 | `onSurfaceVariant` | `#9AA9B9` | `#4C5C6C` |
| 潮 | `secondary` | `#45DFD4` | `#006E68` |
| 琥珀 | `tertiary` | `#F5BA55` | `#8C5200` |
| 珊瑚红 | `error` | `#F87670` | `#BA2A24` |
| 海 / 光晕 | `sea` / `seaAura` | `#06292E` / `#136870` | `#073A40` / `#187C82` |

### 1.3 语义遥测色与语法高亮（`TelemetryColors` & `SyntaxColors`）

打破“全部信息一律灰白”的单调限制，在所有 5 套配色下统一使用经过 WCAG AA 校验的克制语义遥测色，让延迟、状态码、建连阶段与协议一眼可读：

| 语义 | Token (`MaterialTheme.telemetryColors`) | 深 | 浅 | 典型用途 |
| :--- | :--- | :--- | :--- | :--- |
| **健康 / 快** | `healthy` | `#34D8A4` | `#086E4D` | `< 150 ms`、HTTP `2xx`、运行中、监听中、TCP 阶段 |
| **留意 / 慢** | `caution` | `#F5BA55` | `#8A5000` | `150–400 ms`、HTTP `4xx`、`PUT/PATCH`、证书未信任、MITM 阶段 |
| **异常 / 断** | `critical` | `#F87670` | `#B42722` | `> 400 ms`、超时/失败、HTTP `5xx`、`REJECT`、`DELETE` |
| **代理 / 流量** | `flow` | `#45DFD4` | `#006964` | 代理转发、下载波形、`GET`、Proxy 阶段 |
| **加密 / 改写** | `encrypted` | `#AC9CFF` | `#523BBD` | MITM / TLS / QUIC、上传倒影、`POST`、TLS 阶段 |
| **解析 / 跳转** | `dns` | `#66BEFA` | `#145CA6` | DNS 查询、HTTP `3xx`、DNS 阶段 |
| **直连 / 中性** | `direct` | `#96A5B5` | `#52606E` | `DIRECT` 流量与中性指标 |

语法色（`MaterialTheme.syntaxColors`：`key`、`string`、`number`、`bool`、`punct`）专用于 HTTP/JSON/YAML 正文与头检查器。

- 所有正文与遥测标签在 `surfaceContainer` 与 `surfaceContainerHigh` 上对比度均 ≥ 4.5:1（主正文 ≥ 7.0:1，图形标记 ≥ 3.0:1），由 `PaletteContrastTest` 强制覆盖全部 10 套主题变体。
- `ui/theme/` 之外禁止硬编码 `Color(0x…)`，禁止通过 `isDark` 挑色（弹层遮罩透明度统一读 `extraColors.scrimAlpha`）。

### 1.4 莫兰迪配色（豆沙 / 苔绿 / 雾蓝 / 藕荷）

四套 OKLCH 单色相莫兰迪配色（值在 [MorandiPalettes.kt](android/app/src/main/java/io/concordsurge/ui/theme/MorandiPalettes.kt)）完整继承 Tide 2.0 的顶光高光边、微幅渐变面、液态玻璃浮层与统一遥测/语法色，兼顾柔和气质与专业可读性。

### 1.5 字与尺寸

- **Sofia Sans**（SIL OFL 1.1）配系统中文回退，全局等宽数字（`tnum`）。
- 字号：`48` 首页实时速率，`28` 页标题与大数字，`22` 二级标题与卡片主值，`17` 行标题与正文，`15` 次级，`13` 说明，`12` 最小。
- 圆角 `SurgeRadius`：`6` 标签，`10` 图标底，`12` 内嵌，`16` 紧凑卡片/网格/轻提示，`20` 卡片，`24` 弹层/水窗，胶囊 `CircleShape`。
- 间距 `SurgeSpacing`：`4 8 12 16 20 24`。触控目标 ≥ 48dp（密集列表次要按钮 ≥ 34dp，推荐 40dp）。

---

## 2. 导航架构与核心仪表面板

### 2.1 四栏主导航与单入口原则

| 页面 | 职责 |
| :--- | :--- |
| **首页** | 看状态与即时切换（出站模式、释放内存、DNS、Tailscale、策略命中、流量概览） |
| **代理** | 策略组矩阵、节点测速、抖动曲线与 13 项流媒体/AI 解锁诊断 |
| **配置** | 配置档案与版本历史、订阅自动更新与三方合并、节点/规则/订阅源/分应用、MITM（改写、Map Local、网络脚本）、模块、脚本与小部件、本机与局域网代理 |
| **更多** | 路由测试与 DNS 溯源、核心日志、IPv6 / REJECT-DROP / 屏蔽 QUIC / 智能选路、远程控制（访问权限、脱敏与请求增量导出遥测）、内存与后台、加密备份与恢复、历史与维护、外观与更新 |

- **每个功能只有一个主入口。** 其他地方只允许与当前内容直接相关的跳转（例如水窗与总量中的请求/连接跳请求、流量格跳持久化流量统计 Usage Ledger、规则页跳路由测试、MITM 抓包详情一键生成改写规则、模块页跳网络脚本、远程控制与 Tailscale 互跳）。
- **出站模式、释放内存、DNS、Tailscale 只在首页。** 配置页和更多页不重复放置。

### 2.2 首页与「光潮信号窗」（`TideHero` 2.0）

- **大气光晕**：运行中整张水窗灌入深海色（`sea`）与柔和径向光晕（`seaAura`），画布顶部同步泛起低饱和潮光；停止时退回顶光素面卡片。
- **双通道发光波形**：下载为青色垂直渐层 + 双 pass 柔光浪尖 + 实时前端信标点；上传为基准线下的淡紫倒影；320 ms 液态阻尼平滑缩放 Y 轴，避免每秒跳变。
- **60 秒横向擦洗**：左右拖动波形区域即可逐秒定位历史速率（十字准线 + 触感反馈），松手回到实时；轻触水窗打开最近请求。
- **实时出口徽标**：运行时在标题下方展示当前主出口节点与延迟语义色点。
- **性能隔离**：`trafficFlow` 与 `historyFlow` 下沉至独立子组合，每秒速率刷新零重组水窗头部与电源键。

### 2.3 Bento 遥测首页（`DashboardScreen`）

- **总量三联 Bento 舱**：请求数、活跃连接（活跃时亮起健康绿点与潮色数字，轻触进入请求列表）、总流量（轻触进入持久化流量统计 Usage Ledger）各成紧凑高光舱。
- **出站模式与本机状态**：裁切层无缝反色分段条（支持横向拖选）+ 本机端口监听/MITM 实时语义指示点。
- **均衡双半宽仪表瓦片**：内存瓦片内置预算占用进度条（健康/留意/危险三级变色），DNS 瓦片内置缓存占比条；采用均衡定高布局（不使用 `IntrinsicSize.Min`），消除计数刷新触发的双重测量。
- **策略命中占比带**：单 pass 绘制定滑动画三段占比带（代理 `flow` / 直连 `direct` / 拒绝 `critical`），配合 `animateItem` 支持卡片排序平滑补位。

---

## 3. 核心交互组件

- **悬浮液态玻璃胶囊坞（`SurgeDock`）**：`62dp` 居中浮起胶囊，顶光高光边，激活胶囊随滑动速度微幅弹性拉伸（纯绘制阶段零重组），支持手指横向滑选 4 个标签（首页 / 代理 / 配置 / 更多）并附带边界触感。
- **裁切层无缝分段器（`SurgePillSegments`）**：激活层文字按滑动墨色胶囊边界实时像素级裁切反色，彻底消除滑过瞬间的灰底灰字过渡，并支持 1:1 横向拖选。
- **纯绘制触感开关（`SurgeSwitch`）**：轨道与按压拉长滑块完全在绘制阶段完成（零重组零重排），同时支持点击与横向滑动切换。
- **筛选胶囊（`SurgeFilterPill`）**：支持选中态与长按排除态（红语义描边 + 删除线 + 无障碍自定义动作），用于请求协议与拦截记录快速过滤。
- **悬浮轻提示（`ConcordSnackbarHost`）**：带语义状态点的高光胶囊轻提示，支持横向惯性滑走关闭。
- **全域大字体自适应行（`SurgeGroupedRow` / `SurgeListRow` / `SurgeCheckRow`）**：通过 `shouldStackGroupedRowValue` 在系统字体 ≥ 1.2x 或超长值时自动将右侧值折落至标题下方全宽展示，根治 1.3x 字体下的截断问题（如「保留条数」）。

---

## 4. 动效物理与无障碍

时长与物理参数统一从 `SurgeMotion` 获取：

| 类型 | 用途 |
| :--- | :--- |
| `surgePressScale`（`Modifier.Node`） | 零重组纯 GPU 按压压缩：按下 `85ms SnappyOutCurve`，松手 `PressReleaseSpring`（0.88 / 600） |
| `ContainerMorphSpring` / `ContainerCollapseSpring` | 策略组原位展开与收回，支持 Apple 渐近橡皮筋阻力（`rubberband`）与松手初速度无缝交接（`normalizedDismissVelocity`） |
| `pushPopTransition` | 二级页面推入推出，270 ms，底层 25% 视差 |
| `sectionCrossfade` / `disclosureEnter` | 子页切换与折叠展开（退出比进入快 ~20%） |
| `TideMs` / `TideCurve` | 首页水窗涨潮动画（1.1 s） |

- **减弱动态效果（`LocalReducedMotion`）**：自动读取系统 `ANIMATOR_DURATION_SCALE == 0f`，将位移动画、容器变形、按压缩放与涨潮平滑降级为 150 ms 静默淡变。
- 不从 `scale(0)` 出现（最小 `0.94`）；不做无意义的循环装饰动画。
- 触感：`tick()` 用于电源开关、标签切换、分段/滑块边界、节点选择；`longPress()` 用于长按操作菜单。
