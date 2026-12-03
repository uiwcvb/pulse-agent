package dev.bubuki.proactive;

import android.content.Context;
import android.util.Base64;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.SecureRandom;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import okhttp3.ConnectionPool;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

final class SecureTransport {
    static final String DEFAULT_SERVER = "";
    static String defaultToken() { return ""; }

    static final OkHttpClient HTTP = new OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .connectionPool(new ConnectionPool(5, 25, TimeUnit.SECONDS))
        .retryOnConnectionFailure(false)
        .build();
    static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final SecureRandom RNG = new SecureRandom();
    private static final Object SESSION_LOCK = new Object();
    private static volatile String cachedAssetPubKey = null;
    private static String cachedBase = null;
    private static String cachedToken = null;
    private static String cachedPubKeyB64 = null;
    private static byte[] cachedAesKey = null;
    private static String cachedWrappedKeyB64 = null;
    private static long cachedSettingsAtMs = 0L;
    private static long cachedKeyAtMs = 0L;

    static void invalidateCache() {
        synchronized (SESSION_LOCK) {
            cachedBase = null;
            cachedToken = null;
            cachedPubKeyB64 = null;
            cachedAesKey = null;
            cachedWrappedKeyB64 = null;
            cachedSettingsAtMs = 0L;
            cachedKeyAtMs = 0L;
        }
    }

    static String getNodeSource(Context context) {
        try {
            String saved = SecurePrefs.readFastConfig(context).nodeSource;
            if (saved != null && !saved.isEmpty()) return saved;
        } catch (Exception ignored) {}
        try {
            if (context.getResources().getConfiguration().smallestScreenWidthDp >= 600) {
                return "phone2";
            }
        } catch (Exception ignored) {}
        return "phone";
    }

    private final Context context;
    SecureTransport(Context context) { this.context = context.getApplicationContext(); }
    static class Session { byte[] key; JSONObject packet; String base; }

    Session session(JSONObject inner) throws Exception {
        return session(inner, false);
    }

    private String loadAssetPublicKey() {
        String existing = cachedAssetPubKey;
        if (existing != null) return existing;
        try (var in = context.getAssets().open("transport.json")) {
            String pk = new JSONObject(new String(Io.read(in, 20000), StandardCharsets.UTF_8)).optString("public_key", "").trim();
            cachedAssetPubKey = pk;
            return pk;
        } catch (Exception ignored) {
            cachedAssetPubKey = "";
            return "";
        }
    }

