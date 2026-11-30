package se.pixelmug.glucoseface

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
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

    /** Push a GIF (talPlayGif) to the mug on slot 1 within the given chat. */
    fun pushGif(chat: JSONObject, url: String, size: Long) {
        val rpc = JSONObject().put("method", "talPlayGif").put("params",
            JSONObject().put("gifContent", JSONObject()
                .put("size", size).put("type", "image/gif").put("url", url)))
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

    /** Upload GIF bytes to litterbox (temporary, no account) -> public URL that
     * expires in 1h. Perfect for the dynamic graph (the mug fetches it in seconds). */
    fun uploadCatbox(bytes: ByteArray): String {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("reqtype", "fileupload")
            .addFormDataPart("time", "1h")
            .addFormDataPart("fileToUpload", "graph.gif",
                bytes.toRequestBody("image/gif".toMediaType()))
            .build()
        val req = Request.Builder()
            .url("https://litterbox.catbox.moe/resources/internals/api.php")
            .header("User-Agent", "GlukosMugg/1.0")
            .post(body).build()
        http.newCall(req).execute().use { r ->
            return (r.body?.string() ?: "").trim()
        }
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
