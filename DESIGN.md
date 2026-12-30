# Concord Surge — Design System, Motion & Interaction Specification

> Single source of truth for Concord Surge's visual language, motion physics, interaction grammar, and Android UI architecture.
> Runtime tokens live in [ConcordTheme.kt](android/app/src/main/java/io/concordsurge/ui/theme/ConcordTheme.kt) and [SurgeDesignSystem.kt](android/app/src/main/java/io/concordsurge/ui/theme/SurgeDesignSystem.kt).

---

## 1. Visual Identity & Surface Philosophy

Concord Surge brings **iOS 26 Surge 6's calm, precision-engineered network instrument aesthetic** to native Android (Jetpack Compose) while honoring Android platform guarantees (edge-to-edge insets, system Back gesture, 48 dp touch targets, dynamic font scale, 120 Hz smoothness).

### Surface & Elevation Hierarchy (Never stack identical tones)
| Layer | Dark (OLED) | Light (iOS Grouped) | Usage |
| :--- | :--- | :--- | :--- |
| **Canvas** (`background`) | `#000000` (Home: subtle deep navy radial wash) | `#F2F2F7` | Screen backdrop |
| **Card / Inset Group** (`surfaceContainer`) | `#171719` + `0.6dp` specular rim (`cardBorder`) | `#FFFFFF` + hairline rim | Primary grouped containers |
| **Elevated / Inset Tile** (`surfaceContainerHigh`) | `#262629` | `#E5E5EA` | Controls inside cards, inputs, menus |
| **Highlight / Track** (`surfaceContainerHighest`) | `#343438` | `#D9D9DE` | Progress tracks, active pills |
| **Liquid Glass Chrome** (`glassTop` → `glassBottom`) | Hardware `RenderEffect` blur (`22dp`, cached) + bright top hairline | Frosted white blur + white top edge | Floating tab bar, circular nav buttons |

### Semantic Accent Roles
- **Primary Blue (`#0A84FF` / `#007AFF`)**: Active selection, primary actions, links, download telemetry.
- **Running Green (`#30D158` / `#1B8038`)**: Active VPN/Core, `DIRECT` route, healthy latency (`< 150 ms`), switch ON (`#34C759`).
- **Warning Amber (`#FFB340` / `#946200`)**: Upload telemetry, medium latency (`150–400 ms`), paused stream, unsaved state.
- **Destructive Red (`#FF453A` / `#D70015`)**: Errors, `REJECT` route, failed/timeout latency, irreversible deletion.
- **Proxied Violet/Indigo (`groupStart #50309A` → `groupEnd #38207F`)**: Policy groups routing through proxies, MITM / Rewrite / Module accents.

### Spacing & Shape Scale (`SurgeSpacing` / `SurgeRadius`)
- **Spacing**: `xxs = 4dp`, `xs = 8dp`, `sm = 12dp`, `md = 16dp` (canonical horizontal page margin & card inner padding), `lg = 20dp`, `sectionGap = 24dp`.
- **Corner Radii**: `tag = 6dp`, `icon = 10dp` (jewel squircle), `inset = 14dp` (text fields, nested tiles), `menu = 18dp`, `card = 24dp` / `hero = 26dp`, `sheet = 28dp`, `pill = CircleShape`.
- **Typography**: iOS-proportioned fixed `sp` hierarchy (`displaySmall 34sp` large titles → `titleLarge 20sp` → `bodyLarge 16sp` → `bodyMedium 14sp` → `labelSmall 11sp`). **All live rates, counters, latencies, timestamps, and sizes MUST use tabular numerals (`fontFeatureSettings = "tnum"`)** so figures never jitter horizontally.

---

## 2. Unified Motion Language (`SurgeMotion`)

Every motion in Concord Surge belongs to **one of four physical archetypes**. Magic durations or ad-hoc easings inside screens are forbidden; always reference `SurgeMotion`.

