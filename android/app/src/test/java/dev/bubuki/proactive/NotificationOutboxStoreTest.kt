package dev.bubuki.proactive

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class NotificationOutboxStoreTest {

    @Test
    fun sourceNoiseFilter_blocksVpnSpeedFlood_butNeverDropsImChats() {
        NotificationOutboxStore.resetForTest(null)
        // Real NekoBox live speed flood that previously overflowed the 80-slot memory buffer
        assertTrue(
            NotificationOutboxStore.isHighNoiseSource(
                "moe.nb4a", "NekoBox", "proxy", "代理： 0 B/s↑ 802 B/s↓\n直连： 0 B/s↑ 0 B/s↓",
                true, false, false
            )
        )
        assertTrue(
            NotificationOutboxStore.isHighNoiseSource(
                "com.oplus.battery", "电池", "正在进行智能充电保护", "系统会学习你的充电习惯",
                false, false, false
            )
        )
        // Adversarial IM messages mentioning VPN / 代理 / 今日流量 must NEVER be dropped
        assertFalse(
            NotificationOutboxStore.isHighNoiseSource(
                "com.tencent.mm", "微信", "信工俱乐部", "杨镇银: 校园网连不上，别开VPN代理，明天一教211答辩",
                false, false, false
            )
        )
        assertFalse(
            NotificationOutboxStore.isHighNoiseSource(
                "com.tencent.mobileqq", "QQ", "星河社（星河大学）(5条新消息)", "今日流量用完了能连学校WiFi吗",
                false, false, false
            )
        )
    }

    @Test
    fun durableOutbox_survives120BurstAndProcessRestartWithZeroLossAndZeroDup() {
        val tmpDir = Files.createTempDirectory("notif-outbox-test").toFile()
        val storeFile = File(tmpDir, "notification_outbox_v1.json")
        try {
            NotificationOutboxStore.resetForTest(storeFile)
            val baseTs = 1765150000000L
            for (i in 1..120) {
                val item = JSONObject()
                    .put("sbn_key", "0|com.tencent.mm|100|$i")
                    .put("package", "com.tencent.mm")
                    .put("app", "微信")
                    .put("title", "群$i")
                    .put("text", "探针消息 TOKEN-$i")
                    .put("timestamp_ms", baseTs + i * 1000L)
                    .put("ongoing", false)
                    .put("active", true)
                val seq = NotificationOutboxStore.enqueue(null, item)
                assertEquals(i.toLong(), seq)
            }
            // Exact duplicate within 10s window must be suppressed
            val dupSeq = NotificationOutboxStore.enqueue(
                null,
                JSONObject()
                    .put("sbn_key", "0|com.tencent.mm|100|120")
                    .put("package", "com.tencent.mm")
                    .put("app", "微信")
                    .put("title", "群120")
                    .put("text", "探针消息 TOKEN-120")
                    .put("timestamp_ms", baseTs + 120 * 1000L + 500L)
                    .put("ongoing", false)
            )
            assertEquals(0L, dupSeq)
            NotificationOutboxStore.flushSyncForTest()
            assertTrue(storeFile.isFile)

            // Simulate process kill & cold restart from disk
            NotificationOutboxStore.resetForTest(storeFile)
            NotificationOutboxStore.ensureLoaded(null)
            assertEquals(120, NotificationOutboxStore.pendingCount(null))

            val deliveredTokens = linkedSetOf<String>()
            var rounds = 0
            while (NotificationOutboxStore.pendingCount(null) > 0 && rounds < 10) {
                rounds++
                val batch = NotificationOutboxStore.peekPendingBatch(null, 50)
                assertTrue(batch.isNotEmpty())
                var maxSeq = 0L
                for (it in batch) {
                    val txt = it.optString("text")
                    assertTrue("Duplicate delivery: $txt", deliveredTokens.add(txt))
                    val s = it.optLong("seq", 0L)
                    if (s > maxSeq) maxSeq = s
                }
                NotificationOutboxStore.ackUpTo(null, maxSeq)
            }
            assertEquals(3, rounds) // 50 + 50 + 20
            assertEquals(120, deliveredTokens.size)
            assertEquals(0, NotificationOutboxStore.pendingCount(null))
            val metrics = NotificationOutboxStore.getMetrics(null)
            assertEquals(120L, metrics.optLong("acked_seq"))
            assertEquals(120L, metrics.optLong("captured_total"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun aiDynamicFilters_syncedFromServer_persistedAndCanBlockOrUnblockAtSource() {
        val tmpDir = Files.createTempDirectory("notif-dynfilter-test").toFile()
        val storeFile = File(tmpDir, "notification_outbox_v1.json")
        try {
            NotificationOutboxStore.resetForTest(storeFile)
            // Before AI adds a custom rule, an unknown accelerator app is NOT blocked
            assertFalse(
                NotificationOutboxStore.isHighNoiseSource(
                    null, "com.example.newbooster", "新加速器", "加速中", "延迟 28ms",
                    false, false, false
                )
            )
            // Queue one item from it before rule arrives
            NotificationOutboxStore.enqueue(
                null,
                JSONObject()
                    .put("sbn_key", "k-booster-1")
                    .put("package", "com.example.newbooster")
                    .put("app", "新加速器")
                    .put("title", "加速中")
                    .put("text", "延迟 28ms")
                    .put("timestamp_ms", 1765150001000L)
            )
            assertEquals(1, NotificationOutboxStore.pendingCount(null))

            // AI adds custom rules via server -> synced over WS to Android
            val syncedRules = org.json.JSONArray()
                .put(
                    JSONObject()
                        .put("id", "filter-booster")
                        .put("package", "com.example.newbooster")
                        .put("app", "新加速器")
                        .put("keyword", "")
                        .put("enabled", true)
                )
                .put(
                    JSONObject()
                        .put("id", "filter-noisy-group")
                        .put("package", "com.tencent.mobileqq")
                        .put("keyword", "地球猫")
                        .put("enabled", true)
                )
            NotificationOutboxStore.updateDynamicFilters(null, syncedRules)
            NotificationOutboxStore.flushSyncForTest()

            // Existing pending item from newly blocked app is pruned immediately
            assertEquals(0, NotificationOutboxStore.pendingCount(null))
            assertTrue(
                NotificationOutboxStore.isHighNoiseSource(
                    null, "com.example.newbooster", "新加速器", "加速中", "延迟 25ms",
                    false, false, false
                )
            )
            // AI-authored custom rule can mute a specific noisy QQ group while keeping other QQ groups intact
            assertTrue(
                NotificationOutboxStore.isHighNoiseSource(
                    null, "com.tencent.mobileqq", "QQ", "地球猫猫教", "路人: 刷屏",
                    false, false, false
                )
            )
            assertFalse(
                NotificationOutboxStore.isHighNoiseSource(
                    null, "com.tencent.mobileqq", "QQ", "教务答辩群", "明天上午一教213答辩",
                    false, false, false
                )
            )

            // Survives process kill & reload from disk
            NotificationOutboxStore.resetForTest(storeFile)
            NotificationOutboxStore.ensureLoaded(null)
            assertTrue(
                NotificationOutboxStore.isHighNoiseSource(
                    null, "com.example.newbooster", "新加速器", "加速中", "延迟 22ms",
                    false, false, false
                )
            )

            // AI removes the rule -> source immediately unblocks it
            NotificationOutboxStore.updateDynamicFilters(null, org.json.JSONArray())
            assertFalse(
                NotificationOutboxStore.isHighNoiseSource(
                    null, "com.example.newbooster", "新加速器", "加速中", "延迟 22ms",
                    false, false, false
                )
            )
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
