package io.concordsurge.scripting.storage

import io.concordsurge.scripting.model.ScriptType

data class BuiltInScriptTemplate(
    val id: String,
    val name: String,
    val description: String,
    val type: ScriptType,
    val defaultParameter: String = "",
    val source: String,
)

/**
 * Three ready-to-use scripts automatically provisioned on first initialization.
 */
object BuiltInScripts {
    val all: List<BuiltInScriptTemplate> = listOf(
        BuiltInScriptTemplate(
            id = "concord-status",
            name = "Concord Status",
            description = "展示 Concord 代理状态、活跃配置、出站模式与累计流量",
            type = ScriptType.SCRIPTING_TSX,
            source = """
import { VStack, HStack, Text, Image, Spacer, Divider, Widget, Concord } from "scripting";

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${'$'}{bytes} B`;
  const units = ["KB", "MB", "GB", "TB"];
  let value = bytes / 1024;
  let idx = 0;
  while (value >= 1024 && idx < units.length - 1) {
    value /= 1024;
    idx++;
  }
  return `${'$'}{value.toFixed(value >= 100 ? 0 : 1)} ${'$'}{units[idx]}`;
}

const status = Concord.getStatus();
const traffic = Concord.traffic();
const modeMap: Record<string, string> = {
  rule: "规则分流",
  global: "全局代理",
  direct: "全部直连",
};
const modeText = modeMap[status.outboundMode] || status.outboundMode;
const profileName = status.activeProfileName || "未选择配置";
const isSmall = Widget.family === "systemSmall";

Widget.present(
  <VStack
    alignment="leading"
    spacing={8}
    padding={14}
    widgetBackground={{ light: "#FCFEFE", dark: "#16201F" }}
    widgetURL="concordsurge://home"
  >
    <HStack spacing={6} alignment="center">
      <Image
        systemName={status.isRunning ? "bolt.fill" : "pause.circle"}
        foregroundStyle={status.isRunning ? "systemTeal" : "secondaryLabel"}
        frame={{ width: 16, height: 16 }}
      />
      <Text font="headline" fontWeight="semibold" lineLimit={1}>
        {status.isRunning ? "Concord 运行中" : "Concord 未启动"}
      </Text>
      <Spacer />
      <Text
        font="caption"
        fontWeight="medium"
        foregroundStyle={status.isRunning ? "systemTeal" : "secondaryLabel"}
      >
        {modeText}
      </Text>
    </HStack>

    <Text font="subheadline" foregroundStyle="secondaryLabel" lineLimit={1}>
      配置：{profileName}
    </Text>

    <Divider />

    <HStack spacing={12} alignment="center">
      <VStack alignment="leading" spacing={2}>
        <Text font="caption" foregroundStyle="secondaryLabel">总流量</Text>
        <Text font="title3" fontWeight="semibold">{formatBytes(traffic.totalBytes)}</Text>
      </VStack>
      {!isSmall && (
        <>
          <Spacer />
          <VStack alignment="trailing" spacing={2}>
            <Text font="caption" foregroundStyle="secondaryLabel">
              ↓ {formatBytes(traffic.downloadBytes)}
            </Text>
            <Text font="caption" foregroundStyle="secondaryLabel">
              ↑ {formatBytes(traffic.uploadBytes)}
            </Text>
          </VStack>
        </>
      )}
    </HStack>
  </VStack>,
  { reloadPolicy: { policy: "after", date: new Date(Date.now() + 15 * 60 * 1000) } }
);
""".trimIndent(),
        ),
        BuiltInScriptTemplate(
            id = "subscription-card",
            name = "Subscription Card",
            description = "演示 Widget.parameter + fetch + ProgressView 的订阅余量与到期进度卡片",
            type = ScriptType.SCRIPTING_TSX,
            defaultParameter = "",
            source = """
import { VStack, HStack, Text, Image, Spacer, ProgressView, Widget, fetch } from "scripting";

interface SubInfo {
  title: string;
  usedGb: number;
  totalGb: number;
  expireText: string;
  isDemo: boolean;
}

function parseUserInfoHeader(header: string | null): { usedGb: number; totalGb: number; expireText: string } | null {
  if (!header) return null;
  const pairs: Record<string, number> = {};
  for (const part of header.split(";")) {
    const [k, v] = part.trim().split("=");
    if (k && v) pairs[k.trim().toLowerCase()] = Number(v.trim());
  }
  const total = pairs["total"] || 0;
  if (total <= 0) return null;
  const used = (pairs["upload"] || 0) + (pairs["download"] || 0);
  const gb = 1024 * 1024 * 1024;
  const expireSec = pairs["expire"] || 0;
  const expireText = expireSec > 0 ? new Date(expireSec * 1000).toISOString().slice(0, 10) : "长期有效";
  return {
    usedGb: Number((used / gb).toFixed(1)),
    totalGb: Number((total / gb).toFixed(1)),
    expireText,
  };
}

let info: SubInfo = {
  title: "示例订阅（未填参数）",
  usedGb: 186.4,
  totalGb: 500,
  expireText: "配置订阅 URL 参数即可拉取真实余量",
  isDemo: true,
};

const subUrl = (Widget.parameter || "").trim();
if (subUrl.startsWith("http://") || subUrl.startsWith("https://")) {
  try {
    const resp = await fetch(subUrl, { method: "HEAD", proxy: "auto" });
    const parsed = parseUserInfoHeader(resp.headers.get("subscription-userinfo"));
    if (parsed) {
      info = {
        title: "机场订阅余量",
        usedGb: parsed.usedGb,
        totalGb: parsed.totalGb,
        expireText: `到期：${'$'}{parsed.expireText}`,
        isDemo: false,
      };
    } else {
      info = {
        title: "订阅响应未含流量头",
        usedGb: 0,
        totalGb: 100,
        expireText: `HTTP ${'$'}{resp.status} · 缺少 subscription-userinfo`,
        isDemo: false,
      };
    }
  } catch (err) {
    info = {
      title: "订阅拉取失败",
      usedGb: 0,
      totalGb: 100,
      expireText: String(err),
      isDemo: false,
    };
  }
}

const ratio = info.totalGb > 0 ? Math.min(1, info.usedGb / info.totalGb) : 0;
const remainGb = Math.max(0, info.totalGb - info.usedGb).toFixed(1);
const tint = ratio > 0.85 ? "systemRed" : ratio > 0.65 ? "systemOrange" : "systemTeal";

Widget.present(
  <VStack
    alignment="leading"
    spacing={8}
    padding={14}
    widgetBackground={{ light: "#FCFEFE", dark: "#16201F" }}
  >
    <HStack spacing={6} alignment="center">
      <Image systemName="chart.pie" foregroundStyle={tint} frame={{ width: 16, height: 16 }} />
      <Text font="headline" fontWeight="semibold" lineLimit={1}>{info.title}</Text>
      <Spacer />
      <Text font="caption" foregroundStyle="secondaryLabel">
        {`${'$'}{Math.round(ratio * 100)}%`}
      </Text>
    </HStack>

    <ProgressView value={info.usedGb} total={info.totalGb} tint={tint} />

    <HStack alignment="center">
      <Text font="subheadline" fontWeight="semibold">
        剩余 {remainGb} GB
      </Text>
      <Spacer />
      <Text font="caption" foregroundStyle="secondaryLabel">
        {info.usedGb} / {info.totalGb} GB
      </Text>
    </HStack>

    <Text font="caption" foregroundStyle="secondaryLabel" lineLimit={1}>
      {info.expireText}
    </Text>
  </VStack>,
  { reloadPolicy: { policy: "after", date: new Date(Date.now() + 30 * 60 * 1000) } }
);
""".trimIndent(),
        ),
        BuiltInScriptTemplate(
            id = "egern-compat-demo",
            name = "Egern Compat Demo",
            description = "演示 Egern / Surge 兼容层：${'$'}httpClient + ${'$'}persistentStore + ${'$'}done",
            type = ScriptType.EGERN_JS,
            source = """
// Egern / Surge 风格兼容示例脚本
const runCount = Number(${'$'}persistentStore.read("egern_demo_count") || "0") + 1;
${'$'}persistentStore.write(String(runCount), "egern_demo_count");

const targetUrl = (${'$'}argument && ${'$'}argument.startsWith("http"))
  ? ${'$'}argument
  : "https://api.ipify.org?format=json";

${'$'}httpClient.get({ url: targetUrl, timeout: 4 }, function (error, response, body) {
  if (error) {
    ${'$'}done({
      title: "Egern 兼容小部件",
      subtitle: "第 " + runCount + " 次运行 · 离线回退",
      content: "网络请求未连通：" + error,
      icon: "network",
      iconColor: "systemOrange",
      refreshAfter: 1800
    });
    return;
  }

  let summary = body;
  try {
    const json = JSON.parse(body);
    summary = json.ip ? ("当前出口 IP：" + json.ip) : JSON.stringify(json);
  } catch (_e) {
    summary = String(body).slice(0, 120);
  }

  ${'$'}done({
    title: "Egern 兼容小部件",
    subtitle: "HTTP " + response.status + " · 第 " + runCount + " 次刷新",
    content: summary,
    icon: "globe",
    iconColor: "systemTeal",
    backgroundColor: "#003634",
    refreshAfter: 1800
  });
});
""".trimIndent(),
        ),
    )
}
