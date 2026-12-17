package com.example.durakoutline

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Отправляет один кадр в Gemini и получает карты с рамками. Вызывать не из главного потока. */
object GeminiClient {
    private const val MODEL = "gemini-3.5-flash-lite"
    private const val PROMPT = "Find all real playing cards in this photo. Return ONLY a JSON array like " +
        "[{\"rank\":\"6\",\"suit\":\"hearts\",\"box_2d\":[ymin,xmin,ymax,xmax]}]. " +
        "rank: 2-10,J,Q,K,A or back. suit: hearts, diamonds, clubs, spades or unknown. " +
        "box_2d is scaled 0-1000. If there are no cards return []."

    fun detect(key: String, jpeg: ByteArray): List<CardBox> {
        val image = JSONObject().put("inline_data", JSONObject()
            .put("mime_type", "image/jpeg")
            .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP)))
        val parts = JSONArray().put(image).put(JSONObject().put("text", PROMPT))
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        val conn = URL("https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent")
            .openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.doOutput = true
            conn.setRequestProperty("content-type", "application/json")
            conn.setRequestProperty("x-goog-api-key", key)
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            if (code == 429) throw RuntimeException("лимит запросов исчерпан, подождите")
            if (code !in 200..299) {
                val error = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                throw RuntimeException("ошибка $code ${error.take(200)}")
            }
            val answer = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                .getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
            val cards = JSONArray(answer.substring(answer.indexOf('['), answer.lastIndexOf(']') + 1))
            return (0 until cards.length()).mapNotNull { i ->
                val c = cards.optJSONObject(i) ?: return@mapNotNull null
                val b = c.optJSONArray("box_2d") ?: return@mapNotNull null
                if (b.length() != 4) return@mapNotNull null
                val v = FloatArray(4) { b.optDouble(it, 0.0).toFloat() / 1000f }
                val suit = c.optString("suit", "unknown")
                val rank = c.optString("rank", "?")
                val label = if (rank == "back") "рубашка" else rank + (SUIT_SYMBOLS[suit] ?: "")
                CardBox(v[1], v[0], v[3] - v[1], v[2] - v[0], suit, label)
            }
        } finally {
            conn.disconnect()
        }
    }
}
