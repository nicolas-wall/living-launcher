package ar.living.launcher

import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

data class WeatherNow(val temp: Int, val code: Int, val isDay: Boolean, val max: Int, val min: Int)

data class Place(val lat: Double, val lon: Double, val name: String)

/** Current weather from Open-Meteo (free, no API key). */
object Weather {
    private const val TAG = "LivingWeather"

    /** Blocking: call off the main thread. */
    fun fetch(lat: Double, lon: Double): WeatherNow? = try {
        val url = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f" +
                "&current=temperature_2m,weather_code,is_day" +
                "&daily=temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=1",
            lat, lon,
        )
        val j = JSONObject(get(url))
        val cur = j.getJSONObject("current")
        val daily = j.getJSONObject("daily")
        WeatherNow(
            temp = Math.round(cur.getDouble("temperature_2m")).toInt(),
            code = cur.getInt("weather_code"),
            isDay = cur.optInt("is_day", 1) == 1,
            max = Math.round(daily.getJSONArray("temperature_2m_max").getDouble(0)).toInt(),
            min = Math.round(daily.getJSONArray("temperature_2m_min").getDouble(0)).toInt(),
        )
    } catch (e: Exception) {
        Log.w(TAG, "weather fetch failed", e)
        null
    }

    /** Blocking: finds a city by name. */
    fun geocode(name: String): Place? = try {
        val q = URLEncoder.encode(name.trim(), "UTF-8")
        val j = JSONObject(get("https://geocoding-api.open-meteo.com/v1/search?name=$q&count=1&language=es"))
        val r = j.optJSONArray("results")?.optJSONObject(0)
        r?.let { Place(it.getDouble("latitude"), it.getDouble("longitude"), it.getString("name")) }
    } catch (e: Exception) {
        Log.w(TAG, "geocode failed", e)
        null
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        return try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }

    /** WMO weather code -> emoji and Spanish description. */
    fun describe(code: Int, isDay: Boolean): Pair<String, String> = when (code) {
        0 -> (if (isDay) "☀️" else "🌙") to "Despejado"
        1 -> (if (isDay) "🌤️" else "🌙") to "Mayormente despejado"
        2 -> "⛅" to "Parcialmente nublado"
        3 -> "☁️" to "Nublado"
        45, 48 -> "🌫️" to "Niebla"
        51, 53, 55, 56, 57 -> "🌦️" to "Llovizna"
        61, 63, 66 -> "🌧️" to "Lluvia"
        65, 67 -> "🌧️" to "Lluvia fuerte"
        71, 73, 75, 77, 85, 86 -> "❄️" to "Nieve"
        80, 81, 82 -> "🌦️" to "Chaparrones"
        95, 96, 99 -> "⛈️" to "Tormenta"
        else -> "🌡️" to ""
    }
}
