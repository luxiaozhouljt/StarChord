package com.starchord.app.core.text

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

class MojibakeRepairTest {

    @Test
    fun `repairs real GBK-in-ISO-8859-1 Chinese and mixed Japanese MP3 ID3 mojibake accurately`() {
        assertEquals("烟花易冷", MojibakeRepair.fixGbkMojibake("ÑÌ»¨Ò×Àä"))
        assertEquals("周杰伦", MojibakeRepair.fixGbkMojibake("ÖÜ½ÜÂ×"))
        assertEquals("跨时代", MojibakeRepair.fixGbkMojibake("¿çÊ±´ú"))
        assertEquals("周杰伦 - 烟花易冷 (Live)", MojibakeRepair.fixGbkMojibake("ÖÜ½ÜÂ× - ÑÌ»¨Ò×Àä (Live)"))
        // Real case from Navidrome catalog: 花泽香菜 - 恋爱サーキュレーション (GBK bytes in Latin-1)
        assertEquals("恋爱サーキュレーション", MojibakeRepair.fixGbkMojibake("Áµ°®¥µ©`¥\u00AD¥å¥ì©`¥·¥ç¥ó"))

        val gb18030 = Charset.forName("GB18030")
        val pureJapanese = "さよならメモリーズ"
        val pureJapaneseMojibake = String(pureJapanese.toByteArray(gb18030), StandardCharsets.ISO_8859_1)
        assertEquals(pureJapanese, MojibakeRepair.fixGbkMojibake(pureJapaneseMojibake))

        for (traditional in listOf("夢醒時分", "周杰倫", "愛你一萬年")) {
            val tradMojibake = String(traditional.toByteArray(gb18030), StandardCharsets.ISO_8859_1)
            assertEquals(traditional, MojibakeRepair.fixGbkMojibake(tradMojibake))
        }
    }

    @Test
    fun `repairs Big5, Shift-JIS, UTF-8-in-Latin1, UTF-8-as-GBK, and mixed Unicode+mojibake segments`() {
        val big5 = Charset.forName("Big5")
        for (sample in listOf("周杰倫", "夢醒時分", "愛你一萬年", "光輝歲月", "海闊天空", "我的名字")) {
            val m = String(sample.toByteArray(big5), StandardCharsets.ISO_8859_1)
            assertEquals("Big5 failed for $sample", sample, MojibakeRepair.fixGbkMojibake(m))
        }

        val sjis = Charset.forName("Shift_JIS")
        for (sample in listOf("残酷な天使のテーゼ", "君の名は", "紅蓮華", "恋愛サーキュレーション")) {
            val m = String(sample.toByteArray(sjis), StandardCharsets.ISO_8859_1)
            assertEquals("Shift-JIS failed for $sample", sample, MojibakeRepair.fixGbkMojibake(m))
        }

        for (sample in listOf("恋爱サーキュレーション", "周杰伦", "사랑해")) {
            val utf8m = String(sample.toByteArray(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1)
            assertEquals("UTF-8-in-Latin1 failed for $sample", sample, MojibakeRepair.fixGbkMojibake(utf8m))
        }

        // Double-encoded UTF-8 misread as GBK
        assertEquals("烟花易冷", MojibakeRepair.fixGbkMojibake("鐑熻姳鏄撳喎"))
        assertEquals("光辉岁月", MojibakeRepair.fixGbkMojibake("鍏夎緣宀佹湀"))
        assertEquals("测试 (Demo)", MojibakeRepair.fixGbkMojibake("娴嬭瘯 (Demo)"))

        // Mixed valid Unicode brackets / CJK + GBK mojibake segment
        assertEquals("【无损】烟花易冷", MojibakeRepair.fixGbkMojibake("【无损】ÑÌ»¨Ò×Àä"))
        assertEquals("周杰伦 - 烟花易冷", MojibakeRepair.fixGbkMojibake("周杰伦 - ÑÌ»¨Ò×Àä"))
    }

    @Test
    fun `preserves genuine UTF-8 East Asian, English, and European Latin diacritics untouched`() {
        val validStrings = listOf(
            "烟花易冷",
            "周杰伦",
            "薛之谦",
            "稻香",
            "灰色头像",
            "灰色轨迹",
            "花泽香菜",
            "恋爱サーキュレーション",
            "残酷な天使のテーゼ",
            "사랑해",
            "Midnight Echo",
            "Café del Mar",
            "Björk",
            "Édith Piaf",
            "Céline Dion",
            "Über alles",
            "Naïve",
            "Résumé",
            "Crée",
            "Été",
            "Aïe",
            "Dvořák",
            "Motörhead",
            "Señorita",
            "Amélie",
            "Chloë",
            "Noël"
        )
        for (sample in validStrings) {
            assertEquals("Must not alter: $sample", sample, MojibakeRepair.fixGbkMojibake(sample))
        }
    }
}
