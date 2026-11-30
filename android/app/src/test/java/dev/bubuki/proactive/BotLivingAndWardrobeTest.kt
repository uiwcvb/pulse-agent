package dev.bubuki.proactive

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotLivingAndWardrobeTest {
    @Test
    fun motionCatalogHasAll56UniqueLivingActions() {
        val all = BotActionId.entries
        assertEquals(56, all.size)
        val codes = all.map { it.code }.toSet()
        assertEquals(56, codes.size)
        assertEquals(1, codes.min())
        assertEquals(56, codes.max())
    }

    @Test
    fun wardrobeCatalogCoversAllFiveSlotsAndParsesCustomSvgJson() {
        val slots = BotWardrobeCatalog.presetItems.values.map { it.slot }.toSet()
        assertTrue(slots.containsAll(setOf("finish", "hat", "eyewear", "accessory", "aura")))

        val customJson = JSONObject()
            .put("id", "custom_fox_01")
            .put("name", "白狐耳发卡")
            .put("slot", "hat")
            .put("cost", 100)
            .put("is_custom", true)
            .put("day_milestone", 88)
            .put("anchor", "top_crown")
            .put("inertia_weight", 0.76)
            .put("idle_micro_anim", "ear_twitch")
            .put("react_on_tap", "twitch")
            .put(
                "layers",
                JSONArray().put(
                    JSONObject()
                        .put("path", "M22 26 L16 -4 L40 16 Z")
                        .put("fill", "#FFFFFF")
                        .put("stroke", "#334155")
                        .put("strokeWidth", 1.6)
                )
            )

        val parsed = WardrobeItemModel.fromJson(customJson)
        assertNotNull(parsed)
        assertEquals("custom_fox_01", parsed!!.id)
        assertEquals("ear_twitch", parsed.idleMicroAnim)
        assertEquals(1, parsed.layers.size)
        assertEquals(88, parsed.dayMilestone)

        val resolved = BotWardrobeCatalog.resolve("custom_fox_01", listOf(parsed))
        assertNotNull(resolved)
        assertEquals("白狐耳发卡", resolved!!.name)
    }
}