| Archetype | Token | Physics / Curve | Purpose & Rules |
| :--- | :--- | :--- | :--- |
| **1. Spatial Container Morph** | `SurgeMotion.ContainerMorphSpring` / `ContainerCollapseSpring` | Expand `dampingRatio = 0.92f, stiffness = 460f`; Collapse critically damped `dampingRatio = 1.0f, stiffness = 560f` (`visibilityThreshold = 0.0005f`) | **Policy group cards expanding in-place** at their grid row, wrapping their 2-column translucent sub-card grid over a single unified surface background while a stationary scrim dims the background. Zero-recomposition layout/draw morphing with pixel-identical collapsed crossfade for flicker-free handoff. |
| **2. Hierarchical Push / Pop** | `SurgeMotion.pushPopTransition(push)` | `CubicBezier(0.28f, 0.85f, 0.22f, 1.0f)`, `270ms`, `-25%` underlying parallax + strict `zIndex` | All secondary screens (`SurgeSecondaryPage`: Node Editor, Group Editor, Rules, Profiles, Modules, MITM, Settings, Request Detail, etc.). |
| **3. Tactile Micro-Response** | `SurgeMotion.PressDownMs (90ms)` / `PressUpMs (170ms)` / `TactileSpring` (`0.84f, 420f`) | GPU `graphicsLayer` scale only (`ScaleCard = 0.97f`, `ScalePill = 0.95f`, `ScaleIcon = 0.90f`) | Instant feedback on pointer-down (never wait for click release). Sliding spring thumb for `SurgePillSegments`, liquid stretch thumb for `SurgeSwitch`, glass pill slide for `SurgeFloatingGlassTabBar`. |
| **4. Inline Disclosure & Crossfade** | `SurgeMotion.disclosureEnter()` / `sectionCrossfade()` | `180–200ms` ease-out expand/fade | Collapsible sections (Advanced options, CA details, Search bar reveal, Timing waterfall, Configure sub-tabs). |

### Non-Negotiable Motion Rules
1. **Never animate from `scale(0)`**: Elements materialize from real bounds or `scale >= 0.94f`.
2. **Spatial symmetry**: Whatever expands from a card collapses back into that exact card; whatever pushes from the right exits to the right.
3. **Direct manipulation & velocity handoff**: Expandable cards support dragging downward on the header with 1:1 tracking and momentum projection on release.
4. **Never choreograph high-frequency live data**: Real-time request rows, DNS rows, logs, and traffic counters update cleanly without entrance animations.
5. **GPU-only transforms**: Press feedback and background recede animate `scaleX/scaleY/alpha/translationY` inside `graphicsLayer`, avoiding relayout.

---

## 3. Interaction & Surface Grammar (`SurgeInteraction`)

### Which Surface to Use?
- **In-Place Expanding Card (`SurgeExpandableCardOverlay`)**: Switching selection inside a card visible on a grid (e.g. tapping a Policy Group card on `代理` tab). Keeps visual & spatial context without breaking flow with a detached bottom sheet.
- **Secondary Page (`SurgeSecondaryPage`)**: Creating/editing structured objects or inspecting deep telemetry (Node Editor, **Policy Group Editor**, Proxy Config, Rules, Profiles, Modules, MITM, DNS, Requests, Settings, Logs, YAML Editor). Always uses the unified floating-scrim `SurgePageHeader` with iOS `ChevronLeft` glass button and respects system Back.
- **Action Sheet (`ConcordSheet` + `SheetRow`)**: Choosing a creation method or quick menu (Add Proxy/Group, Add Profile, Install Module, Appearance picker, DNS record quick sheet). Rows always use glossy `SurgeIconTile` squircle badges + chevron.
- **Dialog (`ConcordDialog`)**: Short focused text entry (URL install, port number, rename) or irreversible destructive confirmation (`ConfirmDialog`, `DiscardChangesDialog`). Always uses `SurgeTextField` and `SurgePillButton` — **never raw Material `OutlinedTextField`, `Switch`, `RadioButton`, or `TopAppBar`**.

### Haptic Feedback Contract (`SurgeHaptics`)
- `tick()` (`TextHandleMove`): Tab bar switch, `SurgeSwitch` toggle, `SurgePillSegments` change, policy node selection, outbound mode change.
- `longPress()` (`LongPress`): Triggering single-node delay test or context gestures.
- Never fire haptics on passive scrolls or background updates.

---

## 4. Proxy & Policy Group Architecture

Every place that manages outbound proxies treats **Nodes (`proxies:`)** and **Policy Groups (`proxy-groups:`)** as first-class citizens:
- **代理 Tab (`ProxiesScreen`)**:
  - Policy group 2-column grid → **tap card to expand in-place** (with speed test, sort-by-delay, node selection, and direct **"编辑"** entry to `ProxyGroupEditorScreen`).
  - Top actions / `+` sheet → **添加节点**, **添加策略组**, **导入分享链接**, **粘贴节点 YAML**.
- **配置 → 出站模式 → 代理 (`ProxyConfigScreen`)**:
  - Hero card provides both **`添加代理…`** and **`添加策略组…`**.
  - Tapping a node opens `NodeEditorScreen`; tapping a policy group opens `ProxyGroupEditorScreen` (with full lossless YAML editing & safe rename/delete propagation).
