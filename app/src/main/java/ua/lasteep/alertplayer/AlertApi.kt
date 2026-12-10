package ua.lasteep.alertplayer

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Источник данных о тревогах: siren.pp.ua — публичная обёртка над API ukrainealarm.com.
 * Ключ не нужен. Лимит — 50 запросов в минуту с одного IP (мы делаем ~4).
 */
object AlertApi {

    private const val BASE = "https://siren.pp.ua/api/v3"

    class Region(val id: String, val name: String, val children: List<Region>)

    private fun get(path: String): String {
        val conn = URL("$BASE/$path").openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        conn.useCaches = false
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("User-Agent", "AlertPlayer/1.0 (Android)")
        try {
            val code = conn.responseCode
            if (code != 200) throw IOException("HTTP $code")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * true — в регионе сейчас воздушная тревога.
     * Бросает исключение, если нет связи или сервер ответил ошибкой.
     */
    fun isAirAlertActive(regionId: String): Boolean {
        val body = get("alerts/" + URLEncoder.encode(regionId, "UTF-8")).trim()
        val arr = if (body.startsWith("[")) JSONArray(body) else JSONArray().put(JSONObject(body))
        for (i in 0 until arr.length()) {
            val region = arr.optJSONObject(i) ?: continue
            val alerts = region.optJSONArray("activeAlerts") ?: continue
            for (j in 0 until alerts.length()) {
                val alert = alerts.optJSONObject(j) ?: continue
                if (alert.optString("type").equals("AIR", ignoreCase = true)) return true
            }
        }
        return false
    }

    /** Дерево регионов: область → район → громада. */
    fun loadRegions(): List<Region> {
        val root = JSONObject(get("regions"))
        return parseList(root.optJSONArray("states"))
    }

    private fun parseList(arr: JSONArray?): List<Region> {
        if (arr == null) return emptyList()
        val out = ArrayList<Region>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("regionId")
            if (id.isEmpty()) continue
            out.add(Region(id, o.optString("regionName", id), parseList(o.optJSONArray("regionChildIds"))))
        }
        out.sortBy { it.name }
        return out
    }
}
