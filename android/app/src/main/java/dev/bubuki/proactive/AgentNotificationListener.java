package dev.bubuki.proactive;

import android.app.Notification;
import android.app.Person;
import android.app.RemoteInput;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * [Module] AgentNotificationListener
 * [Responsibility]
 * Full-fidelity Android NotificationListenerService capturing single messages, MessagingStyle
 * group histories (`EXTRA_MESSAGES`), and InboxStyle multi-line summaries (`EXTRA_TEXT_LINES`),
 * filtering high-frequency ongoing VPN/speed noise at the source, persisting into durable
 * [NotificationOutboxStore] with monotonic `seq`, and triggering real-time WS batch flush +
 * automatic `requestRebind` recovery on unexpected disconnect.
 */
public class AgentNotificationListener extends NotificationListenerService {
    private static final int MAX_REPLY_CACHE = 120;
    private static volatile AgentNotificationListener instance = null;
    private static volatile long lastRebindRequestUptime = 0L;
    private static final Map<String, String> appNameCache = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, Notification.Action> replyActionCache = Collections.synchronizedMap(
        new LinkedHashMap<String, Notification.Action>(MAX_REPLY_CACHE + 16, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Notification.Action> eldest) {
                return size() > MAX_REPLY_CACHE;
            }
        }
    );

    public static boolean isConnected() {
        return instance != null;
    }

    @Override
    public void onListenerConnected() {
        instance = this;
        NotificationOutboxStore.ensureLoaded(getApplicationContext());
        boolean enqueuedAny = false;
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active != null) {
                for (StatusBarNotification sbn : active) {
                    if (recordPassive(sbn, true) != null) {
                        enqueuedAny = true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        if (enqueuedAny || NotificationOutboxStore.pendingCount(getApplicationContext()) > 0) {
            AgentForegroundService.scheduleNotificationOutboxFlush(getApplicationContext());
        }
        sendBroadcast(new Intent(getPackageName() + ".UPDATE").setPackage(getPackageName()));
    }

    @Override
    public void onListenerDisconnected() {
        if (instance == this) {
            instance = null;
        }
        try {
            long now = SystemClock.uptimeMillis();
            if (Build.VERSION.SDK_INT >= 24 && (lastRebindRequestUptime == 0L || now - lastRebindRequestUptime >= 15_000L)) {
                lastRebindRequestUptime = now;
                requestRebind(new ComponentName(getApplicationContext(), AgentNotificationListener.class));
            }
        } catch (Throwable ignored) {}
        super.onListenerDisconnected();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        JSONObject item = recordPassive(sbn, true);
        if (sbn != null && getPackageName().equals(sbn.getPackageName())) {
            sendBroadcast(new Intent(getPackageName() + ".UPDATE").setPackage(getPackageName()));
            return;
        }
        if (item != null) {
            AgentForegroundService.scheduleNotificationOutboxFlush(getApplicationContext());
            if (NightWatchController.isActive()) {
                NightWatchController.onIncomingNotification(getApplicationContext(), item);
            }
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null) return;
        String sbnKey = sbn.getKey() != null ? sbn.getKey() : (sbn.getPackageName() + ":" + sbn.getId());
        replyActionCache.remove(sbnKey);
        NotificationOutboxStore.markRemoved(getApplicationContext(), sbnKey);
    }

    private static Notification.Action findReplyAction(Notification notif) {
        if (notif == null || notif.actions == null) return null;
        for (Notification.Action act : notif.actions) {
            if (act == null || act.actionIntent == null) continue;
            RemoteInput[] ris = act.getRemoteInputs();
            if (ris != null && ris.length > 0) {
                for (RemoteInput ri : ris) {
                    if (ri != null && ri.getAllowFreeFormInput()) return act;
                }
                return act;
            }
        }
        return null;
    }

    private static JSONArray extractMessagingStyleMessages(Bundle extras) {
        JSONArray arr = new JSONArray();
        if (extras == null) return arr;
        try {
            Parcelable[] rawMsgs = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (rawMsgs == null || rawMsgs.length == 0) return arr;
            int start = Math.max(0, rawMsgs.length - 12);
            for (int i = start; i < rawMsgs.length; i++) {
                if (!(rawMsgs[i] instanceof Bundle)) continue;
                Bundle b = (Bundle) rawMsgs[i];
                CharSequence txtCs = b.getCharSequence("text");
                String txt = txtCs != null ? txtCs.toString().trim() : "";
                if (txt.isEmpty()) continue;
                String sender = "";
                if (Build.VERSION.SDK_INT >= 28) {
                    try {
                        Parcelable p = b.getParcelable("sender_person");
                        if (p instanceof Person) {
                            CharSequence nameCs = ((Person) p).getName();
                            if (nameCs != null) sender = nameCs.toString().trim();
                        }
                    } catch (Throwable ignored) {}
                }
                if (sender.isEmpty()) {
                    CharSequence sCs = b.getCharSequence("sender");
                    if (sCs != null) sender = sCs.toString().trim();
                }
                long msgTs = b.getLong("time", 0L);
                JSONObject mObj = new JSONObject();
                if (!sender.isEmpty()) mObj.put("sender", sender);
                mObj.put("text", txt.length() > 400 ? txt.substring(0, 400) : txt);
                if (msgTs > 0L) mObj.put("timestamp_ms", msgTs);
                arr.put(mObj);
            }
        } catch (Throwable ignored) {}
        return arr;
    }

    private static JSONArray extractInboxLines(Bundle extras) {
        JSONArray arr = new JSONArray();
        if (extras == null) return arr;
        try {
            CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines == null || lines.length == 0) return arr;
            int start = Math.max(0, lines.length - 12);
            for (int i = start; i < lines.length; i++) {
                if (lines[i] == null) continue;
                String line = lines[i].toString().trim();
                if (!line.isEmpty()) {
                    arr.put(line.length() > 300 ? line.substring(0, 300) : line);
                }
            }
        } catch (Throwable ignored) {}
        return arr;
    }

    private JSONObject recordPassive(StatusBarNotification sbn, boolean isActive) {
        if (sbn == null) return null;
        try {
            String pkg = sbn.getPackageName();
            if (pkg == null || pkg.equals(getPackageName())) {
                return null;
            }
            Notification notif = sbn.getNotification();
            if (notif == null) return null;
            Bundle extras = notif.extras;
            if (extras == null) return null;

            boolean isOngoing = sbn.isOngoing();
            boolean hasProgress = extras.containsKey(Notification.EXTRA_PROGRESS) && extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0;
            boolean isFgSvc = (notif.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0;
            boolean isGroupSummary = (notif.flags & Notification.FLAG_GROUP_SUMMARY) != 0;

            CharSequence convTitleCs = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
            CharSequence titleCs = extras.getCharSequence(Notification.EXTRA_TITLE);
            CharSequence bigTitleCs = extras.getCharSequence(Notification.EXTRA_TITLE_BIG);
            CharSequence textCs = extras.getCharSequence(Notification.EXTRA_TEXT);
            CharSequence bigTextCs = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
            CharSequence subTextCs = extras.getCharSequence(Notification.EXTRA_SUB_TEXT);

            String convTitle = convTitleCs != null ? convTitleCs.toString().trim() : "";
            String title = !convTitle.isEmpty()
                ? convTitle
                : (titleCs != null && titleCs.length() > 0
                    ? titleCs.toString().trim()
                    : (bigTitleCs != null ? bigTitleCs.toString().trim() : ""));
            String text = bigTextCs != null && bigTextCs.length() > 0
                ? bigTextCs.toString().trim()
                : (textCs != null ? textCs.toString().trim() : "");
            String subText = subTextCs != null ? subTextCs.toString().trim() : "";

            JSONArray richMsgs = extractMessagingStyleMessages(extras);
            JSONArray inboxLines = extractInboxLines(extras);

            if (text.isEmpty() && richMsgs.length() > 0) {
                JSONObject last = richMsgs.optJSONObject(richMsgs.length() - 1);
                if (last != null) {
                    String s = last.optString("sender", "");
                    String t = last.optString("text", "");
                    text = s.isEmpty() ? t : (s + ": " + t);
                }
            } else if (text.isEmpty() && inboxLines.length() > 0) {
                text = inboxLines.optString(inboxLines.length() - 1, "");
            }

            if (title.isEmpty() && text.isEmpty() && richMsgs.length() == 0 && inboxLines.length() == 0) {
                return null;
            }
            // Drop empty container group-summary shells that carry no messages or lines
            if (isGroupSummary && richMsgs.length() == 0 && inboxLines.length() == 0 && text.isEmpty()) {
                return null;
            }

            String appName = resolveAppName(this, pkg);
            if (NotificationOutboxStore.isHighNoiseSource(getApplicationContext(), pkg, appName, title, text, isOngoing, hasProgress, isFgSvc)) {
                NotificationOutboxStore.recordNoiseDrop(getApplicationContext());
                return null;
            }

            String sbnKey = sbn.getKey() != null ? sbn.getKey() : (pkg + ":" + sbn.getId());
            Notification.Action replyAct = isActive ? findReplyAction(notif) : null;
            boolean canReply = replyAct != null;
            if (canReply) {
                replyActionCache.put(sbnKey, replyAct);
            }

            long postTime = sbn.getPostTime() > 0 ? sbn.getPostTime() : System.currentTimeMillis();
            String timeStr = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(new Date(postTime));

            JSONObject item = new JSONObject();
            item.put("sbn_key", sbnKey);
            item.put("package", pkg);
            item.put("app", appName);
            item.put("title", title);
            if (!convTitle.isEmpty()) item.put("conversation_title", convTitle);
            item.put("text", text.length() > 800 ? text.substring(0, 800) : text);
            if (!subText.isEmpty()) item.put("sub_text", subText);
            if (richMsgs.length() > 0) item.put("messages", richMsgs);
            if (inboxLines.length() > 0) item.put("lines", inboxLines);
            item.put("group_summary", isGroupSummary);
            if (sbn.getGroupKey() != null) item.put("group_key", sbn.getGroupKey());
            item.put("time", timeStr);
            item.put("timestamp_ms", postTime);
            item.put("ongoing", isOngoing);
            item.put("active", isActive);
            item.put("can_reply", canReply);

            long seq = NotificationOutboxStore.enqueue(getApplicationContext(), item);
            if (seq <= 0L) {
                return null;
            }
            item.put("seq", seq);
            return item;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static JSONObject replyToNotification(Context ctx, String sbnKey, String replyText) {
        JSONObject out = new JSONObject();
        try {
            out.put("op", "reply_notification");
            if (sbnKey == null || sbnKey.trim().isEmpty() || replyText == null || replyText.trim().isEmpty()) {
                return out.put("ok", false).put("error", "缺少通知 sbn_key 或回复内容");
            }
            String key = sbnKey.trim();
            Notification.Action act = replyActionCache.get(key);
            if (act == null && instance != null) {
                try {
                    StatusBarNotification[] active = instance.getActiveNotifications();
                    if (active != null) {
                        for (StatusBarNotification sbn : active) {
                            if (sbn != null && key.equals(sbn.getKey())) {
                                act = findReplyAction(sbn.getNotification());
                                if (act != null) replyActionCache.put(key, act);
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            if (act == null || act.actionIntent == null) {
                return out.put("ok", false).put("sbn_key", key).put("error", "该通知不支持快捷回复(RemoteInput)或已过期消失，可改用虚拟屏打开对应 App 回复");
            }
            RemoteInput[] ris = act.getRemoteInputs();
            if (ris == null || ris.length == 0) {
                return out.put("ok", false).put("sbn_key", key).put("error", "通知动作缺少 RemoteInput 字段");
            }
            Intent fillIntent = new Intent();
            Bundle results = new Bundle();
            for (RemoteInput ri : ris) {
                if (ri != null && ri.getResultKey() != null) {
                    results.putCharSequence(ri.getResultKey(), replyText.trim());
                }
            }
            RemoteInput.addResultsToIntent(ris, fillIntent, results);
            act.actionIntent.send(ctx.getApplicationContext(), 0, fillIntent);
            return out.put("ok", true).put("sbn_key", key).put("replied", true).put("text", replyText.trim());
        } catch (Throwable t) {
            try {
                out.put("ok", false).put("error", "通知栏快捷回复发送失败: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
            } catch (Exception ignored) {}
            return out;
        }
    }

    public static String resolveAppName(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return "";
        String cached = appNameCache.get(pkg);
        if (cached != null) return cached;
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence label = pm.getApplicationLabel(ai);
            if (label != null && label.length() > 0) {
                String resolved = label.toString();
                appNameCache.put(pkg, resolved);
                return resolved;
            }
        } catch (Throwable ignored) {}
        appNameCache.put(pkg, pkg);
        return pkg;
    }

    public static JSONArray getRecentNotifications(Context ctx, String filterQuery, int limit) {
        AgentNotificationListener svc = instance;
        if (svc != null) {
            try {
                StatusBarNotification[] active = svc.getActiveNotifications();
                if (active != null) {
                    for (StatusBarNotification sbn : active) {
                        svc.recordPassive(sbn, true);
                    }
                }
            } catch (Throwable ignored) {}
        }

        List<JSONObject> snapshot = NotificationOutboxStore.getRecentSnapshot(ctx);
        Collections.reverse(snapshot);

        String q = filterQuery != null ? filterQuery.trim().toLowerCase(Locale.ROOT) : "";
        int cap = Math.max(1, Math.min(120, limit > 0 ? limit : 40));
        JSONArray out = new JSONArray();
        for (JSONObject obj : snapshot) {
            if (!q.isEmpty()) {
                String hay = (obj.optString("app") + " " + obj.optString("package") + " " + obj.optString("title") + " " + obj.optString("text")).toLowerCase(Locale.ROOT);
                if (!hay.contains(q)) continue;
            }
            out.put(obj);
            if (out.length() >= cap) break;
        }
        return out;
    }
}
