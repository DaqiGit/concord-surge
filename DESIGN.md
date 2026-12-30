# Concord Surge — Design System, Motion & Interaction Specification

> Single source of truth for Concord Surge's visual language, motion physics, interaction grammar, and Android UI architecture.
> Runtime tokens live in [ConcordTheme.kt](android/app/src/main/java/io/concordsurge/ui/theme/ConcordTheme.kt) and [SurgeDesignSystem.kt](android/app/src/main/java/io/concordsurge/ui/theme/SurgeDesignSystem.kt).

---

## 1. Visual Identity, Color Restraint & Surface Philosophy

Concord Surge brings **iOS 26 Surge 6's calm, precision-engineered network instrument aesthetic** to native Android (Jetpack Compose) while honoring Android platform guarantees (edge-to-edge insets, system Back gesture, 48 dp touch targets, dynamic font scale, 120 Hz smoothness).

> **First-Class Principle — Color Restraint (色彩克制)**:
> **默认无彩色，按需引入颜色。每一个彩色元素都必须能解释它传达了什么状态、数据或操作。仅用于装饰、区分功能类别或增加视觉丰富度的颜色一律移除。**

### Surface & Elevation Hierarchy (Never stack identical tones)
| Layer | Dark (OLED) | Light (iOS Grouped) | Usage |
| :--- | :--- | :--- | :--- |
| **Canvas** (`background`) | `#000000` (pure OLED neutral, no decorative colored wash) | `#F2F2F7` | Screen backdrop |
| **Sheet** (`extraColors.sheetBackground`) | `#101012` | `#F2F2F7` | Modal bottom sheet backdrop, one step below inset cards |
| **Card / Inset Group** (`surfaceContainer`) | `#171719` + `0.6dp` specular rim (`cardBorder`) | `#FFFFFF` + hairline rim | Primary grouped containers |
| **Elevated / Inset Tile** (`surfaceContainerHigh`) | `#262629` | `#E5E5EA` | Controls inside cards, inputs, neutral icon tiles, choice chips, code plates, menus |
| **Highlight / Track** (`surfaceContainerHighest`) | `#343438` | `#D9D9DE` | Progress tracks, active pills |
| **Liquid Glass Chrome** (`glassTop` → `glassBottom`) | Hardware `RenderEffect` blur (`22dp`, cached) + bright top hairline | Frosted white blur + white top edge | Floating tab bar, circular nav buttons |

> **Restraint Rule**: Having five elevation layers does **not** mean every element needs a box. Context headers, form section labels, and footnotes sit directly on the Canvas or Sheet surface without extra card wrappers.

### Separators vs. Card Borders
- **Row Separators (`extraColors.separator`)** are independent of `cardBorder` and `outlineVariant`: Dark `0x24FFFFFF` (~14% white), Light `0x293C3C43`, rendered at physical-pixel-rounded `0.5dp` (at least `1px`). Rows with leading icons indent to the text start (`66dp`); text-only rows indent `16dp`.
- **Card Rims (`extraColors.cardBorder`)** remain ultra-subtle (`0x14FFFFFF` dark / `0x0D000000` light) so groups feel lifted without looking boxed.

### Semantic Accent Palette (Strictly 5 Semantic Colors)
> **Color signals network state first, and interactivity second.** Neon/candy accents (`magenta`, `berry`, `coral`, pink-violet gradients, cross-hue rainbow bars) are forbidden.
- **Primary Blue (`#3B88F0` / `#1463CC`)**: Primary actions, active selection, links, download telemetry.
- **Running Green (`#48BE83` / `#217A50`)**: Active VPN/Core, `DIRECT` route, healthy latency (`< 150 ms`), switch ON.
- **Warning Amber (`#DDA75A` / `#905C14`)**: Upload telemetry, medium latency (`150–400 ms`), warnings, unexposed/unsaved state.
- **Destructive Red (`#F07171` / `#BF3434`)**: Errors, `REJECT` route, failed/timeout latency, irreversible deletion.
- **Proxy Indigo (`#9898DC` / `#5959A5`)**: Proxy exit indicator, policy chains, MITM/AAAA semantic tags.

### Hard Color Budget & Neutral Icon Contract
| Scope | Hard Limit |
| :--- | :--- |
| Settings / Tools / More / Configure screens | `1` primary accent + at most `1` status accent at rest |
| Dashboard / Diagnostics / Policy Stats | At most `3` accents at rest (data charts & real faults may expand strictly for data meaning) |
| Single ordinary card | At most `1` accent |
| Functional & category icons (`SurgeIconTile`) | **Zero decorative color by default**: 34dp / 10dp `surfaceContainerHigh` tile + cool neutral glyph; no solid rainbow fills, no white sheen gradients, no bright rims. Same feature uses the same icon across screens. |
| Large colored backgrounds, gradients & card `glow` | **Forbidden** (`SurgeCardSurface` has no `glow` parameter). Real alerts use small status dots/tags/text and at most a `6%–10%` (max `12%`) static tinted fill. |

