package se.pixelmug.glucoseface

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Talks to the Bubble platform the same way Bot_0.2.js does, but headless:
 *   - saveSlots(): register the mug model on slot 1             POST /bot/slot/save
 *   - sendLinkPrompt(): "Link Devices" button to attach the mug POST /bot/msg (type 38)
 *   - captureChat(): long-poll updates to learn the chat        GET  /bot/messages/updates
 *   - pushGif(): show a GIF on the mug                          POST /bot/device/msg
 *   - uploadGif(): put a GIF on Jeejio's storage (S1 needs it)  GET /bot/oss/sts/token + OSS PUT
 *
 * The chat is the conversation the mug is attached to; capture it once (user sends
 * a message / attaches the mug to the bot in the Bubble app) and reuse it.
 */
class BubbleBot(private val token: String) {
    private val base = "https://us.jeejio.com/im"
    private val JSON = "application/json".toMediaType()
    private val http = OkHttpClient.Builder()
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(70, TimeUnit.SECONDS)
        .build()

    /**
     * Register the mug model on slot 1, like bindDevices(). Bubble only lets the user attach a
     * mug whose model matches: "PixelMug" is the P1, "PixelMugS1" the S1 series (Lite/Pro).
     */
    fun saveSlots(talId: String = TAL_S1) {
        val body = JSONObject()
            .put("token", token)
            .put("slotList", org.json.JSONArray().put(
                JSONObject().put("slot", 1).put("name", "").put("talId", talId)))
        post("$base/bot/slot/save", body)
    }

    /** Post a "Link Devices" button in the chat, so the user can attach the mug to the bot. */
    fun sendLinkPrompt(chat: JSONObject, text: String) {
        val body = JSONObject()
            .put("content", text).put("mentionOnly", false).put("token", token).put("type", 38)
            .put("to", JSONObject().put("id", chat.optString("id")))
            .put("chat", chat)
            .put("payload", JSONObject().put("actionButtonTitle", "Link Devices"))
        post("$base/bot/msg", body)
    }

    companion object {
        const val TAL_P1 = "PixelMug"
        const val TAL_S1 = "PixelMugS1"
        private val cachedSts = java.util.concurrent.ConcurrentHashMap<String, Sts>()
        private val rehosted = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
    }

    /** Long-poll updates once; return the chat JSON if a message/attach arrived. */
    fun captureChat(timeoutMillis: Int = 25000): JSONObject? {
        val url = "$base/bot/messages/updates?token=$token&timeoutMillis=$timeoutMillis"
        val req = Request.Builder().url(url).get().build()
        http.newCall(req).execute().use { r ->
            val t = r.body?.string() ?: return null
            val root = try { JSONObject(t) } catch (e: Exception) { return null }
            val arr = root.optJSONArray("result") ?: return null
            val e0 = arr.optJSONObject(0) ?: return null
            return e0.optJSONObject("extend")?.optJSONObject("chat")
        }
    }

    /**
     * Push a GIF (talPlayGif) to the mug on slot 1 within the given chat.
     * The S1 only plays files on Jeejio's own storage, so a GIF from anywhere else
     * (jsDelivr, GitHub, ...) is copied there first — once per URL, then reused.
     */
    fun pushGif(chat: JSONObject, url: String, size: Long) {
        val (playUrl, playSize) = if (isJeejioUrl(url)) url to size else rehost(url)
        val rpc = JSONObject().put("method", "talPlayGif").put("params",
            JSONObject().put("gifContent", JSONObject()
                .put("size", playSize).put("type", "image/gif").put("url", playUrl)))
        val body = JSONObject()
            .put("traceId", "and_" + System.currentTimeMillis())
            .put("token", token)
            .put("msg", JSONObject().put("value", rpc))
            .put("slot", 1)
            .put("chat", chat)
        post("$base/bot/device/msg", body)
    }

    /** Generate a scrolling-text font via jeejio (no hosting needed) -> (size, url). */
    private fun makeFont(text: String, color: String): Pair<Long, String> {
        val body = JSONObject()
            .put("token", "677fb12b-646d-41b2-9149-9933de02b9d7") // jeejio font service token
            .put("text", text).put("color", color).put("specifications", "SMALL")
        val res = JSONObject(post("$base/cup/textToFontAssociation", body))
        val r = res.optJSONObject("result") ?: throw RuntimeException("font: ${res.optString("message")}")
        return Pair(r.optLong("size"), r.optString("binFileUrl"))
    }