    static String fetchAndSaveServerPublicKey(Context context, String rawBaseUrl) throws Exception {
        String base = (rawBaseUrl != null ? rawBaseUrl : "").trim().replaceAll("/+$", "");
        HttpUrl url = HttpUrl.parse(base);
        if (url == null || (!url.scheme().equals("http") && !url.scheme().equals("https"))) {
            throw new Exception("Server URL 无效");
        }
        OkHttpClient quick = HTTP.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build();
        Request req = new Request.Builder().url(base + "/api/transport").get().build();
        try (Response resp = quick.newCall(req).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) {
                throw new Exception("无法获取服务器传输公钥 (HTTP " + resp.code() + ")，请确认服务器地址正确");
            }
            JSONObject obj = new JSONObject(resp.body().string());
            String pk = obj.optString("public_key", "").trim();
            if (pk.isEmpty()) {
                throw new Exception("服务器 /api/transport 未返回有效公钥");
            }
            // Validate RSA public key format before persisting
            KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.decode(pk, Base64.DEFAULT)));
            SecurePrefs.update(context.getApplicationContext(), s -> {
                s.put("publicKey", pk);
                String fp = obj.optString("fingerprint", "").trim();
                if (!fp.isEmpty()) s.put("publicKeyFingerprint", fp);
            });
            invalidateCache();
            return pk;
        }
    }

    Session session(JSONObject inner, boolean forceNewKey) throws Exception {
        long now = System.currentTimeMillis();
        String base;
        String token;
        byte[] aesKey;
        String wrappedKey;
        // Pre-resolve server public key outside SESSION_LOCK to avoid monitor contention during network I/O
        SecurePrefs.FastConfig preCfg = SecurePrefs.readFastConfig(context);
        String preBase = (preCfg.serverUrl != null ? preCfg.serverUrl : DEFAULT_SERVER).replaceAll("/+$", "");
        String prePub = preCfg.publicKey != null ? preCfg.publicKey.trim() : "";
        if (prePub.isEmpty()) {
            prePub = loadAssetPublicKey();
        }
        if (prePub.isEmpty() && !preBase.isEmpty()) {
            prePub = fetchAndSaveServerPublicKey(context, preBase);
        }
        synchronized (SESSION_LOCK) {
            if (forceNewKey || cachedBase == null || cachedToken == null || cachedPubKeyB64 == null || (now - cachedSettingsAtMs) > 15_000L) {
                SecurePrefs.FastConfig cfg = SecurePrefs.readFastConfig(context);
                String nextBase = (cfg.serverUrl != null ? cfg.serverUrl : DEFAULT_SERVER).replaceAll("/+$", "");
                HttpUrl url = HttpUrl.parse(nextBase);
                if (url == null || (!url.scheme().equals("http") && !url.scheme().equals("https")) || !url.username().isEmpty() || !url.password().isEmpty()) {
                    throw new Exception("Server URL 无效");
                }
                String nextToken = cfg.deviceToken != null ? cfg.deviceToken.trim() : "";
                if (nextToken.isEmpty()) nextToken = defaultToken();
                String nextPub = cfg.publicKey != null ? cfg.publicKey.trim() : "";
                if (nextPub.isEmpty()) nextPub = prePub;
                if (nextPub.isEmpty()) {
                    throw new Exception("尚未同步服务器传输公钥，请点击「保存并连接服务器」重试");
                }
                if (!nextBase.equals(cachedBase) || !nextPub.equals(cachedPubKeyB64)) {
                    forceNewKey = true;
                }
                cachedBase = nextBase;
                cachedToken = nextToken;
                cachedPubKeyB64 = nextPub;
                cachedSettingsAtMs = now;
            }
            if (forceNewKey || cachedAesKey == null || cachedWrappedKeyB64 == null || (now - cachedKeyAtMs) > 1200_000L) {
                byte[] freshAes = new byte[32];
                RNG.nextBytes(freshAes);
                Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
                rsa.init(
                    Cipher.ENCRYPT_MODE,
                    KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.decode(cachedPubKeyB64, Base64.DEFAULT))),
                    new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)
                );
                String freshWrapped = Base64.encodeToString(rsa.doFinal(freshAes), Base64.NO_WRAP);
                cachedAesKey = freshAes;
                cachedWrappedKeyB64 = freshWrapped;
                cachedKeyAtMs = now;
            }
            base = cachedBase;
            token = cachedToken;
            aesKey = cachedAesKey;
            wrappedKey = cachedWrappedKeyB64;
        }
        Session result = new Session();
        result.key = aesKey;
        result.base = base;
        String nodeSource = getNodeSource(context);
        if (!inner.has("source")) inner.put("source", nodeSource);
        inner.put("token", token).put("timestamp", now / 1000.0);
        result.packet = encrypt(result.key, inner);
        result.packet.put("key", wrappedKey);
        return result;
    }

    private static final int COMPRESS_THRESHOLD = 384;

    static byte[] gzipCompress(byte[] raw) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(raw.length);
        try (GZIPOutputStream gz = new GZIPOutputStream(bos)) { gz.write(raw); }
        return bos.toByteArray();
    }

    static byte[] gzipDecompress(byte[] data) throws Exception {
        try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(data));
             ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(256, data.length * 2))) {
            byte[] buf = new byte[4096];
            int n;
            long total = 0L;
            while ((n = gis.read(buf)) != -1) {
                total += n;
                if (total > 12_000_000L) throw new Exception("解压后响应过大");
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    static JSONObject encrypt(byte[] key, JSONObject data) throws Exception {
        byte[] raw = data.toString().getBytes(StandardCharsets.UTF_8);
        boolean compressed = false;
        if (raw.length >= COMPRESS_THRESHOLD) {
            byte[] gz = gzipCompress(raw);
            if (gz.length < raw.length) {
                raw = gz;
                compressed = true;
            }
        }
        byte[] iv = new byte[12];
        RNG.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        JSONObject env = new JSONObject()
            .put("nonce", Base64.encodeToString(iv, Base64.NO_WRAP))
            .put("data", Base64.encodeToString(cipher.doFinal(raw), Base64.NO_WRAP));
        if (compressed) env.put("z", 1);
        return env;
    }

    static JSONObject decrypt(byte[] key, JSONObject packet) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(
            Cipher.DECRYPT_MODE,
            new SecretKeySpec(key, "AES"),
            new GCMParameterSpec(128, Base64.decode(packet.getString("nonce"), Base64.NO_WRAP))
        );
        byte[] raw = cipher.doFinal(Base64.decode(packet.getString("data"), Base64.NO_WRAP));
        if (packet.optInt("z", 0) == 1) raw = gzipDecompress(raw);
        return new JSONObject(new String(raw, StandardCharsets.UTF_8));
    }

    static final class ApiHttpException extends Exception {
        final int status;
        ApiHttpException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    static final class WsRpcTransportException extends Exception {
        final boolean sent;
        WsRpcTransportException(boolean sent, String message) {
            super(message);
            this.sent = sent;
        }
    }

    private static boolean isWsRpcEligible(String method, String path) {
        if ("/api/chat".equals(path) || "/api/message".equals(path) || "/api/vision".equals(path)
            || "/api/models".equals(path) || "/api/bots/export".equals(path) || "/api/bots/import".equals(path)
            || "/api/phone/result".equals(path)
            || path.startsWith("/api/files")
            || path.startsWith("/api/computer/uploads")
            || "/api/computer/file".equals(path)) {
            return false;
        }
        return true;
    }

    private static JSONObject safeBody(JSONObject result) {
        JSONObject b = result.optJSONObject("body");
        if (b != null) return b;
        JSONObject fallback = new JSONObject();
        Object raw = result.opt("body");
        if (raw != null && raw != JSONObject.NULL) {
            try { fallback.put("data", raw); } catch (Exception ignored) {}
        }
        return fallback;
    }

    JSONObject request(String method,String path,JSONObject body,JSONObject query) throws Exception {
        return requestWithTimeout(method, path, body, query, 0L);
    }

    JSONObject requestWithTimeout(String method, String path, JSONObject body, JSONObject query, long callTimeoutSeconds) throws Exception {
        String cleanPath = path != null ? path : "";
        String rawQs = "";
        int qIdx = cleanPath.indexOf('?');
        if (qIdx >= 0) {
            rawQs = cleanPath.substring(qIdx + 1);
            cleanPath = cleanPath.substring(0, qIdx);
        }
        if (!cleanPath.startsWith("/api/") || cleanPath.equals("/api/secure")) throw new Exception("不支持的 API 路径");
        path = cleanPath;
        if ("/api/message".equals(path)) {
            AgentForegroundService.phoneAbortUntilMs = 0L;
            FloatingVirtualDisplay.resetUserDismissed();
        }
        String nodeSource = getNodeSource(context);
        JSONObject effQuery = query != null ? new JSONObject(query.toString()) : new JSONObject();
        if (!rawQs.isEmpty()) {
            for (String pair : rawQs.split("&")) {
                if (pair.isEmpty()) continue;
                int eqIdx = pair.indexOf('=');
                String rawKey = eqIdx >= 0 ? pair.substring(0, eqIdx) : pair;
                String rawVal = eqIdx >= 0 ? pair.substring(eqIdx + 1) : "";
                String decodedKey = java.net.URLDecoder.decode(rawKey, StandardCharsets.UTF_8.name());
                String decodedVal = java.net.URLDecoder.decode(rawVal, StandardCharsets.UTF_8.name());
                if (!decodedKey.isEmpty() && !effQuery.has(decodedKey)) {
                    effQuery.put(decodedKey, decodedVal);
                }
            }
        }
        query = effQuery;
        if (!query.has("source")) query.put("source", nodeSource);
        if (body != null && !body.has("source")) body.put("source", nodeSource);
        if (AgentForegroundService.isWsReady() && isWsRpcEligible(method, path)) {
            try {
                long defaultMs = "/api/context/compact".equals(path) || path.endsWith("/run") ? 120_000L : 25_000L;
                long timeoutMs = callTimeoutSeconds > 0L ? Math.min(defaultMs, callTimeoutSeconds * 1000L) : defaultMs;
                return AgentForegroundService.requestViaWs(method, path, body, query, timeoutMs);
            } catch (ApiHttpException e) {
                throw new Exception("HTTP " + e.status + " · " + e.getMessage());
            } catch (WsRpcTransportException e) {
                boolean idempotentPost = "/api/memories/pins".equals(path) || "/api/ack".equals(path) || "/api/snooze".equals(path)
                    || "/api/stop".equals(path) || "/api/config".equals(path) || "/api/context/compact".equals(path)
                    || (path.startsWith("/api/watchdogs/") && path.endsWith("/stop"));
                if (e.sent && "POST".equalsIgnoreCase(method) && !idempotentPost) {
                    throw new Exception("WS 请求传输中断: " + e.getMessage());
                }
            }
        }
        JSONObject inner = new JSONObject().put("method", method).put("path", path);
        if (body != null) inner.put("body", body);
        inner.put("query", query);
        boolean fastAsyncChat = "/api/chat".equals(path) && body != null && body.optBoolean("async_ack", false) && !body.optString("client_msg_id", "").isEmpty();
        long effTimeoutSec = callTimeoutSeconds > 0L ? callTimeoutSeconds : (fastAsyncChat ? 16L : 0L);
        OkHttpClient client = effTimeoutSec > 0L
            ? HTTP.newBuilder()
                .connectTimeout(Math.min(fastAsyncChat ? 6L : 20L, effTimeoutSec), TimeUnit.SECONDS)
                .writeTimeout(Math.min(fastAsyncChat ? 10L : 60L, effTimeoutSec), TimeUnit.SECONDS)
                .readTimeout(Math.min(fastAsyncChat ? 12L : effTimeoutSec, effTimeoutSec), TimeUnit.SECONDS)
                .callTimeout(effTimeoutSec, TimeUnit.SECONDS)
                .build()
            : HTTP;
        int maxAttempts = fastAsyncChat ? 2 : 1;
        Exception lastIoErr = null;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            Session s = session(inner, attempt > 0);
            Request req = new Request.Builder()
                .url(s.base + "/api/secure")
                .header("Connection", attempt > 0 ? "close" : "keep-alive")
                .post(RequestBody.create(s.packet.toString(), JSON))
                .build();
            try (Response response = client.newCall(req).execute()) {
                if (response.code() == 400) {
                    try {
                        fetchAndSaveServerPublicKey(context, s.base);
                    } catch (Exception ignored) {}
                    invalidateCache();
                    s = session(inner, true);
                    Request retryReq = new Request.Builder().url(s.base + "/api/secure").post(RequestBody.create(s.packet.toString(), JSON)).build();
                    try (Response retryResp = client.newCall(retryReq).execute()) {
                        if (retryResp.body() == null) throw new Exception("服务器没有响应内容");
                        if (!retryResp.isSuccessful()) throw new Exception("连接失败 HTTP " + retryResp.code() + "（传输密钥不匹配或设备时间漂移）");
                        JSONObject result = decrypt(s.key, new JSONObject(retryResp.body().string()));
                        JSONObject bodyObj = safeBody(result);
                        if (result.getInt("status") >= 400) {
                            throw new Exception("HTTP " + result.getInt("status") + " · " + bodyObj.optString("detail", "请求未完成"));
                        }
                        return bodyObj;
                    }
                }
                if (response.body() == null) throw new Exception("服务器没有响应内容");
                if (!response.isSuccessful()) throw new Exception("连接失败 HTTP " + response.code() + "，检查服务器地址与设备时间");
                JSONObject result = decrypt(s.key, new JSONObject(response.body().string()));
                JSONObject bodyObj = safeBody(result);
                if (result.getInt("status") >= 400) {
                    throw new Exception("HTTP " + result.getInt("status") + " · " + bodyObj.optString("detail", "请求未完成"));
                }
                return bodyObj;
            } catch (java.io.IOException ioEx) {
                lastIoErr = ioEx;
                if (attempt + 1 < maxAttempts) {
                    HTTP.connectionPool().evictAll();
                    continue;
                }
                throw new Exception("网络发送超时或中断，请点击重试 (" + ioEx.getClass().getSimpleName() + ")", ioEx);
            }
        }
        throw lastIoErr != null ? lastIoErr : new Exception("请求失败");
    }
}
