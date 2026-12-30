package io.concordsurge.shared.model

import org.junit.Assert.assertEquals
import org.junit.Test

class MitmModuleHeaderParserTest {
    @Test
    fun parsesSurgeAndLoonDirectivesWithSpacesBomAndQuotes() {
        val raw = """
            |${'\uFEFF'}# Banner comment
            |# Another comment
            |#! name = 📺 YouTube 增强
            |#! desc = 移除广告\n支持画中画
            |#! author = "Maasea"
            |#! icon = "https://raw.githubusercontent.com/Koolson/Qure/master/IconSet/Color/YouTube.png"
            |#! icon-color = #FF0000
            |
            |[MITM]
            |hostname = %APPEND% *.googlevideo.com
            |#!name = ShouldBeIgnoredInBody
        """.trimMargin()

        val meta = MitmModuleHeaderParser.parse(raw)
        assertEquals("📺 YouTube 增强", meta.title)
        assertEquals("移除广告\n支持画中画", meta.description)
        assertEquals("Maasea", meta.author)
        assertEquals(
            "https://raw.githubusercontent.com/Koolson/Qure/master/IconSet/Color/YouTube.png",
            meta.iconUrl,
        )
        assertEquals("#FF0000", meta.iconColor)
    }

    @Test
    fun ignoresSfSymbolNamesForIconUrlAndResolvesRelativeImagePaths() {
        val sfModule = """
            #!name=Firewall
            #!icon=shield.lefthalf.filled
            #!icon-color=#34C759
            [Rule]
            DOMAIN,example.com,REJECT
        """.trimIndent()

        val sfMeta = MitmModuleHeaderParser.parse(sfModule, "https://example.com/mods/fw.sgmodule")
        assertEquals("Firewall", sfMeta.title)
        assertEquals("shield.lefthalf.filled", sfMeta.icon)
        assertEquals("", sfMeta.iconUrl)
        assertEquals("#34C759", sfMeta.iconColor)

        val relModule = """
            #!name=Relative Icon
            #!icon=../icons/logo.png
            [MITM]
            hostname = %APPEND% example.com
        """.trimIndent()

        val relMeta = MitmModuleHeaderParser.parse(relModule, "https://example.com/repo/modules/app.sgmodule")
        assertEquals("https://example.com/repo/icons/logo.png", relMeta.iconUrl)
    }

    @Test
    fun parsesStashYamlOverrideHeadersIncludingFoldedDescription() {
        val stashYaml = """
            ---
            name: "BiliBili: 去广告" # inline comment
            desc: >
              移除开屏、信息流广告
              与推广卡片
            author: 'DemoAuthor'
            icon: https://cdn.example.com/icons/bilibili.webp
            icon-color: "#FB7299"

            http:
              mitm:
                - "*.bilibili.com"
        """.trimIndent()

        val meta = MitmModuleHeaderParser.parse(stashYaml)
        assertEquals("BiliBili: 去广告", meta.title)
        assertEquals("移除开屏、信息流广告 与推广卡片", meta.description)
        assertEquals("DemoAuthor", meta.author)
        assertEquals("https://cdn.example.com/icons/bilibili.webp", meta.iconUrl)
        assertEquals("#FB7299", meta.iconColor)
    }

    @Test
    fun preservesDataImageUriIcon() {
        val dataUri = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8/5+hHgAHggJ/PchI7wAAAABJRU5ErkJggg=="
        val raw = "#!name=Inline Icon\n#!icon=$dataUri\n"
        val meta = MitmModuleHeaderParser.parse(raw)
        assertEquals("Inline Icon", meta.title)
        assertEquals(dataUri, meta.iconUrl)
    }

    @Test
    fun derivesDecodedFallbackNameFromUrlAndStripsKnownExtensions() {
        assertEquals(
            "微博去广告",
            MitmModuleHeaderParser.fallbackNameFromUrl("https://raw.githubusercontent.com/u/r/main/%E5%BE%AE%E5%8D%9A%E5%8E%BB%E5%B9%BF%E5%91%8A.sgmodule?token=1"),
        )
        assertEquals(
            "YouTube+Enhance",
            MitmModuleHeaderParser.fallbackNameFromUrl("https://example.com/YouTube+Enhance.LPX#top"),
        )
        assertEquals(
            "StashOverride",
            MitmModuleHeaderParser.fallbackNameFromUrl("https://example.com/StashOverride.stoverride"),
        )
        assertEquals(
            "Display Title",
            MitmModuleItem(name = "raw_file", title = "Display Title").displayTitle,
        )
        assertEquals(
            "raw_file",
            MitmModuleItem(name = "raw_file", title = "").displayTitle,
        )
    }
}
