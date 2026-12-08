package dev.bubuki.proactive;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * [Module] NotificationOutboxStore
 * [Responsibility]
 * Durable on-disk notification outbox with monotonic `seq` + `acked_seq` watermark so Android
 * notifications survive process kills, Doze disconnects, and burst floods.
 * Supports AI-managed dynamic filter rules synced in real time from the server (`notification_filters_sync`
 * & WS `connected` handshake) and persisted locally so AI can add/remove source-level blocking rules
 * at runtime without waiting for an APK update.
 */
public final class NotificationOutboxStore {
    private static final String FILE_NAME = "notification_outbox_v1.json";
    private static final int MAX_PENDING = 400;
    private static final int MAX_RECENT = 200;

    private static final Pattern VPN_PKG_RE = Pattern.compile(
        "clash|flclash|v2ray|nekobox|sing-?box|hiddify|shadowrocket|surfboard|wireguard|openvpn|tailscale|zerotier|proxifier|tun2socks|karing|matsuri|anxray|sager|mihomo|metacube",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern SPEED_TEXT_RE = Pattern.compile(
        "(?:\\d+(?:\\.\\d+)?\\s*(?:B|kB|KB|MB|GB|K|M)/s|\\b(?:↑|↓)\\s*\\d+|代理\\s*[:：].*(?:B/s|KB/s|kB/s|MB/s)|直连\\s*[:：].*(?:B/s|KB/s|kB/s|MB/s)|实时网速|已用流量|今日步数)",
        Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );
    private static final Pattern SYSTEM_NOISE_RE = Pattern.compile(
        "(?:正在后台运行|应用正在后台运行|手机工作区正在执行|正在进行智能充电保护|选择输入法|切换输入法|USB\\s*调试已连接|正在通过\\s*USB\\s*充电|点按即可了解详情或停止应用|正在运行的服务)",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern IM_PKG_RE = Pattern.compile(
        "^(?:com\\.tencent\\.mm|com\\.tencent\\.mobileqq|com\\.tencent\\.wework|com\\.alibaba\\.android\\.rimet|com\\.ss\\.android\\.lark|com\\.discord|org\\.telegram\\..*|com\\.whatsapp|com\\.android\\.mms|com\\.google\\.android\\.apps\\.messaging|com\\.google\\.android\\.gm|com\\.microsoft\\.office\\.outlook|com\\.netease\\.mobimail|com\\.xingin\\.xhs|com\\.ss\\.android\\.ugc\\.aweme)$",
        Pattern.CASE_INSENSITIVE
    );

    private static final Object LOCK = new Object();
    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pulse-notif-outbox");
        t.setDaemon(true);
        return t;
    });

