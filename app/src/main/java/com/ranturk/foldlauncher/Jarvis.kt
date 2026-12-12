package com.ranturk.foldlauncher

import android.content.Context
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar

/** Talks to Home Assistant's Assist (conversation) API. Blocking: call from a background thread. */
object HomeAssistant {
    class Reply(val speech: String, val error: Boolean)

    private var conversationId: String? = null

    fun configured(c: Context): Boolean {
        val sp = Prefs.sp(c)
        return !sp.getString("ha_url", "").isNullOrBlank() && !sp.getString("ha_token", "").isNullOrBlank()
    }

    fun resetConversation() {
        conversationId = null
    }

    private fun base(c: Context): Pair<String, String>? {
        val sp = Prefs.sp(c)
        var base = (sp.getString("ha_url", "") ?: "").trim().trimEnd('/')
        val token = (sp.getString("ha_token", "") ?: "").trim()
        if (base.isEmpty() || token.isEmpty()) return null
        if (!base.startsWith("http")) base = "https://$base"
        return base to token
    }

    /** The Home Assistant address (no token), for opening the web UI. */
    fun baseUrl(c: Context): String? = base(c)?.first

    /** GET a Home Assistant API path; null on any failure. Blocking. */
    fun get(c: Context, path: String): String? {
        val (b, t) = base(c) ?: return null
        return try {
            val conn = URL("$b$path").openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 12000
            conn.setRequestProperty("Authorization", "Bearer $t")
            if (conn.responseCode !in 200..299) null else conn.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            null
        }
    }

    /** Call a Home Assistant service on one entity. Blocking. */
    fun service(c: Context, domain: String, service: String, entityId: String, extra: JSONObject? = null): Boolean {
        val (b, t) = base(c) ?: return false
        return try {
            val conn = URL("$b/api/services/$domain/$service").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 8000
            conn.readTimeout = 12000
            conn.setRequestProperty("Authorization", "Bearer $t")
            conn.setRequestProperty("Content-Type", "application/json")
            val body = (extra ?: JSONObject()).put("entity_id", entityId)
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            conn.responseCode in 200..299
        } catch (e: Exception) {
            false
        }
    }

    fun process(c: Context, text: String): Reply {
        val sp = Prefs.sp(c)
        var base = (sp.getString("ha_url", "") ?: "").trim().trimEnd('/')
        val token = (sp.getString("ha_token", "") ?: "").trim()
        val agent = (sp.getString("ha_agent", "") ?: "").trim()
        if (base.isEmpty() || token.isEmpty()) return Reply("Home Assistant isn't set up yet.", true)
        if (!base.startsWith("http")) base = "https://$base"
        return try {
            val conn = URL("$base/api/conversation/process").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10000
            conn.readTimeout = 20000
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")
            val body = JSONObject().apply {
                put("text", text)
                put("language", "en")
                conversationId?.let { put("conversation_id", it) }
                if (agent.isNotEmpty()) put("agent_id", agent)
            }
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            if (code == 401) return Reply("Home Assistant didn't accept the token. Check it in Settings › Jarvis & Home Assistant.", true)
            if (code !in 200..299) return Reply("Home Assistant returned an error ($code).", true)
            val o = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            o.optString("conversation_id").takeIf { it.isNotEmpty() }?.let { conversationId = it }
            val resp = o.optJSONObject("response")
            val speech = resp?.optJSONObject("speech")?.optJSONObject("plain")?.optString("speech") ?: ""
            Reply(speech, resp?.optString("response_type") == "error")
        } catch (e: Exception) {
            Reply("I couldn't reach Home Assistant. Check the address in Settings › Jarvis & Home Assistant.", true)
        }
    }
}

/** Gemini Nano on the phone, through ML Kit's Prompt API. Everything fails soft. */
object NanoBrain {
    private val client by lazy { Generation.getClient() }

    /** "ready", "downloading" or "unavailable". */
    suspend fun status(): String = try {
        when (client.checkStatus()) {
            FeatureStatus.AVAILABLE -> "ready"
            FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> "downloading"
            else -> "unavailable"
        }
    } catch (e: Throwable) {
        "unavailable"
    }

    suspend fun ready(): Boolean = try {
        when (client.checkStatus()) {
            FeatureStatus.AVAILABLE -> true
            FeatureStatus.DOWNLOADABLE -> {
                client.download().collect { }
                client.checkStatus() == FeatureStatus.AVAILABLE
            }
            else -> false
        }
    } catch (e: Throwable) {
        false
    }

    suspend fun ask(prompt: String): String? = try {
        client.generateContent(prompt).candidates.firstOrNull()?.text?.trim()?.takeIf { it.isNotEmpty() }
    } catch (e: Throwable) {
        null
    }
}

/** Decides how to answer: on-device AI for understanding and personality, Home Assistant for doing things. */
object JarvisBrain {
    fun greeting(c: Context): String {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val part = when (h) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            else -> "Good evening"
        }
        return "$part, ${name(c)}. How may I help?"
    }

    private fun name(c: Context) = Prefs.sp(c).getString("jarvis_name", "sir")?.ifBlank { "sir" } ?: "sir"

    private fun persona(c: Context) =
        "You are JARVIS, a calm, polite and dryly witty British AI butler who runs a smart home. " +
            "You address the user as \"${name(c)}\". Keep replies short."

    suspend fun respond(c: Context, text: String): String {
        val ha = HomeAssistant.configured(c)
        val useNano = Prefs.bool(c, "jarvis_nano", true) && NanoBrain.ready()
        if (!ha && !useNano) {
            return "I'm not connected to anything yet, ${name(c)}. Add your Home Assistant address and token in Settings › Jarvis & Home Assistant."
        }
        if (!useNano) return HomeAssistant.process(c, text).speech.ifBlank { "Done." }

        val plan = NanoBrain.ask(
            persona(c) + "\n\nDecide what the user wants.\n" +
                "If it is about controlling or checking the home (lights, locks, doors, thermostat, temperature, " +
                "vacuum, music, TV, cameras, sensors, weather, timers), reply with exactly one line:\n" +
                "COMMAND: <a short, plain Home Assistant voice command, for example: turn off the kitchen lights>\n" +
                "Otherwise reply with exactly one line:\n" +
                "ANSWER: <your reply, at most two sentences>\n\n" +
                "User: $text"
        ) ?: return if (ha) HomeAssistant.process(c, text).speech.ifBlank { "Done." } else "I'm having trouble thinking just now."

        val line = plan.lines().firstOrNull { it.isNotBlank() }?.trim() ?: plan
        val isCommand = line.startsWith("COMMAND:", ignoreCase = true)
        val body = line.substringAfter(':', line).trim().trim('"')
        if (!isCommand) return if (line.startsWith("ANSWER:", ignoreCase = true)) body else plan
        if (!ha) return "I'd need Home Assistant connected to do that, ${name(c)}. You can add it in Settings › Jarvis & Home Assistant."

        var r = HomeAssistant.process(c, body)
        if (r.error && body != text) {
            val retry = HomeAssistant.process(c, text)
            if (!retry.error) r = retry
        }
        if (r.error || r.speech.isBlank()) return r.speech.ifBlank { "Done." }
        return NanoBrain.ask(
            persona(c) + "\n\nTell the user this smart-home result in one short sentence, in character. " +
                "Keep every fact and number exactly. Result: \"${r.speech}\""
        ) ?: r.speech
    }
}
