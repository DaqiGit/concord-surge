# Concord Surge — Design System, Motion & Interaction Specification

> Single source of truth for Concord Surge's visual language, motion physics, interaction grammar, and Android UI architecture.
> Runtime tokens live in [ConcordTheme.kt](android/app/src/main/java/io/concordsurge/ui/theme/ConcordTheme.kt) and [SurgeDesignSystem.kt](android/app/src/main/java/io/concordsurge/ui/theme/SurgeDesignSystem.kt).

---

## 1. Visual Identity, Color Restraint & Surface Philosophy

Concord Surge brings **iOS 26 Surge 6's calm, precision-engineered network instrument aesthetic** to native Android (Jetpack Compose) while honoring Android platform guarantees (edge-to-edge insets, system Back gesture, 48 dp touch targets, dynamic font scale, 120 Hz smoothness).

> **First-Class Principle — Color Restraint (色彩克制)**:
> **默认无彩色，按需引入颜色。每一个彩色元素都必须能解释它传达了什么状态、数据或操作。仅用于装饰、区分功能类别或增加视觉丰富度的颜色一律移除。**

> **Where premium comes from (高级感来源)** — never from colour volume. In order: (1) tabular numerals with small gray units; (2) one top light source shared by cards and glass; (3) hierarchy by size and air (one hero per screen, compact neighbours); (4) colour that appears only for live data and anomalies, so an idle screen is achromatic.

### 1.1 Surface & Elevation Hierarchy (Never stack identical tones)
Dark neutrals share one cool hue (OKLCH H ≈ 286°, C ≈ 0.005) with even ΔL ≈ 0.065 steps.

| Layer | Dark (OLED) | Light (iOS Grouped) | Usage |
| :--- | :--- | :--- | :--- |
| **Canvas** (`background`) | `#000000` | `#F2F2F7` | Screen backdrop; no decorative wash |
| **Sheet** (`surfaceContainerLow` / `extraColors.sheetBackground`) | `#0C0C0F` | `#F2F2F7` | Modal sheet backdrop, one clear step below cards |
| **Card** (`surfaceContainer`) | `#19191C` + top-lit rim | `#FFFFFF` + top-lit rim | Primary grouped containers |
| **Inset** (`surfaceContainerHigh`) | `#28282C` | `#E5E5EA` | Controls on cards, inputs, entity icon containers, chips, code plates, menus |
| **Highlight / Track** (`surfaceContainerHighest`) | `#39393C` | `#D9D9DE` | Progress tracks, active pills |
| **Liquid Glass Chrome** (`glassTop` → `glassBottom`) | `#CC2D2D31` → `#D619191C`, hardware blur (`22dp`) | `#E8FFFFFF` → `#E0F4F4F8` | Floating tab bar, circular nav buttons **only** |

- **Glass vs. solid**: glass is reserved for chrome that floats above scrolling content (tab bar, round header buttons). Content is always solid. A "glass card" does not exist.
- **Restraint Rule**: five layers do **not** mean every element needs a box. Context headers, form section labels and footnotes sit directly on Canvas/Sheet.

### 1.2 One Light Source: Rims, Edges & Separators
| Token | Dark | Light | Rule |
| :--- | :--- | :--- | :--- |
| `cardBorderTop` → `cardBorderBottom` | `0x1AFFFFFF` → `0x08FFFFFF` | `0x08000000` → `0x14000000` | Every card (`surgeCardRim()`): hairline vertical gradient, bright top in dark / shadowed bottom in light |
| `glassEdgeTop` → `glassEdgeBottom` | `0x38FFFFFF` → `0x0FFFFFFF` | `#FFFFFF` → `0x24000000` | Glass hairline; never brighter than 22% white so chrome does not out-shine content |
| `cardBorder` | `0x14FFFFFF` | `0x0D000000` | Flat hairline for small things on a card (inputs, chips, entity containers) |
| `separator` | `0x24FFFFFF` | `0x293C3C43` | Row separators, physical-pixel-rounded `0.5dp`; chart axes |

### 1.3 Semantic Accent Palette (Strictly 5 hues, OKLCH-calibrated)
Dark accents sit at OKLCH L 0.68–0.80 / C 0.13–0.17 (≥ 5.8:1 on `#19191C`); light accents at L ≈ 0.52 (≥ 5:1 on white).