    /** Scroll `text` across the mug in `color` (talPrintWithRemoteFont). */
    fun pushText(chat: JSONObject, text: String, color: String) {
        val (size, fontUrl) = makeFont(text, color)
        val rpc = JSONObject().put("method", "talPrintWithRemoteFont").put("params",
            JSONObject().put("text", text).put("speed", 60).put("direction", 1)
                .put("fontContent", JSONObject().put("size", size)
                    .put("type", "application/bin").put("url", fontUrl)))
        val body = JSONObject()
            .put("traceId", "and_" + System.currentTimeMillis())
            .put("token", token)
            .put("msg", JSONObject().put("value", rpc))
            .put("slot", 1)
            .put("chat", chat)
        post("$base/bot/device/msg", body)
    }

    /**
     * Upload GIF bytes to Jeejio's storage (Alibaba OSS, with the short-lived STS keys
     * Bubble hands every bot) and return the public URL. This is what the S1 requires;
     * the official SDK's inputFile() does the same. Returns the URL.
     */
    fun uploadGif(bytes: ByteArray, name: String = "graph.gif"): String {
        val sts = stsToken()
        val obj = "${sts.path}/${System.currentTimeMillis()}_$name"
        val date = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date())
        val mime = "image/gif"
        val toSign = "PUT\n\n$mime\n$date\nx-oss-security-token:${sts.token}\n/${sts.bucket}/$obj"
        val mac = javax.crypto.Mac.getInstance("HmacSHA1")
        mac.init(javax.crypto.spec.SecretKeySpec(sts.secret.toByteArray(), "HmacSHA1"))
        val sig = java.util.Base64.getEncoder().encodeToString(mac.doFinal(toSign.toByteArray()))
        val url = "https://${sts.bucket}.${sts.host}/$obj"
        val req = Request.Builder().url(url)
            .put(bytes.toRequestBody(mime.toMediaType()))
            .header("Date", date)
            .header("x-oss-security-token", sts.token)
            .header("Authorization", "OSS ${sts.keyId}:$sig")
            .build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw RuntimeException("upload ${r.code}: ${(r.body?.string() ?: "").take(120)}")
        }
        return url
    }

    private data class Sts(val keyId: String, val secret: String, val token: String, val bucket: String,
                           val host: String, val path: String, val expires: Long)

    /** STS keys for Jeejio's storage, cached until shortly before they expire. */
    private fun stsToken(): Sts {
        cachedSts[token]?.let { if (System.currentTimeMillis() < it.expires) return it }
        val req = Request.Builder().url("$base/bot/oss/sts/token?token=$token").get().build()
        val r = http.newCall(req).execute().use { JSONObject(it.body?.string() ?: "{}") }
        val o = r.optJSONObject("result") ?: throw RuntimeException("storage: ${r.optString("message")}")
        val endpoint = o.optString("endpoint").removePrefix("https://").removePrefix("http://")
        val sts = Sts(o.optString("accessKeyId"), o.optString("accessKeySecret"), o.optString("token"),
            o.optString("bucketName"), endpoint, o.optString("path").trim('/'),
            System.currentTimeMillis() + (o.optLong("expiration", 3600) - 300) * 1000)
        cachedSts[token] = sts
        return sts
    }

    private fun isJeejioUrl(url: String) =
        url.contains(".aliyuncs.com/") || url.contains("depository.jeejio.com/")

    /** Copy a GIF from any URL to Jeejio's storage once; later calls reuse the copy. */
    private fun rehost(url: String): Pair<String, Long> {
        rehosted[url]?.let { return it }
        val bytes = Request.Builder().url(url).get().build()
            .let { http.newCall(it).execute() }.use { r ->
                if (!r.isSuccessful) throw RuntimeException("GIF ${r.code}: $url")
                r.body?.bytes() ?: ByteArray(0)
            }
        val hosted = uploadGif(bytes, url.substringAfterLast('/')) to bytes.size.toLong()
        rehosted[url] = hosted
        return hosted
    }

    /** Byte size of a GIF at `url` (talPlayGif wants the size). */
    fun gifSize(url: String): Long {
        val req = Request.Builder().url(url).get().build()
        http.newCall(req).execute().use { r ->
            return r.body?.bytes()?.size?.toLong() ?: 0L
        }
    }

    private fun post(url: String, body: JSONObject): String {
        val req = Request.Builder().url(url).post(body.toString().toRequestBody(JSON)).build()
        http.newCall(req).execute().use { r ->
            val t = r.body?.string() ?: ""
            if (!r.isSuccessful) throw RuntimeException("Bubble ${r.code}: ${t.take(160)}")
            return t
        }
    }
}