### Action Hierarchy
| Tier | Visual Form | Canonical Primitive | Usage |
| :--- | :--- | :--- | :--- |
| **Primary** | Solid blue capsule, full-width or clear primary CTA | `SurgePillButton(filled = true)` | Add & apply, save, primary confirmation |
| **Tonal** | Neutral `surfaceContainerHigh` tile + optional subtle semantic dot/tint | `SurgeTonalAction` | Equal-weight quick routing actions inside cards |
| **Quiet** | Borderless, background-free tinted icon/label (≥48dp touch area) | `SurgeQuietAction` | Card header helpers (Copy, Probe DNS, Expand details) |
| **Destructive** | Red text on a dedicated full-width action row (confirmed when irreversible) | `SurgeFormActionRow` | Disconnect active socket, regenerate token, delete |
| **Selection** | Neutral inset container with clear highlight + checkmark/radio semantics | `SurgeChoiceChip` / `SurgeCheckRow` | Form dimensions, policy choices, endpoint selection |

### Trailing Symbol & Control Grammar
- **Trailing symbols communicate exact consequence**:
  - `›` (`SurgeChevron`): navigates to a deeper page or picker. Never put `›` on a copy-only or toggle row.
  - `Copy` (`Icons.Outlined.ContentCopy`): copies value/config to clipboard without navigation.
  - `✓` (`Icons.Rounded.Check`): marks current active selection.
  - `⌄` (`Icons.Outlined.ExpandMore`): expands/collapses inline disclosure or menu.
  - `SurgeSwitch`: toggles an immediate persistent setting.
  - **None**: read-only informational rows.
- **Control selection rules**:
  - `SurgeFilterPill`: lightweight list-top filters only (transparent unselected state). Never use inside forms.
  - `SurgePillSegments`: 2–3 short, mutually exclusive labels that never truncate; put detailed explanations in a footnote below.
  - `SurgeChoiceChip`: form single-select options with variable count/width (solid neutral surface unselected, clear highlight selected, ≥48dp touch target).
  - `SurgeCheckRow` / `SurgeFormCheckRow`: long labels or options requiring descriptions.
  - `SurgeEndpointRow`: multi-line network endpoint rows (IPv4/IPv6/URL) with full-width non-truncating monospace value and independent copy hit-target; never stuff long addresses into `SurgeListRow.value`.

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
- **Action Sheet (`ConcordSheet` + `SheetRow`)**: Choosing a creation method or quick structured action (Add Proxy/Group, Add Profile, Install Module, Appearance picker, Quick Add Rule, DNS record quick sheet). Sheet backdrop uses `extraColors.sheetBackground` so grouped cards (`surfaceContainer`) read cleanly; row trailing symbols match the actual action (`›` for navigation, Copy/Checkmark/none otherwise).
- **Dialog (`ConcordDialog`)**: Short focused text entry (URL install, port number, rename) or irreversible destructive confirmation (`ConfirmDialog`, `DiscardChangesDialog`). Always uses `SurgeTextField` and `SurgePillButton` — **never raw Material `OutlinedTextField`, `Switch`, `RadioButton`, or `TopAppBar`**.

### Haptic Feedback Contract (`SurgeHaptics`)
- `tick()` (`TextHandleMove`): Tab bar switch, `SurgeSwitch` toggle, `SurgePillSegments` change, policy node selection, outbound mode change.
- `longPress()` (`LongPress`): Triggering single-node delay test or context gestures.
- Never fire haptics on passive scrolls or background updates.

---

## 4. Proxy & Policy Group Architecture

Every place that manages outbound proxies treats **Nodes (`proxies:`)** and **Policy Groups (`proxy-groups:`)** as first-class citizens:
- **代理 Tab (`ProxiesScreen`)**:
  - Policy group 2-column grid uses calm neutral `surfaceContainer` cards with lightweight semantic route indicators (indigo `代理`, green `直连`, red `拒绝` + health-colored latency) rather than full-bleed purple gradients → **tap card to expand in-place** on the same unified neutral surface (with speed test, sort-by-delay, node selection, and direct **"编辑"** entry to `ProxyGroupEditorScreen`).
  - Top actions / `+` sheet → **添加节点**, **添加策略组**, **导入分享链接**, **粘贴节点 YAML**.
- **配置 → 出站模式 → 代理 (`ProxyConfigScreen`)**:
  - Hero card provides both **`添加代理…`** and **`添加策略组…`**.
  - Tapping a node opens `NodeEditorScreen`; tapping a policy group opens `ProxyGroupEditorScreen` (with full lossless YAML editing & safe rename/delete propagation).
