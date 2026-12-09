package dev.aurora.alarm

import dev.aurora.core.Json
import dev.aurora.core.path
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

/** Talks to your own Home Assistant over its REST API: list lights and fade them on. */
object Lights {

    data class Light(val id: String, val name: String, val on: Boolean)

    fun normalizeBase(input: String): String {
        var s = input.trim().trimEnd('/')
        if (s.isEmpty()) return s
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://$s"
        return s.removeSuffix("/api").trimEnd('/')
    }

    /**
     * Brightness at fraction [f] (0..1) of the wake-up period: from 1% to [target]%, slowly at first
     * like a real sunrise. Done step by step by Aurora, because many lamps ignore long transitions.
     */
    fun rampPct(target: Int, f: Float): Int {
        val t = target.coerceIn(1, 100)
        val x = f.coerceIn(0f, 1f)
        return (1 + (t - 1) * x * x).roundToInt().coerceIn(1, t)
    }

    /** Seconds between steps: about 40 steps over the period, between 10 and 30 seconds apart. */
    fun stepSec(totalSec: Int) = (totalSec / 40).coerceIn(10, 30)

    /** Body for light.turn_on: fade to [pct]% over [transitionSec] seconds. */
    fun turnOnBody(entities: List<String>, pct: Int, transitionSec: Int): String {
        val m = linkedMapOf<String, Any?>("entity_id" to entities, "brightness_pct" to pct.coerceIn(1, 100))
        // Only when asked: some lamps react badly to a transition, and Aurora steps slowly anyway.
        if (transitionSec > 0) m["transition"] = transitionSec.coerceAtMost(3600)
        return Json.write(m)
    }

    fun parseLights(json: String): List<Light> {
        val list = Json.parse(json) as? List<*> ?: return emptyList()
        return list.mapNotNull { s ->
            val id = s.path("entity_id") as? String ?: return@mapNotNull null
            if (!id.startsWith("light.")) return@mapNotNull null
            val name = s.path("attributes", "friendly_name") as? String ?: id.removePrefix("light.").replace('_', ' ')
            Light(id, name, s.path("state") == "on")
        }.sortedBy { it.name.lowercase() }
    }

    private fun request(base: String, token: String, method: String, path: String, body: String? = null): Pair<Int, String> {
        val c = URL(normalizeBase(base) + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 8000; c.readTimeout = 12000
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Content-Type", "application/json")
            if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return code to text
        } finally { c.disconnect() }
    }

    private fun explain(code: Int) = when (code) {
        401, 403 -> "Home Assistant weigerde de token. Maak een nieuwe aan."
        404 -> "Dit adres is geen Home Assistant."
        400 -> "Home Assistant weigerde de opdracht (fout 400). Bestaat de lamp nog?"
        else -> "Home Assistant antwoordde met fout $code."
    }

    /** Lights in Home Assistant, or an error message. */
    fun list(base: String, token: String): Pair<List<Light>, String?> = try {
        val (code, text) = request(base, token, "GET", "/api/states")
        if (code in 200..299) parseLights(text) to null else emptyList<Light>() to explain(code)
    } catch (e: Exception) { emptyList<Light>() to "Geen verbinding met Home Assistant (${e.javaClass.simpleName})." }

    /** Fades the lights on. Returns null when it worked, otherwise a message. */
    fun turnOn(base: String, token: String, entities: List<String>, pct: Int, transitionSec: Int): String? = try {
        val (code, _) = request(base, token, "POST", "/api/services/light/turn_on", turnOnBody(entities, pct, transitionSec))
        if (code in 200..299) null else explain(code)
    } catch (e: Exception) { "Geen verbinding met Home Assistant (${e.javaClass.simpleName})." }
}
