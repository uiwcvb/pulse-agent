package dev.bubuki.proactive

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * [Module] BotWardrobeSheet
 * [Responsibility]
 * Minimalist glassmorphic Bot Wardrobe sheet opened ONLY via long-press on the Home Stage avatar
 * (or from Bot Editor) — keeping the Home Stage 100% free of extra buttons or currency chrome.
 * Displays veteran seniority (`Day N · ✦ Balance · M Custom`), live animated try-on showcase,
 * and 5-slot preset + AI-crafted custom SVG outfits.
 */

internal data class WardrobeSheetSnapshot(
    val equipped: Map<String, String> = emptyMap(),
    val currency: WardrobeCurrencyInfo = WardrobeCurrencyInfo(),
    val presets: List<WardrobeItemModel> = BotWardrobeCatalog.presetItems.values.toList(),
    val customItems: List<WardrobeItemModel> = emptyList()
)

internal suspend fun NativePulseModel.fetchWardrobeSnapshot(botId: String): WardrobeSheetSnapshot? {
    val res = runCatching { request("GET", "/api/bot/wardrobe?bot_id=$botId") }.getOrNull() ?: return null
    if (!res.optBoolean("ok", true)) return null
    return parseWardrobeSnapshot(res)
}

internal suspend fun NativePulseModel.applyWardrobeWear(
    botId: String,
    itemId: String = "",
    slot: String = "",
    remove: Boolean = false
): JSONObject? {
    val body = JSONObject().put("bot_id", botId).put("remove", remove)
    if (itemId.isNotBlank()) body.put("item_id", itemId)
    if (slot.isNotBlank()) body.put("slot", slot)
    return runCatching { request("POST", "/api/bot/wardrobe/wear", body) }.getOrNull()
}

internal fun NativePulseModel.syncWardrobeLocal(
    botId: String,
    equipped: Map<String, String>,
    customItems: List<WardrobeItemModel>
) {
    val nextBots = ui.bots.map { b -> if (b.id == botId) b.copy(wardrobe = equipped) else b }
    ui = ui.copy(bots = nextBots, wardrobeCustomItems = customItems)
}

internal suspend fun NativePulseModel.triggerHomeStageReact(
    botId: String,
    gesture: String,
    detail: String = ""
): String {
    if (!ui.homeReactEnabled) return ""
    val src = SecureTransport.getNodeSource(activity)
    val body = JSONObject()
        .put("bot_id", botId)
        .put("gesture", gesture)
        .put("source", src)
    if (detail.isNotBlank()) body.put("detail", detail)
    val res = runCatching { request("POST", "/api/bot/home-react", body) }.getOrNull() ?: return ""
    return res.optString("reply_text", "").trim()
}

internal suspend fun NativePulseModel.triggerReindexVectorsNow(): JSONObject? {
    val res = runCatching { request("POST", "/api/memory/reindex-vectors", JSONObject()) }.getOrNull()
    val att = res?.optJSONObject("attention")
    if (att != null) {
        ui = ui.copy(
            memoryNeedsAttention = att.optBoolean("needs_attention", false),
            memoryUnvectorizedCount = att.optInt("unvectorized_count", 0),
            memoryAttentionReason = att.optString("reason", "")
        )
    } else if (res?.optBoolean("ok", false) == true) {
        ui = ui.copy(memoryNeedsAttention = false, memoryUnvectorizedCount = 0, memoryAttentionReason = "")
    }
    return res
}

internal fun parseWardrobeSnapshot(res: JSONObject): WardrobeSheetSnapshot {
    val eqObj = res.optJSONObject("equipped") ?: JSONObject()
    val eq = buildMap<String, String> {
        val it = eqObj.keys()
        while (it.hasNext()) {
            val k = it.next()
            val v = eqObj.optString(k, "").trim()
            if (v.isNotBlank()) put(k, v)
        }
    }
    val curObj = res.optJSONObject("currency") ?: JSONObject()
    val cur = WardrobeCurrencyInfo(
        symbol = curObj.optString("symbol", "✦").ifBlank { "✦" },
        balance = curObj.optInt("balance", 0),
        companionDays = curObj.optInt("companion_days", 1),
        customCraftCost = curObj.optInt("custom_craft_cost", 100),
        customCount = curObj.optInt("custom_count", 0)
    )
    val presets = WardrobeItemModel.parseList(res.optJSONArray("presets"))
        .ifEmpty { BotWardrobeCatalog.presetItems.values.toList() }
    val customs = WardrobeItemModel.parseList(res.optJSONArray("custom_items"))
    return WardrobeSheetSnapshot(equipped = eq, currency = cur, presets = presets, customItems = customs)
}

