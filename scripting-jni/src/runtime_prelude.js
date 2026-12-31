// Concord Surge Scripting Runtime Prelude (QuickJS-NG)
// Provides:
// - JSX runtime: __jsx, __Fragment, React
// - Declarative UI primitives for Scripting-style widgets
// - Virtual "scripting" module factory (__createScriptingModule)
// - Global fetch, console, setTimeout/clearTimeout
// - Egern / Surge compatibility globals ($httpClient, $persistentStore, $notification, $argument, $env, $widget, $done)

(function (global) {
  "use strict";

  const SCRIPT_EXIT_SENTINEL = "__CONCORD_SCRIPT_EXIT__";
  const MAX_LOGS = 500;

  const ctxMeta =
    typeof global.__concord_context === "object" && global.__concord_context !== null
      ? global.__concord_context
      : {};

  const state = {
    widgetTree: null,
    output: undefined,
    reloadPolicy: null,
    logs: [],
    exited: false,
    doneCalled: false,
    nextTimerId: 1,
    timers: [],
  };

  global.__concord_state = state;

  function formatArg(arg) {
    if (arg === undefined) return "undefined";
    if (arg === null) return "null";
    if (typeof arg === "string") return arg;
    if (typeof arg === "number" || typeof arg === "boolean" || typeof arg === "bigint") {
      return String(arg);
    }
    if (arg instanceof Error) {
      return arg.stack ? `${arg.name}: ${arg.message}\n${arg.stack}` : `${arg.name}: ${arg.message}`;
    }
    try {
      return JSON.stringify(arg);
    } catch (_e) {
      return String(arg);
    }
  }

  function pushLog(level, args) {
    if (state.logs.length >= MAX_LOGS) return;
    const parts = [];
    for (let i = 0; i < args.length; i++) {
      parts.push(formatArg(args[i]));
    }
    state.logs.push({
      level,
      message: parts.join(" "),
      timestampMs: Date.now(),
    });
  }

  global.console = {
    log: (...args) => pushLog("info", args),
    info: (...args) => pushLog("info", args),
    warn: (...args) => pushLog("warn", args),
    error: (...args) => pushLog("error", args),
    debug: (...args) => pushLog("debug", args),
  };

  // Host RPC wrapper
  function hostCall(action, payload) {
    const raw = global.__native_host_call(action, JSON.stringify(payload === undefined ? {} : payload));
    if (typeof raw !== "string" || raw.length === 0) {
      return { ok: false, error: `Empty host response for ${action}` };
    }
    try {
      return JSON.parse(raw);
    } catch (e) {
      return { ok: false, error: `Invalid host JSON for ${action}: ${e}` };
    }
  }

  // Cooperative timers (drained by Rust event loop with strict timeout enforcement)
  global.setTimeout = function setTimeout(fn, delay) {
    if (typeof fn !== "function") {
      throw new TypeError("setTimeout callback must be a function");
    }
    const id = state.nextTimerId++;
    const ms = Math.max(0, Number(delay) || 0);
    state.timers.push({
      id,
      fn,
      dueAt: Date.now() + ms,
      cancelled: false,
    });
    return id;
  };

  global.clearTimeout = function clearTimeout(id) {
    for (let i = 0; i < state.timers.length; i++) {
      if (state.timers[i].id === id) {
        state.timers[i].cancelled = true;
        break;
      }
    }
  };

  global.__concord_drain_timers = function __concord_drain_timers() {
    const now = Date.now();
    let fired = 0;
    let nextDue = -1;
    const remaining = [];
    const ready = [];
    for (let i = 0; i < state.timers.length; i++) {
      const t = state.timers[i];
      if (t.cancelled) continue;
      if (t.dueAt <= now) {
        ready.push(t);
      } else {
        remaining.push(t);
        if (nextDue < 0 || t.dueAt < nextDue) nextDue = t.dueAt;
      }
    }
    state.timers = remaining;
    for (let i = 0; i < ready.length; i++) {
      if (state.exited) break;
      fired++;
      try {
        ready[i].fn();
      } catch (err) {
        if (err && err.__concordExit === SCRIPT_EXIT_SENTINEL) {
          state.exited = true;
          break;
        }
        throw err;
      }
    }
    return JSON.stringify({ fired, nextDue, pending: state.timers.length });
  };

  // --- Declarative Widget Node Normalization & JSX Runtime ---

  const KNOWN_COMPONENTS = {
    VStack: "vstack",
    HStack: "hstack",
    ZStack: "zstack",
    Text: "text",
    Image: "image",
    Spacer: "spacer",
    Divider: "divider",
    ProgressView: "progress",
    Gauge: "gauge",
    Rectangle: "rectangle",
    RoundedRectangle: "roundedRectangle",
    Circle: "circle",
    Link: "link",
    Button: "button",
    Fragment: "fragment",
  };

  function flattenChildren(rawChildren, out) {
    if (rawChildren === null || rawChildren === undefined || typeof rawChildren === "boolean") {
      return;
    }
    if (Array.isArray(rawChildren)) {
      for (let i = 0; i < rawChildren.length; i++) {
        flattenChildren(rawChildren[i], out);
      }
      return;
    }
    if (typeof rawChildren === "object" && rawChildren.type === "fragment") {
      flattenChildren(rawChildren.children || [], out);
      return;
    }
    out.push(rawChildren);
  }

  function cleanProps(props) {
    if (!props || typeof props !== "object") return {};
    const result = {};
    const keys = Object.keys(props);
    for (let i = 0; i < keys.length; i++) {
      const k = keys[i];
      if (k === "children" || k === "key" || k === "ref") continue;
      const v = props[k];
      if (v === undefined || typeof v === "function") continue;
      result[k] = v;
    }
    return result;
  }

  function normalizeColor(val) {
    if (val === undefined || val === null) return undefined;
    if (typeof val === "string") return val;
    if (typeof val === "object") {
      if (typeof val.light === "string" || typeof val.dark === "string") {
        return { light: val.light || null, dark: val.dark || null };
      }
      if (typeof val.color === "string") return val.color;
      if (typeof val.style === "string") return val.style;
    }
    return undefined;
  }

  function normalizePadding(val) {
    if (val === undefined || val === null || val === false) return undefined;
    if (val === true) return { top: 12, bottom: 12, leading: 12, trailing: 12 };
    if (typeof val === "number") return { top: val, bottom: val, leading: val, trailing: val };
    if (typeof val === "object") {
      const h = typeof val.horizontal === "number" ? val.horizontal : undefined;
      const v = typeof val.vertical === "number" ? val.vertical : undefined;
      const all = typeof val.all === "number" ? val.all : undefined;
      return {
        top: val.top ?? v ?? all ?? 0,
        bottom: val.bottom ?? v ?? all ?? 0,
        leading: val.leading ?? val.left ?? h ?? all ?? 0,
        trailing: val.trailing ?? val.right ?? h ?? all ?? 0,
      };
    }
    return undefined;
  }

  function normalizeFont(val) {
    if (val === undefined || val === null) return undefined;
    if (typeof val === "number") return { size: val };
    if (typeof val === "string") return { style: val };
    if (typeof val === "object") {
      return {
        style: val.style || undefined,
        size: typeof val.size === "number" ? val.size : undefined,
        weight: val.weight || undefined,
        design: val.design || undefined,
      };
    }
    return undefined;
  }

  function normalizeFrame(val) {
    if (!val || typeof val !== "object") return undefined;
    const f = {};
    if (typeof val.width === "number") f.width = val.width;
    if (typeof val.height === "number") f.height = val.height;
    if (typeof val.minWidth === "number") f.minWidth = val.minWidth;
    if (typeof val.minHeight === "number") f.minHeight = val.minHeight;
    if (val.maxWidth === Infinity || val.maxWidth === "infinity") f.maxWidthInfinity = true;
    else if (typeof val.maxWidth === "number") f.maxWidth = val.maxWidth;
    if (val.maxHeight === Infinity || val.maxHeight === "infinity") f.maxHeightInfinity = true;
    else if (typeof val.maxHeight === "number") f.maxHeight = val.maxHeight;
    if (typeof val.alignment === "string") f.alignment = val.alignment;
    return f;
  }

  function buildNode(type, rawProps, flatChildren) {
    const p = cleanProps(rawProps);
    const node = { type };

    // Common layout & style props
    const padding = normalizePadding(p.padding);
    if (padding) node.padding = padding;
    const frame = normalizeFrame(p.frame);
    if (frame) node.frame = frame;
    if (typeof p.spacing === "number") node.spacing = p.spacing;
    if (typeof p.alignment === "string") node.alignment = p.alignment;

    const fg = normalizeColor(p.foregroundStyle ?? p.foregroundColor ?? p.fill ?? p.tint ?? p.color);
    if (fg !== undefined) node.foregroundColor = fg;

    const bg = normalizeColor(p.background ?? p.backgroundColor);
    if (bg !== undefined) node.backgroundColor = bg;

    const widgetBg = normalizeColor(p.widgetBackground);
    if (widgetBg !== undefined) node.widgetBackground = widgetBg;

    if (typeof p.cornerRadius === "number") node.cornerRadius = p.cornerRadius;
    if (typeof p.opacity === "number") node.opacity = p.opacity;
    if (typeof p.clipShape === "string") node.clipShape = p.clipShape;
    else if (p.clipShape && typeof p.clipShape === "object" && typeof p.clipShape.type === "string") {
      node.clipShape = p.clipShape.type;
    }
    if (typeof p.widgetURL === "string") node.widgetUrl = p.widgetURL;
    if (typeof p.widgetUrl === "string") node.widgetUrl = p.widgetUrl;

    // Text props
    const font = normalizeFont(p.font);
    if (font) node.font = font;
    if (typeof p.fontWeight === "string") node.fontWeight = p.fontWeight;
    if (typeof p.lineLimit === "number") node.lineLimit = p.lineLimit;
    if (typeof p.multilineTextAlignment === "string") {
      node.multilineTextAlignment = p.multilineTextAlignment;
    }

    // Node-specific fields
    if (type === "text") {
      if (typeof p.text === "string") {
        node.text = p.text;
      } else {
        const textParts = [];
        for (let i = 0; i < flatChildren.length; i++) {
          const c = flatChildren[i];
          if (typeof c === "string" || typeof c === "number") {
            textParts.push(String(c));
          } else if (c && typeof c === "object" && c.type === "text" && typeof c.text === "string") {
            textParts.push(c.text);
          }
        }
        node.text = textParts.join("");
      }
      return node;
    }

    if (type === "image") {
      if (typeof p.systemName === "string") node.systemName = p.systemName;
      const url = p.imageUrl ?? p.url ?? p.src;
      if (typeof url === "string") node.imageUrl = url;
      if (typeof p.resizable === "boolean") node.resizable = p.resizable;
      if (typeof p.contentMode === "string") node.contentMode = p.contentMode;
      else if (p.aspectRatio && typeof p.aspectRatio === "object" && typeof p.aspectRatio.contentMode === "string") {
        node.contentMode = p.aspectRatio.contentMode;
      }
      return node;
    }

    if (type === "spacer") {
      if (typeof p.minLength === "number") node.minLength = p.minLength;
      return node;
    }

    if (type === "divider") {
      if (typeof p.thickness === "number") node.thickness = p.thickness;
      return node;
    }

    if (type === "progress" || type === "gauge") {
      if (typeof p.value === "number") node.value = p.value;
      if (typeof p.total === "number") node.total = p.total;
      if (typeof p.min === "number") node.min = p.min;
      if (typeof p.max === "number") node.max = p.max;
      if (typeof p.title === "string") node.title = p.title;
      else if (typeof p.label === "string") node.title = p.label;
      if (typeof p.currentValueLabel === "string") node.currentValueLabel = p.currentValueLabel;
      return node;
    }

    if (type === "link" || type === "button") {
      const dest = p.destination ?? p.url ?? p.widgetURL ?? p.widgetUrl;
      if (typeof dest === "string") node.url = dest;
      if (typeof p.title === "string") node.title = p.title;
      if (typeof p.action === "string") node.action = p.action;
      else if (typeof p.intent === "string") node.action = p.intent;
    }

    // Children for container nodes
    if (flatChildren.length > 0) {
      const childNodes = [];
      for (let i = 0; i < flatChildren.length; i++) {
        const c = flatChildren[i];
        if (typeof c === "string" || typeof c === "number") {
          childNodes.push({ type: "text", text: String(c) });
        } else if (c && typeof c === "object" && typeof c.type === "string") {
          childNodes.push(c);
        }
      }
      if (childNodes.length > 0) {
        node.children = childNodes;
      }
    }

    return node;
  }

  function makeComponent(type) {
    const fn = function Component(props) {
      const flat = [];
      if (props && props.children !== undefined) {
        flattenChildren(props.children, flat);
      }
      return buildNode(type, props, flat);
    };
    fn.__concordNodeType = type;
    return fn;
  }

  const Components = {};
  const compNames = Object.keys(KNOWN_COMPONENTS);
  for (let i = 0; i < compNames.length; i++) {
    const name = compNames[i];
    Components[name] = makeComponent(KNOWN_COMPONENTS[name]);
  }

  function __Fragment(props) {
    const flat = [];
    if (props && props.children !== undefined) {
      flattenChildren(props.children, flat);
    }
    return { type: "fragment", children: flat };
  }
  __Fragment.__concordNodeType = "fragment";

  function __jsx(tag, props, ...children) {
    const flat = [];
    if (children.length > 0) {
      flattenChildren(children, flat);
    } else if (props && props.children !== undefined) {
      flattenChildren(props.children, flat);
    }

    if (tag === __Fragment || tag === "Fragment" || tag === "fragment") {
      return { type: "fragment", children: flat };
    }
    if (typeof tag === "function") {
      if (tag.__concordNodeType) {
        return buildNode(tag.__concordNodeType, props, flat);
      }
      const mergedProps = Object.assign({}, props || {});
      if (flat.length === 1) mergedProps.children = flat[0];
      else if (flat.length > 1) mergedProps.children = flat;
      return tag(mergedProps);
    }
    if (typeof tag === "string") {
      const mapped = KNOWN_COMPONENTS[tag] || tag.toLowerCase();
      return buildNode(mapped, props, flat);
    }
    return buildNode("vstack", props, flat);
  }

  global.__jsx = __jsx;
  global.__Fragment = __Fragment;
  global.React = { createElement: __jsx, Fragment: __Fragment };

  // Normalize reload policy from Scripting or Egern
  function normalizeReloadPolicy(policyInput) {
    if (!policyInput) return null;
    if (typeof policyInput === "string") {
      return { policy: policyInput };
    }
    if (policyInput instanceof Date) {
      return { policy: "after", date: policyInput.toISOString() };
    }
    if (typeof policyInput === "number" && Number.isFinite(policyInput)) {
      const ms = policyInput > 1e11 ? policyInput : Date.now() + policyInput * 1000;
      return { policy: "after", date: new Date(ms).toISOString() };
    }
    if (typeof policyInput === "object") {
      const policy = policyInput.policy || "after";
      let date = undefined;
      if (policyInput.date instanceof Date) {
        date = policyInput.date.toISOString();
      } else if (typeof policyInput.date === "string") {
        date = policyInput.date;
      } else if (typeof policyInput.date === "number") {
        date = new Date(policyInput.date).toISOString();
      }
      return date ? { policy, date } : { policy };
    }
    return null;
  }

  // Convert Egern-style widget return object into a canonical WidgetNode tree
  function convertEgernResultToWidgetNode(val) {
    if (val === null || val === undefined) return null;
    if (typeof val === "string" || typeof val === "number") {
      return {
        type: "vstack",
        alignment: "leading",
        padding: { top: 14, bottom: 14, leading: 14, trailing: 14 },
        children: [{ type: "text", text: String(val), font: { style: "body" } }],
      };
    }
    if (typeof val !== "object") return null;

    // Already a declarative WidgetNode
    if (typeof val.type === "string" && Object.values(KNOWN_COMPONENTS).includes(val.type)) {
      return val;
    }

    // Egern / Surge widget object: { title, subtitle, content/body, icon, iconColor, backgroundColor, url, refreshAfter }
    const hasWidgetKeys =
      val.title !== undefined ||
      val.content !== undefined ||
      val.body !== undefined ||
      val.icon !== undefined;
    if (!hasWidgetKeys) return null;

    const headerChildren = [];
    if (typeof val.icon === "string" && val.icon.length > 0) {
      headerChildren.push({
        type: "image",
        systemName: val.icon,
        foregroundColor: normalizeColor(val.iconColor) || "systemTeal",
        frame: { width: 18, height: 18 },
      });
    }
    if (typeof val.title === "string" && val.title.length > 0) {
      headerChildren.push({
        type: "text",
        text: val.title,
        font: { style: "headline" },
        fontWeight: "semibold",
        lineLimit: 1,
      });
    }

    const bodyChildren = [];
    if (headerChildren.length > 0) {
      bodyChildren.push({
        type: "hstack",
        spacing: 8,
        alignment: "center",
        children: headerChildren,
      });
    }
    if (typeof val.subtitle === "string" && val.subtitle.length > 0) {
      bodyChildren.push({
        type: "text",
        text: val.subtitle,
        font: { style: "caption" },
        foregroundColor: "secondaryLabel",
        lineLimit: 1,
      });
    }
    const contentText = val.content !== undefined ? String(val.content) : val.body !== undefined ? String(val.body) : "";
    if (contentText.length > 0) {
      bodyChildren.push({
        type: "text",
        text: contentText,
        font: { style: "subheadline" },
        foregroundColor: "label",
        lineLimit: 6,
      });
    }

    const root = {
      type: "vstack",
      alignment: "leading",
      spacing: 6,
      padding: { top: 14, bottom: 14, leading: 14, trailing: 14 },
      children: bodyChildren,
    };
    const bg = normalizeColor(val.backgroundColor);
    if (bg) root.widgetBackground = bg;
    if (typeof val.url === "string") root.widgetUrl = val.url;
    return root;
  }

  // --- Fetch API ---

  function normalizeHeaders(headers) {
    const out = {};
    if (!headers || typeof headers !== "object") return out;
    const keys = Object.keys(headers);
    for (let i = 0; i < keys.length; i++) {
      out[String(keys[i])] = String(headers[keys[i]]);
    }
    return out;
  }

  function makeHeadersObj(map) {
    const lower = {};
    const keys = Object.keys(map || {});
    for (let i = 0; i < keys.length; i++) {
      lower[keys[i].toLowerCase()] = String(map[keys[i]]);
    }
    return {
      get(name) {
        const v = lower[String(name).toLowerCase()];
        return v === undefined ? null : v;
      },
      has(name) {
        return Object.prototype.hasOwnProperty.call(lower, String(name).toLowerCase());
      },
      entries() {
        return Object.entries(lower);
      },
      forEach(cb) {
        Object.keys(lower).forEach((k) => cb(lower[k], k));
      },
      toJSON() {
        return Object.assign({}, map || {});
      },
    };
  }

  async function fetch(input, init) {
    const url = typeof input === "string" ? input : input && input.url ? String(input.url) : "";
    if (!url) {
      throw new TypeError("fetch requires a non-empty URL");
    }
    const opts = init && typeof init === "object" ? init : {};
    const method = String(opts.method || "GET").toUpperCase();
    const headers = normalizeHeaders(opts.headers);
    let body = undefined;
    if (opts.body !== undefined && opts.body !== null) {
      body = typeof opts.body === "string" ? opts.body : JSON.stringify(opts.body);
    }
    const proxy = opts.proxy || opts.policy || "auto";
    const timeoutMs = typeof opts.timeout === "number" ? opts.timeout : undefined;

    const resp = hostCall("http.fetch", {
      url,
      method,
      headers,
      body,
      proxy,
      timeoutMs,
    });
    if (!resp.ok) {
      throw new Error(resp.error || "Network request failed");
    }
    const data = resp.data || {};
    const status = Number(data.status || 0);
    const bodyText = typeof data.body === "string" ? data.body : "";
    const respHeaders = data.headers || {};

    return {
      ok: status >= 200 && status < 300,
      status,
      statusText: data.statusText || "",
      url: data.url || url,
      headers: makeHeadersObj(respHeaders),
      async text() {
        return bodyText;
      },
      async json() {
        return JSON.parse(bodyText);
      },
      async arrayBuffer() {
        const bytes = new Uint8Array(bodyText.length);
        for (let i = 0; i < bodyText.length; i++) {
          bytes[i] = bodyText.charCodeAt(i) & 0xff;
        }
        return bytes.buffer;
      },
      clone() {
        return this;
      },
    };
  }

  global.fetch = fetch;

  // --- Scripting Standard APIs ---

  const Widget = {
    parameter: ctxMeta.parameter !== undefined && ctxMeta.parameter !== null ? String(ctxMeta.parameter) : "",
    family: ctxMeta.family || "systemMedium",
    displaySize: ctxMeta.displaySize || { width: 329, height: 155 },
    present(node, options) {
      let normalized = node;
      if (normalized && normalized.type === "fragment") {
        normalized = {
          type: "vstack",
          alignment: "leading",
          children: normalized.children || [],
        };
      }
      state.widgetTree = normalized || null;
      if (options && options.reloadPolicy) {
        state.reloadPolicy = normalizeReloadPolicy(options.reloadPolicy);
      } else if (options && options.policy) {
        state.reloadPolicy = normalizeReloadPolicy(options);
      }
    },
    reloadAll() {
      hostCall("widget.reloadAll", {});
    },
  };

  const Script = {
    id: ctxMeta.scriptId || "unnamed",
    name: ctxMeta.scriptName || "Script",
    directory: ctxMeta.scriptDirectory || "",
    supportsParameter: true,
    queryParameters: ctxMeta.queryParameters || {},
    exit(value) {
      if (value !== undefined) {
        state.output = value;
      }
      state.exited = true;
      const err = new Error(SCRIPT_EXIT_SENTINEL);
      err.__concordExit = SCRIPT_EXIT_SENTINEL;
      throw err;
    },
  };

  const Storage = {
    get(key) {
      const r = hostCall("storage.get", { key: String(key) });
      if (!r.ok || r.data === null || r.data === undefined) return null;
      if (typeof r.data === "string") {
        try {
          return JSON.parse(r.data);
        } catch (_e) {
          return r.data;
        }
      }
      return r.data;
    },
    set(key, value) {
      const serialized = typeof value === "string" ? value : JSON.stringify(value);
      const r = hostCall("storage.set", { key: String(key), value: serialized });
      return Boolean(r.ok);
    },
    remove(key) {
      const r = hostCall("storage.remove", { key: String(key) });
      return Boolean(r.ok);
    },
    contains(key) {
      const r = hostCall("storage.contains", { key: String(key) });
      return Boolean(r.ok && r.data === true);
    },
    keys() {
      const r = hostCall("storage.keys", {});
      return r.ok && Array.isArray(r.data) ? r.data : [];
    },
    clear() {
      const r = hostCall("storage.clear", {});
      return Boolean(r.ok);
    },
  };

  const FileManager = {
    scriptsDirectory: ctxMeta.scriptDirectory || "",
    appGroupDocumentsDirectory: ctxMeta.scriptDirectory || "",
    readAsString(path) {
      const r = hostCall("fs.read", { path: String(path) });
      if (!r.ok) throw new Error(r.error || `Failed to read file: ${path}`);
      return String(r.data || "");
    },
    writeAsString(path, content) {
      const r = hostCall("fs.write", { path: String(path), content: String(content) });
      if (!r.ok) throw new Error(r.error || `Failed to write file: ${path}`);
      return true;
    },
    exists(path) {
      const r = hostCall("fs.exists", { path: String(path) });
      return Boolean(r.ok && r.data === true);
    },
    readDirectory(path) {
      const r = hostCall("fs.list", { path: path ? String(path) : "" });
      if (!r.ok) throw new Error(r.error || `Failed to list directory: ${path}`);
      return Array.isArray(r.data) ? r.data : [];
    },
    remove(path) {
      const r = hostCall("fs.remove", { path: String(path) });
      if (!r.ok) throw new Error(r.error || `Failed to remove path: ${path}`);
      return true;
    },
    createDirectory(path) {
      const r = hostCall("fs.mkdir", { path: String(path) });
      if (!r.ok) throw new Error(r.error || `Failed to create directory: ${path}`);
      return true;
    },
  };

  const deviceInit = ctxMeta.device || {};
  const Device = {
    get isDarkMode() {
      return Boolean(deviceInit.isDarkMode);
    },
    get colorScheme() {
      return deviceInit.isDarkMode ? "dark" : "light";
    },
    get batteryLevel() {
      return typeof deviceInit.batteryLevel === "number" ? deviceInit.batteryLevel : -1;
    },
    get isCharging() {
      return Boolean(deviceInit.isCharging);
    },
    get networkType() {
      return deviceInit.networkType || "unknown";
    },
    get locale() {
      return deviceInit.locale || "en_US";
    },
    get systemVersion() {
      return deviceInit.systemVersion || "Android";
    },
    get model() {
      return deviceInit.model || "Android";
    },
    refresh() {
      const r = hostCall("device.info", {});
      if (r.ok && r.data && typeof r.data === "object") {
        Object.assign(deviceInit, r.data);
      }
      return Device;
    },
  };

  const Pasteboard = {
    getString() {
      const r = hostCall("pasteboard.get", {});
      return r.ok && typeof r.data === "string" ? r.data : null;
    },
    setString(text) {
      const r = hostCall("pasteboard.set", { text: String(text) });
      return Boolean(r.ok);
    },
  };

  const Notification = {
    schedule(options) {
      const opts = typeof options === "string" ? { body: options } : options || {};
      const r = hostCall("notification.schedule", {
        title: opts.title || Script.name,
        subtitle: opts.subtitle || "",
        body: opts.body || "",
        url: opts.url || "",
      });
      return Promise.resolve(Boolean(r.ok));
    },
  };

  const Safari = {
    openURL(url) {
      const r = hostCall("safari.openURL", { url: String(url) });
      return Promise.resolve(Boolean(r.ok));
    },
  };

  const Concord = {
    getStatus() {
      const r = hostCall("concord.status", {});
      if (r.ok && r.data && typeof r.data === "object") return r.data;
      return {
        isRunning: false,
        activeProfileName: "",
        outboundMode: "rule",
        uploadBytes: 0,
        downloadBytes: 0,
        uploadRateBps: 0,
        downloadRateBps: 0,
        policyGroups: [],
        httpProxyHost: null,
        httpProxyPort: 0,
      };
    },
    isRunning() {
      return Boolean(this.getStatus().isRunning);
    },
    activeProfile() {
      return this.getStatus().activeProfileName || "";
    },
    outboundMode() {
      return this.getStatus().outboundMode || "rule";
    },
    traffic() {
      const s = this.getStatus();
      return {
        uploadBytes: s.uploadBytes || 0,
        downloadBytes: s.downloadBytes || 0,
        totalBytes: (s.uploadBytes || 0) + (s.downloadBytes || 0),
        uploadRateBps: s.uploadRateBps || 0,
        downloadRateBps: s.downloadRateBps || 0,
      };
    },
    policyGroups() {
      const s = this.getStatus();
      return Array.isArray(s.policyGroups) ? s.policyGroups : [];
    },
    proxyEndpoint() {
      const s = this.getStatus();
      if (s.httpProxyHost && s.httpProxyPort > 0) {
        return `http://${s.httpProxyHost}:${s.httpProxyPort}`;
      }
      return null;
    },
  };

  // Graceful stubs for iOS-exclusive APIs so imported scripts degrade softly instead of crashing
  function createIosOnlyStub(apiName) {
    let warned = false;
    const warnOnce = (prop) => {
      if (!warned) {
        warned = true;
        pushLog("warn", [
          `[Concord Scripting] '${apiName}' is an iOS-only API and is unavailable on Android (accessed: ${String(prop)})`,
        ]);
      }
    };
    return new Proxy(
      {},
      {
        get(_target, prop) {
          if (prop === "isAvailable" || prop === "isSupported") return false;
          if (prop === Symbol.toStringTag) return apiName;
          warnOnce(prop);
          return function iosStubMethod() {
            return Promise.resolve(null);
          };
        },
      }
    );
  }

  const iosStubs = {
    LiveActivity: createIosOnlyStub("LiveActivity"),
    Health: createIosOnlyStub("Health"),
    HealthKit: createIosOnlyStub("HealthKit"),
    Photos: createIosOnlyStub("Photos"),
    Calendar: createIosOnlyStub("Calendar"),
    Reminders: createIosOnlyStub("Reminders"),
    Contacts: createIosOnlyStub("Contacts"),
    Speech: createIosOnlyStub("Speech"),
    HapticFeedback: createIosOnlyStub("HapticFeedback"),
    Location: createIosOnlyStub("Location"),
    Dialog: createIosOnlyStub("Dialog"),
    Navigation: createIosOnlyStub("Navigation"),
    CloudKit: createIosOnlyStub("CloudKit"),
  };

  global.__concord_scripting_module = Object.assign(
    {},
    Components,
    {
      Fragment: __Fragment,
      Widget,
      Script,
      fetch,
      Storage,
      FileManager,
      Device,
      Pasteboard,
      Notification,
      Safari,
      Concord,
    },
    iosStubs
  );

  // --- Egern / Surge Compatibility Layer ---

  function egernRequest(method, urlOrOpts, callback) {
    const opts =
      typeof urlOrOpts === "string"
        ? { url: urlOrOpts }
        : Object.assign({}, urlOrOpts || {});
    const reqInit = {
      method,
      headers: opts.headers || {},
      body: opts.body,
      proxy: opts.proxy || opts.policy || "auto",
      timeout: typeof opts.timeout === "number" ? opts.timeout * (opts.timeout < 100 ? 1000 : 1) : undefined,
    };

    const runPromise = fetch(opts.url, reqInit).then(
      async (res) => {
        const body = await res.text();
        const responseObj = {
          status: res.status,
          statusCode: res.status,
          headers: res.headers.toJSON(),
        };
        if (typeof callback === "function") {
          callback(null, responseObj, body);
        }
        return { response: responseObj, body };
      },
      (err) => {
        const msg = err && err.message ? err.message : String(err);
        if (typeof callback === "function") {
          callback(msg, null, "");
          return null;
        }
        throw err;
      }
    );

    return typeof callback === "function" ? undefined : runPromise;
  }

  global.$httpClient = {
    get: (opts, cb) => egernRequest("GET", opts, cb),
    post: (opts, cb) => egernRequest("POST", opts, cb),
    put: (opts, cb) => egernRequest("PUT", opts, cb),
    delete: (opts, cb) => egernRequest("DELETE", opts, cb),
    head: (opts, cb) => egernRequest("HEAD", opts, cb),
  };

  global.$persistentStore = {
    read(key) {
      const r = hostCall("storage.get", { key: String(key) });
      return r.ok && r.data !== null && r.data !== undefined ? String(r.data) : null;
    },
    write(value, key) {
      // Standard Surge/Egern signature: write(value, key)
      const r = hostCall("storage.set", {
        key: String(key),
        value: value === null || value === undefined ? "" : String(value),
      });
      return Boolean(r.ok);
    },
  };

  global.$notification = {
    post(title, subtitle, body, opts) {
      hostCall("notification.schedule", {
        title: title ? String(title) : Script.name,
        subtitle: subtitle ? String(subtitle) : "",
        body: body ? String(body) : "",
        url: opts && opts.url ? String(opts.url) : "",
      });
    },
  };

  global.$argument = Widget.parameter;
  global.$widget = {
    family: Widget.family,
    parameter: Widget.parameter,
  };
  global.$env = {
    platform: "android",
    app: "Concord Surge",
    isDarkMode: Device.isDarkMode,
    family: Widget.family,
    locale: Device.locale,
    systemVersion: Device.systemVersion,
  };

  global.$done = function $done(value) {
    state.doneCalled = true;
    state.exited = true;
    if (value !== undefined) {
      state.output = value;
      if (value && typeof value === "object" && value.refreshAfter !== undefined) {
        state.reloadPolicy = normalizeReloadPolicy(value.refreshAfter);
      }
      if (!state.widgetTree) {
        const widgetNode = convertEgernResultToWidgetNode(value);
        if (widgetNode) {
          state.widgetTree = widgetNode;
        }
      }
    }
  };
})(globalThis);