| Role | Token | Dark | Light | Meaning |
| :--- | :--- | :--- | :--- | :--- |
| **Blue (foreground)** | `colorScheme.primary` | `#4D9AF5` | `#1463CC` | Links, selection strokes/checks, download telemetry, active glyphs |
| **Blue (fill)** | `extraColors.primaryFill` | `#2A74DB` | `#1463CC` | Solid primary buttons / filled circles; **always white content (≥ 4.5:1)** |
| **Green** | `colorScheme.secondary` (= `switchOn`) | `#56C57E` | `#1F7C4B` | Running VPN/Core, `DIRECT`, switch ON, success |
| **Amber** | `colorScheme.tertiary` | `#EFB14E` | `#945F0E` | Warning, latency 150–400 ms, upload telemetry, unsaved |
| **Red** | `colorScheme.error` | `#F16860` | `#BE2F2E` | Failure, `REJECT`, latency > 400 ms / timeout, destructive |
| **Indigo** | `extraColors.indigo` | `#958AE4` | `#5D54AC` | Proxy chain, MITM / AAAA semantic tags |

- **Never use the foreground blue as a solid fill** (white on `#4D9AF5` is only 2.9:1). Never use dark-theme hexes in light mode: pages resolve colour through `MaterialTheme.colorScheme` / `MaterialTheme.extraColors` / theme-aware `SurgeTints`. Raw `Color(0x…)` literals and palette constants are forbidden outside `ui/theme/`.
- **Latency scale (single source)**: `< 150 ms` neutral `onSurfaceVariant` (healthy is the normal state, not an event) · `150–400 ms` amber · `> 400 ms`, timeout, failure red. Slow-but-working vs. dead is told by number vs. the words "超时 / 失败", never by a sixth hue.
- Neon/candy accents (`magenta`, `berry`, `coral`, pink-violet gradients, cross-hue gradients, rainbow category tags) are forbidden.

### 1.4 Hard Color Budget
| Scope | Hard Limit |
| :--- | :--- |
| Settings / Tools / More / Configure screens | `1` primary accent + at most `1` status accent at rest |
| Dashboard / Diagnostics / Policy Stats | At most `3` accents at rest (charts and real faults expand strictly for data meaning) |
| Single ordinary card | At most `1` accent |
| Categories (protocols, phases, feature groups) | **Zero colour**: neutral tags (`surfaceContainerHigh` + `onSurfaceVariant`) |
| Large colored backgrounds, gradients & card `glow` | **Forbidden**. Real alerts use small dots/tags/text and at most a `12%` static tinted fill |
| Content colour (emoji flags, module icons, app icons, avatars) | **Exempt** from the budget — it is user content, not UI colour |

### 1.5 Icons: Bare Glyphs vs. Entity Containers
- **Single-line rows, card headers and single-line sheet actions use bare glyphs**: `SurgeRowGlyph` — `22dp` in rows (text and separator start at **`54dp`** = 16 + 22 + 16), `20dp` in card headers (`SurgeCardHeader`), tint `onSurfaceVariant` unless the glyph itself carries state.
- **The 34dp / 10dp neutral container (`SurgeIconTile` / `SurgeRowBadgeIcon`) is reserved for entities** (profiles, providers, Tailscale devices, modules, avatars) and **two-line creation choices** in action sheets (`SheetRow` with a summary, e.g. 添加节点 / 添加策略组 / 导入分享链接 / 粘贴 YAML). Text and separators start at **`66dp`**. Container = `surfaceContainerHigh` + `onSurface 72%` glyph, no rainbow fills, no sheen, no bright rim.
- API: `SurgeListRow` / `SurgeGroupedRow(iconInContainer = true)` for entity rows; `SheetRow(useContainer = summary.isNotBlank())` by default. Same feature → same icon across screens.

### 1.6 Action Hierarchy
| Tier | Visual Form | Canonical Primitive | Usage |
| :--- | :--- | :--- | :--- |
| **Primary** | Solid `primaryFill` capsule, white label, no sheen/rim | `SurgePillButton(filled = true)`, `SurgeCircleButton(isPrimary = true)` | Add & apply, save, primary confirmation |
| **Tonal** | Neutral `surfaceContainerHigh` tile + optional subtle semantic dot/tint | `SurgeTonalAction` | Equal-weight quick routing actions inside cards |
| **Quiet** | Borderless, background-free tinted icon/label (≥48dp touch area) | `SurgeQuietAction` | Card header helpers (Copy, Probe DNS, Expand details) |
| **Destructive** | Red text on a dedicated full-width action row (confirmed when irreversible) | `SurgeFormActionRow` | Disconnect active socket, regenerate token, delete |
| **Selection** | Neutral inset container with clear highlight + checkmark/radio semantics | `SurgeChoiceChip` / `SurgeCheckRow` | Form dimensions, policy choices, endpoint selection |

### 1.7 Trailing Symbol & Control Grammar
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
  - `SurgeEndpointRow`: multi-line network endpoint rows (IPv4/IPv6/URL) with bare leading glyph, full-width non-truncating monospace value and independent copy hit-target; never stuff long addresses into `SurgeListRow.value`.