@Composable
internal fun BotWardrobeSheetOverlay(
    bot: PulseBot,
    model: NativePulseModel,
    onDismiss: () -> Unit
) {
    val c = LocalPulsePalette.current
    val s = model.ui
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val previewRig = remember(bot.id) { BotMotionRig(scope) }

    var snap by remember(bot.id) {
        mutableStateOf(WardrobeSheetSnapshot(equipped = bot.wardrobe, customItems = s.wardrobeCustomItems))
    }
    var activeSlot by remember { mutableStateOf("hat") }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }

    LaunchedEffect(bot.id) {
        model.fetchWardrobeSnapshot(bot.id)?.let { loaded ->
            snap = loaded
            model.syncWardrobeLocal(bot.id, loaded.equipped, loaded.customItems)
        }
    }

    val slots = remember {
        listOf("hat" to "头饰", "eyewear" to "面饰", "accessory" to "挂件", "finish" to "材质", "aura" to "氛围")
    }
    val slotItems = remember(snap, activeSlot) {
        val customs = snap.customItems.filter { it.slot == activeSlot }
        val presets = snap.presets.filter { it.slot == activeSlot }
        customs + presets
    }
    val previewBot = remember(bot, snap.equipped) { bot.copy(wardrobe = snap.equipped) }
    val previewState = remember(s, snap.customItems) { s.copy(wardrobeCustomItems = snap.customItems) }

    fun triggerOutfitShowcase(item: WardrobeItemModel?, removed: Boolean) {
        when {
            removed -> previewRig.perform(BotActionId.WARDROBE_REMOVE_SHAKE_OFF)
            item == null -> previewRig.perform(BotActionId.WARDROBE_HAT_SHAKE_TEST)
            item.isCustom -> previewRig.perform(BotActionId.WARDROBE_CUSTOM_CRAFT_SHOW)
            item.slot == "finish" -> previewRig.perform(BotActionId.WARDROBE_FINISH_SHEEN)
            item.id == "eye_sunglasses" -> previewRig.perform(BotActionId.WARDROBE_SUNGLASSES_COOL)
            item.id == "hat_crown" -> previewRig.perform(BotActionId.WARDROBE_CROWN_PROUD_HOP)
            item.id == "hat_headphones" -> previewRig.perform(BotActionId.WARDROBE_HEADPHONES_GROOVE)
            item.id == "acc_coffee" -> previewRig.perform(BotActionId.WARDROBE_COFFEE_SIP_SIGH)
            item.idleMicroAnim == "ear_twitch" -> previewRig.perform(BotActionId.WARDROBE_EARS_TWITCH)
            else -> previewRig.perform(BotActionId.WARDROBE_HAT_SHAKE_TEST)
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.48f))
            .iosPressScale(1f) { onDismiss() },
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.76f)
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .iosPressScale(1f) { /* consume backdrop tap */ },
            color = if (c.isDark) c.elevated else c.bg,
            tonalElevation = 0.dp
        ) {
            Column(Modifier.fillMaxSize().navigationBarsPadding()) {
                // Drag handle
                Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.width(38.dp).height(4.dp).clip(CircleShape).background(c.faint.copy(alpha = 0.55f)))
                }

                // Minimalist Header: Bot Name + Monospace Veteran Seniority (`Day N · ✦ Balance · M Custom`)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("${bot.name}的衣柜", color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Day ${snap.currency.companionDays}  ·  ${snap.currency.symbol} ${snap.currency.balance}  ·  ${snap.currency.customCount} 件定制",
                            color = c.muted,
                            fontSize = 12.sp,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(c.fill)
                            .iosPressScale(0.92f) { onDismiss() },
                        contentAlignment = Alignment.Center
                    ) { PulseIcon("close", c.muted, Modifier.size(16.dp)) }
                }

                // Live Try-On Showcase Stage
                Box(
                    Modifier.fillMaxWidth().height(176.dp),
                    contentAlignment = Alignment.Center
                ) {
                    PulseAvatar(
                        bot = previewBot,
                        state = previewState,
                        diameter = 136.dp,
                        showStatusDot = false,
                        ringColor = c.bg,
                        enableLiveBlink = true,
                        motionRig = previewRig
                    )
                }

                if (notice.isNotBlank()) {
                    Text(
                        notice,
                        color = c.accent,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp)
                    )
                }

                // Slot Tabs
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(slots) { (slotId, label) ->
                        val sel = activeSlot == slotId
                        val equippedInSlot = !snap.equipped[slotId].isNullOrBlank()
                        Row(
                            Modifier.clip(CircleShape)
                                .background(if (sel) c.accent else c.fill)
                                .iosPressScale(0.94f) { activeSlot = slotId; notice = "" }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                label,
                                color = if (sel) c.userInk else c.ink,
                                fontSize = 13.sp,
                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal
                            )
                            if (equippedInSlot && !sel) {
                                Box(Modifier.size(5.dp).clip(CircleShape).background(c.accent))
                            }
                        }
                    }
                }

                HorizontalDivider(color = c.line.copy(alpha = 0.5f), thickness = 0.5.dp)

                // Outfit Grid
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Unequip tile
                    item {
                        val isNone = snap.equipped[activeSlot].isNullOrBlank()
                        Column(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (isNone) c.accent.copy(alpha = 0.14f) else c.surface)
                                .border(if (isNone) 1.5.dp else 0.5.dp, if (isNone) c.accent else c.line, RoundedCornerShape(16.dp))
                                .iosPressScale(0.95f) {
                                    if (busy || isNone) return@iosPressScale
                                    busy = true
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    scope.launch {
                                        val res = model.applyWardrobeWear(bot.id, slot = activeSlot, remove = true)
                                        busy = false
                                        if (res?.optBoolean("ok", false) == true) {
                                            res.optJSONObject("snapshot")?.let { sObj ->
                                                val ns = parseWardrobeSnapshot(sObj)
                                                snap = ns
                                                model.syncWardrobeLocal(bot.id, ns.equipped, ns.customItems)
                                            }
                                            triggerOutfitShowcase(null, removed = true)
                                        }
                                    }
                                }
                                .padding(vertical = 14.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("不佩戴", color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("清爽默认", color = c.muted, fontSize = 10.5.sp)
                        }
                    }

                    items(slotItems, key = { it.id }) { item ->
                        val equipped = snap.equipped[activeSlot] == item.id
                        val needUnlock = !item.unlocked && item.cost > 0
                        Column(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (equipped) c.accent.copy(alpha = 0.16f) else c.surface)
                                .border(if (equipped) 1.5.dp else 0.5.dp, if (equipped) c.accent else c.line, RoundedCornerShape(16.dp))
                                .iosPressScale(0.95f) {
                                    if (busy) return@iosPressScale
                                    busy = true
                                    notice = ""
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    scope.launch {
                                        val res = model.applyWardrobeWear(bot.id, itemId = item.id, slot = activeSlot, remove = false)
                                        busy = false
                                        if (res?.optBoolean("ok", false) == true) {
                                            res.optJSONObject("snapshot")?.let { sObj ->
                                                val ns = parseWardrobeSnapshot(sObj)
                                                snap = ns
                                                model.syncWardrobeLocal(bot.id, ns.equipped, ns.customItems)
                                            }
                                            triggerOutfitShowcase(item, removed = false)
                                        } else {
                                            notice = res?.optString("message")?.ifBlank { res.optString("error") } ?: "换装失败"
                                        }
                                    }
                                }
                                .padding(vertical = 14.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                item.name,
                                color = c.ink,
                                fontSize = 12.5.sp,
                                fontWeight = if (equipped) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                            val tag = when {
                                equipped -> "已佩戴"
                                item.isCustom -> "Day ${item.dayMilestone} 定制"
                                needUnlock -> "${snap.currency.symbol} ${item.cost}"
                                else -> "已拥有"
                            }
                            Text(
                                tag,
                                color = if (equipped) c.accent else if (needUnlock) Color(0xFFF59E0B) else c.muted,
                                fontSize = 10.5.sp,
                                maxLines = 1,
                                style = TextStyle(fontFeatureSettings = "tnum")
                            )
                        }
                    }
                }

                // Subtle hint for AI custom SVG crafting (`✦ 100`)
                Text(
                    "在聊天中让 ${bot.name} 为自己设计定制小衣服（每件消耗 ${snap.currency.symbol} ${snap.currency.customCraftCost}）",
                    color = c.muted,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp)
                )
            }
        }
    }
}
