package ar.living.launcher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Launcher settings, stored as JSON in the app's external files dir so it can
 * also be edited from a PC:
 *   adb pull /sdcard/Android/data/ar.living.launcher/files/config.json
 */
class Config(context: Context) {
    private val ctx = context.applicationContext
    private val file: File
        get() = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "config.json")

    private var json: JSONObject = load()

    private fun load(): JSONObject = try {
        if (file.exists()) JSONObject(file.readText()) else JSONObject()
    } catch (e: Exception) {
        JSONObject()
    }

    fun reload() {
        json = load()
    }

    private fun save() {
        file.parentFile?.mkdirs()
        file.writeText(json.toString(2))
    }

    /** Shared Google Photos album link (photos.app.goo.gl/... or photos.google.com/share/...). */
    var albumUrl: String?
        get() = json.optString("albumUrl").ifBlank { null }
        set(v) {
            json.put("albumUrl", v?.trim() ?: "")
            save()
        }

    /** Where the weather is for. Defaults to Buenos Aires; change it from the launcher menu. */
    val weatherPlace: Place
        get() = Place(
            json.optDouble("weatherLat", -34.6037),
            json.optDouble("weatherLon", -58.3816),
            json.optString("weatherCity").ifBlank { "Buenos Aires" },
        )

    fun setWeatherPlace(p: Place) {
        json.put("weatherLat", p.lat)
        json.put("weatherLon", p.lon)
        json.put("weatherCity", p.name)
        save()
    }

    val photoIntervalSec: Int get() = json.optInt("photoIntervalSec", 30).coerceAtLeast(5)
    val idleMinutes: Int get() = json.optInt("idleMinutes", 2).coerceAtLeast(1)

    private fun obj(name: String): JSONObject =
        json.optJSONObject(name) ?: JSONObject().also { json.put(name, it) }

    fun inputName(id: String): String? = obj("inputNames").optString(id).ifBlank { null }

    fun setInputName(id: String, name: String?) {
        if (name.isNullOrBlank()) obj("inputNames").remove(id) else obj("inputNames").put(id, name.trim())
        save()
    }

    /** Category chosen by hand for an app (AppCategory.key), or null for automatic. */
    fun appCategory(pkg: String): String? = obj("appCategory").optString(pkg).ifBlank { null }

    fun setAppCategory(pkg: String, key: String?) {
        if (key == null) obj("appCategory").remove(pkg) else obj("appCategory").put(pkg, key)
        save()
    }

    /** "auto" (what the TV reports), "on" (always shown as active) or "off" (always dimmed). */
    fun inputMode(id: String): String = obj("inputMode").optString(id, "auto")

    fun setInputMode(id: String, mode: String) {
        obj("inputMode").put(id, mode)
        save()
    }

    fun list(name: String): List<String> {
        val a = json.optJSONArray(name) ?: return emptyList()
        return (0 until a.length()).map { a.getString(it) }
    }

    fun setList(name: String, values: List<String>) {
        json.put(name, JSONArray(values.distinct()))
        save()
    }

    fun toggleIn(name: String, value: String) {
        val l = list(name)
        setList(name, if (value in l) l - value else l + value)
    }

    companion object {
        const val HIDDEN_INPUTS = "hiddenInputs"
        const val HIDDEN_APPS = "hiddenApps"
        const val FAVORITE_APPS = "favoriteApps"
    }
}