### 1.8 Hard Visual Standards (tokens in `ConcordTheme.kt` / `SurgeDesignSystem.kt`)
| Dimension | Scale | Rules |
| :--- | :--- | :--- |
| **Corner radii** (`SurgeRadius` / `ConcordShapes`) | `6` tag · `10` icon container · `14` inset/tile/input · `20` compact card/menu/sheet row · `26` card/hero · `28` sheet · `CircleShape` pill | **Concentric**: inner radius = outer radius − inset padding (26 − 12 = 14, 20 − 10 = 10). No other values. |
| **Type ramp** (`MaterialTheme.typography`) | `34` large title · `28` hero numeral (`headlineMedium`) · `22` title (`headlineSmall`/`titleLarge`) · `17` row title / body (`titleMedium`/`bodyLarge`) · `15` secondary (`titleSmall`/`bodyMedium`/`labelLarge`) · `13` caption (`bodySmall`/`labelMedium`) · `11` micro (`labelSmall`) | No fractional or off-ramp sizes (emoji glyph sizing excepted). |
| **Weight** | Bold = page titles + hero numerals only · SemiBold = card titles, key values · Regular/Medium = everything else | **Number + unit**: value in tabular numerals, unit one ramp step (or more) smaller in `onSurfaceVariant`, baseline-aligned (e.g. `12.4` 28sp SemiBold + `MB/s` 13sp Medium). All live figures use `tnum`. |
| **Opacity** (`SurgeAlpha`) | `1.0` · `0.72` secondary glyph · `0.48` disabled/recessive · `0.24` track/idle · `0.12` tint fill · `0.08` subtle fill | Glass and scrim recipes (≥ 0.85) are materials, not content alphas. Data encodings (time-decay ramps) are the only continuous exception. |
| **Strokes** (`SurgeStroke`) | `0.5dp` hairline (separators, rims, glass) · `1.5dp` data (chart lines, progress, accent outline) · `2dp` focus | Hairlines are physical-pixel-rounded (`surgeSeparatorThickness()`). |
| **Spacing** (`SurgeSpacing`) | `4 · 8 · 12 · 16 · 20 · 24` | `16dp` page margin & card padding. Inside a card `8/12`; between sections `24`. Inside < between, always. |
| **Row heights** | `44` compact · `52` standard single-line · `64` two-line / creation choice | Touch targets ≥ 48dp regardless of visual height. |

### 1.9 Data Visualization
- **Idle is achromatic**: zero-traffic bars, empty tracks and no-data states use `onSurface` at `0.12`–`0.24`. Colour appears only when there is data.
- **One scale per chart**: mirrored up/down series share one (square-root) scale and expose the peak with a hairline reference + tabular label. Never normalise series independently.
- **Semantic ≠ categorical**: semantic hues may encode series that *are* semantic (download blue / upload amber). Categories (phases, protocols) are never colour-coded; use a neutral luminance step and highlight only the bottleneck (timing waterfall: phases neutral `0.48`, bottleneck `onSurface`, turning amber ≥ 150 ms / red ≥ 400 ms).
- **Time has direction**: live traces fade from `0.35` (oldest) to `1.0` (now) and end in a hairline "now" cursor. Chart axes are solid `separator` hairlines, never dashed.
- **Legends, not painted labels**: series labels stay gray with a `6dp` colour key; the hue lives in the data marks only.
- Dashboard: exactly one hero card (Activity: full-bleed chart, 28sp rates); all other cards are compact.

### 1.10 Light / Dark Mapping Rules
1. Every colour is a theme token resolved at composition time (`MaterialTheme.colorScheme`, `MaterialTheme.extraColors`, `SurgeTints.*` getters). Pages never branch on `isDark` to pick hexes.
2. Dark accents: OKLCH L 0.68–0.80; light accents: L ≈ 0.52 with ≥ 4.5:1 on white. Tinted fills use `0.12` in both themes.
3. Light mode replaces "glow from above" with "shadow below": rims darken toward the bottom; glass edges stay white on top.
4. Neutrals carry the same cool hue in both themes; never introduce a private gray family in a screen.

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
  - Policy group 2-column grid uses calm neutral `surfaceContainer` compact cards (20dp, top-lit rim) with **at most one accent each**: `代理` is the normal state (gray text, no dot), only `直连` (green dot) and `拒绝` (red dot) are coloured; latency follows the single latency scale (healthy = neutral). Emoji and fallback glyphs share one 28dp slot → **tap card to expand in-place** on the same unified neutral surface (with speed test, sort-by-delay, node selection, and direct **"编辑"** entry to `ProxyGroupEditorScreen`).
  - Top actions / `+` sheet → **添加节点**, **添加策略组**, **导入分享链接**, **粘贴节点 YAML**.
- **配置 → 出站模式 → 代理 (`ProxyConfigScreen`)**:
  - Hero card provides both **`添加代理…`** and **`添加策略组…`**.
  - Tapping a node opens `NodeEditorScreen`; tapping a policy group opens `ProxyGroupEditorScreen` (with full lossless YAML editing & safe rename/delete propagation).