    private static boolean loaded = false;
    private static boolean hasSyncedFilters = false;
    private static boolean persistQueued = false;
    private static File storeFile = null;
    private static long nextSeq = 1L;
    private static long ackedSeq = 0L;
    private static long capturedTotal = 0L;
    private static long droppedNoiseTotal = 0L;
    private static final List<JSONObject> pendingQueue = new ArrayList<>();
    private static final List<JSONObject> dynamicFilters = new ArrayList<>();
    private static final LinkedHashMap<String, JSONObject> recentCache = new LinkedHashMap<String, JSONObject>(256, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, JSONObject> eldest) {
            return size() > MAX_RECENT;
        }
    };

    private NotificationOutboxStore() {}

    public static boolean isImPackage(String pkg) {
        return pkg != null && IM_PKG_RE.matcher(pkg.trim()).matches();
    }

    private static boolean matchPatternOrContains(String expr, String haystack) {
        if (expr == null || expr.isEmpty()) return false;
        String hay = haystack != null ? haystack : "";
        try {
            return Pattern.compile(expr, Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(hay).find();
        } catch (Throwable ignored) {
            return hay.toLowerCase(Locale.ROOT).contains(expr.toLowerCase(Locale.ROOT));
        }
    }

    private static boolean matchesRule(JSONObject rule, String pkgLower, String appName, String combinedText, boolean protectedIm) {
        if (rule == null || !rule.optBoolean("enabled", true)) return false;
        String rid = rule.optString("id", "");
        if (protectedIm && ("builtin-vpn-proxy".equals(rid) || "builtin-speed-traffic".equals(rid))) {
            return false;
        }
        String rPkg = rule.optString("package", "").trim();
        String rApp = rule.optString("app", "").trim();
        String rKw = rule.optString("keyword", "").trim();

        boolean pkgMatched = !rPkg.isEmpty() && matchPatternOrContains(rPkg, pkgLower);
        boolean appMatched = !rApp.isEmpty() && matchPatternOrContains(rApp, appName);
        boolean kwMatched = !rKw.isEmpty() && matchPatternOrContains(rKw, combinedText);

        if ("builtin-vpn-proxy".equals(rid)) {
            return pkgMatched || appMatched || kwMatched;
        }
        if (rid.startsWith("builtin-")) {
            boolean scopeOk = (rPkg.isEmpty() && rApp.isEmpty()) || (pkgMatched || appMatched);
            boolean kwOk = rKw.isEmpty() || kwMatched;
            return scopeOk && kwOk;
        }
        // AI-authored custom rule (`filter-*`): all provided fields must match (supports targeting specific apps or chat groups)
        int checked = 0;
        if (!rPkg.isEmpty()) {
            checked++;
            if (!pkgMatched) return false;
        }
        if (!rApp.isEmpty()) {
            checked++;
            if (!appMatched) return false;
        }
        if (!rKw.isEmpty()) {
            checked++;
            if (!kwMatched) return false;
        }
        return checked > 0;
    }

    /**
     * Source-level noise filter honoring AI-managed dynamic rules synced from the server.
     * Falls back to safe built-in VPN/speed flood protection before first server sync.
     */
    public static boolean isHighNoiseSource(
        String pkg,
        String appName,
        String title,
        String text,
        boolean ongoing,
        boolean hasProgress,
        boolean isForegroundService
    ) {
        return isHighNoiseSource(null, pkg, appName, title, text, ongoing, hasProgress, isForegroundService);
    }

    public static boolean isHighNoiseSource(
        Context ctx,
        String pkg,
        String appName,
        String title,
        String text,
        boolean ongoing,
        boolean hasProgress,
        boolean isForegroundService
    ) {
        String p = pkg != null ? pkg.trim().toLowerCase(Locale.ROOT) : "";
        String a = appName != null ? appName.trim() : "";
        String combined = a + "\n" + (title != null ? title : "") + "\n" + (text != null ? text : "");
        if (p.isEmpty() || p.equals("android") || p.equals("com.android.systemui")) return true;
        if (ongoing && (hasProgress || isForegroundService)) return true;

        boolean protectedIm = isImPackage(p) && !ongoing;
        List<JSONObject> rulesSnapshot = null;
        boolean synced;
        synchronized (LOCK) {
            ensureLoadedLocked(ctx);
            synced = hasSyncedFilters;
            if (synced) {
                rulesSnapshot = new ArrayList<>(dynamicFilters);
            }
        }
        if (synced && rulesSnapshot != null) {
            for (JSONObject rule : rulesSnapshot) {
                if (matchesRule(rule, p, a, combined, protectedIm)) {
                    return true;
                }
            }
            return false;
        }
        // Pre-sync cold-start defaults before first server handshake
        if (VPN_PKG_RE.matcher(p).find()) return true;
        if (protectedIm) return false;
        if (SPEED_TEXT_RE.matcher(combined).find()) return true;
        if (SYSTEM_NOISE_RE.matcher(combined).find()) return true;
        return false;
    }

    /**
     * Replace local dynamic filter rules with the server's authoritative AI-managed rule list,
     * prune matching queued items immediately, and persist atomically to disk.
     */
    public static void updateDynamicFilters(Context ctx, JSONArray rules) {
        if (rules == null) return;
        synchronized (LOCK) {
            ensureLoadedLocked(ctx);
            dynamicFilters.clear();
            for (int i = 0; i < rules.length(); i++) {
                JSONObject r = rules.optJSONObject(i);
                if (r != null) {
                    try {
                        dynamicFilters.add(new JSONObject(r.toString()));
                    } catch (Throwable ignored) {}
                }
            }
            hasSyncedFilters = true;
            // Prune any queued-but-unpushed items that now match the updated rules
            Iterator<JSONObject> it = pendingQueue.iterator();
            while (it.hasNext()) {
                JSONObject q = it.next();
                String qp = q.optString("package", "").trim().toLowerCase(Locale.ROOT);
                String qa = q.optString("app", "").trim();
                String qCombined = qa + "\n" + q.optString("title", "") + "\n" + q.optString("text", "");
                boolean qProtectedIm = isImPackage(qp) && !q.optBoolean("ongoing", false);
                for (JSONObject rule : dynamicFilters) {
                    if (matchesRule(rule, qp, qa, qCombined, qProtectedIm)) {
                        it.remove();
                        droppedNoiseTotal++;
                        break;
                    }
                }
            }
            schedulePersistLocked();
        }
    }

    public static void recordNoiseDrop(Context ctx) {
        synchronized (LOCK) {
            ensureLoadedLocked(ctx);
            droppedNoiseTotal++;
        }
    }

    public static void ensureLoaded(Context ctx) {
        synchronized (LOCK) {
            ensureLoadedLocked(ctx);
        }
    }

    private static void ensureLoadedLocked(Context ctx) {
        if (loaded) return;
        if (ctx != null && storeFile == null) {
            storeFile = new File(ctx.getApplicationContext().getFilesDir(), FILE_NAME);
        }
        loaded = true;
        if (storeFile == null || !storeFile.isFile()) return;
        try (FileInputStream fis = new FileInputStream(storeFile)) {
            byte[] data = new byte[(int) Math.min(storeFile.length(), 4 * 1024 * 1024L)];
            int off = 0;
            while (off < data.length) {
                int r = fis.read(data, off, data.length - off);
                if (r <= 0) break;
                off += r;
            }
            JSONObject root = new JSONObject(new String(data, 0, off, StandardCharsets.UTF_8));
            nextSeq = Math.max(1L, root.optLong("next_seq", 1L));
            ackedSeq = Math.max(0L, root.optLong("acked_seq", 0L));
            capturedTotal = Math.max(0L, root.optLong("captured_total", 0L));
            droppedNoiseTotal = Math.max(0L, root.optLong("dropped_noise_total", 0L));
            hasSyncedFilters = root.optBoolean("has_synced_filters", false);
            JSONArray dyn = root.optJSONArray("dynamic_filters");
            if (dyn != null) {
                for (int i = 0; i < dyn.length(); i++) {
                    JSONObject o = dyn.optJSONObject(i);
                    if (o != null) dynamicFilters.add(o);
                }
            }
            JSONArray pend = root.optJSONArray("pending");
            if (pend != null) {
                for (int i = 0; i < pend.length(); i++) {
                    JSONObject o = pend.optJSONObject(i);
                    if (o != null && o.optLong("seq", 0L) > ackedSeq) {
                        pendingQueue.add(o);
                    }
                }
            }
            JSONArray rec = root.optJSONArray("recent");
            if (rec != null) {
                for (int i = 0; i < rec.length(); i++) {
                    JSONObject o = rec.optJSONObject(i);
                    if (o != null) {
                        recentCache.put(recentKeyFor(o), o);
                    }
                }
            }
        } catch (Throwable ignored) {
            pendingQueue.clear();
            recentCache.clear();
            dynamicFilters.clear();
            hasSyncedFilters = false;
        }
    }

    private static String recentKeyFor(JSONObject item) {
        boolean ongoing = item.optBoolean("ongoing", false);
        String sbnKey = item.optString("sbn_key", "");
        if (ongoing && !sbnKey.isEmpty()) {
            return "ongoing|" + sbnKey;
        }
        return item.optString("package", "") + "|" + item.optString("title", "") + "|" + item.optString("text", "");
    }

    public static long enqueue(Context ctx, JSONObject item) {
        if (item == null) return 0L;
        synchronized (LOCK) {
            ensureLoadedLocked(ctx);
            String rk = recentKeyFor(item);
            long postTime = item.optLong("timestamp_ms", System.currentTimeMillis());
            JSONObject existing = recentCache.get(rk);
            if (existing != null) {
                long prevTs = existing.optLong("timestamp_ms", 0L);
                if (item.optBoolean("ongoing", false)
                    && existing.optString("text", "").equals(item.optString("text", ""))
                    && existing.optString("title", "").equals(item.optString("title", ""))) {
                    try {
                        existing.put("active", item.optBoolean("active", true));
                        existing.put("sbn_key", item.optString("sbn_key", existing.optString("sbn_key", "")));
                    } catch (Throwable ignored) {}
                    return 0L;
                }
                if (!item.optBoolean("ongoing", false) && Math.abs(postTime - prevTs) < 10_000L) {
                    try {
                        existing.put("active", item.optBoolean("active", true));
                        existing.put("sbn_key", item.optString("sbn_key", existing.optString("sbn_key", "")));
                        existing.put("can_reply", item.optBoolean("can_reply", existing.optBoolean("can_reply", false)));
                    } catch (Throwable ignored) {}
                    return 0L;
                }
            }

            long seq = nextSeq++;
            capturedTotal++;
            JSONObject copy;
            try {
                copy = new JSONObject(item.toString());
                copy.put("seq", seq);
            } catch (Throwable t) {
                return 0L;
            }
            recentCache.remove(rk);
            recentCache.put(rk, copy);

            if (copy.optBoolean("ongoing", false)) {
                String sbnKey = copy.optString("sbn_key", "");
                if (!sbnKey.isEmpty()) {
                    Iterator<JSONObject> it = pendingQueue.iterator();
                    while (it.hasNext()) {
                        JSONObject q = it.next();
                        if (q.optBoolean("ongoing", false) && sbnKey.equals(q.optString("sbn_key", ""))) {
                            it.remove();
                        }
                    }
                }
            }
            pendingQueue.add(copy);
            while (pendingQueue.size() > MAX_PENDING) {
                pendingQueue.remove(0);
            }
            schedulePersistLocked();
            return seq;
        }
    }

    public static void markRemoved(Context ctx, String sbnKey) {
        if (sbnKey == null || sbnKey.isEmpty()) return;
        synchronized (LOCK) {
            ensureLoadedLocked(ctx);
            for (JSONObject item : recentCache.values()) {
                if (sbnKey.equals(item.optString("sbn_key", ""))) {
                    try {
                        item.put("active", false);
                        item.put("can_reply", false);
                    } catch (Throwable ignored) {}
                }
            }
        }
    }

    public static List<JSONObject> peekPendingBatch(Context ctx, int maxItems) {
        synchronized (LOCK) {
            ensureLoadedLocked(ctx);
            if (pendingQueue.isEmpty()) return Collections.emptyList();
            int cap = Math.max(1, Math.min(80, maxItems));
            List<JSONObject> out = new ArrayList<>(Math.min(cap, pendingQueue.size()));
            for (JSONObject o : pendingQueue) {
                if (o.optLong("seq", 0L) > ackedSeq) {
                    out.add(o);
                    if (out.size() >= cap) break;
                }
            }
            return out;
        }
    }

    public static int pendingCount(Context ctx) {
        synchronized (LOCK) {
            ensureLoadedLocked(ctx);
            return pendingQueue.size();
        }
    }

    public static void ackUpTo(Context ctx, long ackSeq) {
        if (ackSeq <= 0L) return;
        synchronized (LOCK) {
            ensureLoadedLocked(ctx);
            boolean changed = false;
            if (ackSeq > ackedSeq) {
                ackedSeq = ackSeq;
                changed = true;
            }
            Iterator<JSONObject> it = pendingQueue.iterator();
            while (it.hasNext()) {
                if (it.next().optLong("seq", 0L) <= ackedSeq) {
                    it.remove();
                    changed = true;
                }
            }
            if (changed) {
                schedulePersistLocked();
            }
        }
    }

    public static List<JSONObject> getRecentSnapshot(Context ctx) {
        synchronized (LOCK) {
            ensureLoadedLocked(ctx);
            return new ArrayList<>(recentCache.values());
        }
    }

    public static JSONObject getMetrics(Context ctx) {
        synchronized (LOCK) {
            ensureLoadedLocked(ctx);
            JSONObject m = new JSONObject();
            try {
                m.put("next_seq", nextSeq);
                m.put("acked_seq", ackedSeq);
                m.put("pending_outbox", pendingQueue.size());
                m.put("recent_cached", recentCache.size());
                m.put("captured_total", capturedTotal);
                m.put("dropped_noise_total", droppedNoiseTotal);
                m.put("dynamic_filters_synced", hasSyncedFilters);
                m.put("dynamic_filters_count", dynamicFilters.size());
            } catch (Throwable ignored) {}
            return m;
        }
    }

    static void resetForTest(File customFile) {
        try {
            IO_EXEC.submit(() -> {}).get();
        } catch (Throwable ignored) {}
        synchronized (LOCK) {
            storeFile = customFile;
            loaded = false;
            hasSyncedFilters = false;
            persistQueued = false;
            nextSeq = 1L;
            ackedSeq = 0L;
            capturedTotal = 0L;
            droppedNoiseTotal = 0L;
            pendingQueue.clear();
            dynamicFilters.clear();
            recentCache.clear();
        }
    }

    static void flushSyncForTest() {
        try {
            IO_EXEC.submit(NotificationOutboxStore::persistLatestNow).get();
        } catch (Throwable ignored) {
            persistLatestNow();
        }
    }

    private static void persistLatestNow() {
        final String payload;
        final File target;
        synchronized (LOCK) {
            persistQueued = false;
            target = storeFile;
            if (target == null) return;
            payload = buildSerializedLocked();
        }
        writeAtomic(target, payload);
    }

    private static String buildSerializedLocked() {
        JSONObject root = new JSONObject();
        try {
            root.put("next_seq", nextSeq);
            root.put("acked_seq", ackedSeq);
            root.put("captured_total", capturedTotal);
            root.put("dropped_noise_total", droppedNoiseTotal);
            root.put("has_synced_filters", hasSyncedFilters);
            JSONArray dyn = new JSONArray();
            for (JSONObject o : dynamicFilters) dyn.put(o);
            root.put("dynamic_filters", dyn);
            JSONArray pend = new JSONArray();
            for (JSONObject o : pendingQueue) pend.put(o);
            root.put("pending", pend);
            JSONArray rec = new JSONArray();
            for (JSONObject o : recentCache.values()) rec.put(o);
            root.put("recent", rec);
        } catch (Throwable ignored) {}
        return root.toString();
    }

    private static void schedulePersistLocked() {
        if (storeFile == null || persistQueued) return;
        persistQueued = true;
        try {
            IO_EXEC.submit(NotificationOutboxStore::persistLatestNow);
        } catch (Throwable ignored) {
            persistQueued = false;
        }
    }

    private static void writeAtomic(File target, String content) {
        try {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            File tmp = new File(target.getAbsolutePath() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(content.getBytes(StandardCharsets.UTF_8));
                fos.getFD().sync();
            }
            if (!tmp.renameTo(target)) {
                try (FileOutputStream fos = new FileOutputStream(target)) {
                    fos.write(content.getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
        } catch (Throwable ignored) {}
    }
}
