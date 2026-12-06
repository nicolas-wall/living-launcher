package ar.living.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable

data class AppItem(
    val pkg: String,
    val label: String,
    val banner: Drawable?,
    val icon: Drawable?,
    val intent: Intent,
    val favorite: Boolean,
    val category: AppCategory,
) {
    val isSettingsTile get() = pkg == SETTINGS_TILE

    companion object {
        const val SETTINGS_TILE = "__settings__"
    }
}

/** App groups shown as tabs above the carousel. */
enum class AppCategory(val key: String, val label: String) {
    VIDEO("video", "Video"),
    MUSIC("musica", "Música"),
    GAMES("juegos", "Juegos"),
    OTHER("otras", "Otras"),
    SYSTEM("sistema", "Sistema");

    companion object {
        fun of(key: String?) = values().firstOrNull { it.key == key }
    }
}

object Apps {

    /** Apps whose category Android doesn't report, or reports wrong. */
    private val KNOWN = mapOf(
        "com.netflix.ninja" to AppCategory.VIDEO,
        "com.disney.disneyplus" to AppCategory.VIDEO,
        "com.google.android.youtube.tv" to AppCategory.VIDEO,
        "ar.com.flow.androidtv" to AppCategory.VIDEO,
        "com.dazn" to AppCategory.VIDEO,
        "com.amazon.amazonvideo.livingroom" to AppCategory.VIDEO,
        "com.hbo.hbonow" to AppCategory.VIDEO,
        "com.wbd.stream" to AppCategory.VIDEO,
        "com.cbs.ott" to AppCategory.VIDEO,
        "com.google.android.youtube.tvmusic" to AppCategory.MUSIC,
        "com.spotify.tv.android" to AppCategory.MUSIC,
        // Settings, TV manual/help, TV tuner, media player, store, other launchers.
        "com.android.tv.settings" to AppCategory.SYSTEM,
        "org.droidtv.eum" to AppCategory.SYSTEM,
        "com.tpv.xmic.ots.cms.client" to AppCategory.SYSTEM,
        "com.mediatek.wwtv.tvcenter" to AppCategory.SYSTEM,
        "com.mediatek.wwtv.mediaplayer" to AppCategory.SYSTEM,
        "com.android.vending" to AppCategory.SYSTEM,
        "com.spocky.projengmenu" to AppCategory.SYSTEM,
    )

    private fun categoryOf(pkg: String, ai: ApplicationInfo, cfg: Config): AppCategory {
        AppCategory.of(cfg.appCategory(pkg))?.let { return it }
        KNOWN[pkg]?.let { return it }
        if (ai.category == ApplicationInfo.CATEGORY_GAME) return AppCategory.GAMES
        @Suppress("DEPRECATION")
        if (ai.flags and ApplicationInfo.FLAG_IS_GAME != 0) return AppCategory.GAMES
        return when (ai.category) {
            ApplicationInfo.CATEGORY_VIDEO, ApplicationInfo.CATEGORY_IMAGE -> AppCategory.VIDEO
            ApplicationInfo.CATEGORY_AUDIO -> AppCategory.MUSIC
            else -> if (ai.flags and ApplicationInfo.FLAG_SYSTEM != 0 &&
                ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0
            ) AppCategory.SYSTEM else AppCategory.OTHER
        }
    }

    fun list(ctx: Context, cfg: Config, includeHidden: Boolean = false): List<AppItem> {
        val pm = ctx.packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val hidden = cfg.list(Config.HIDDEN_APPS).toSet()
        val favorites = cfg.list(Config.FAVORITE_APPS)

        val apps = pm.queryIntentActivities(query, 0)
            .filter { it.activityInfo.packageName != ctx.packageName }
            .filter { includeHidden || it.activityInfo.packageName !in hidden }
            .distinctBy { it.activityInfo.packageName }
            .map { ri ->
                val ai = ri.activityInfo
                val launch = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                    .setClassName(ai.packageName, ai.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                AppItem(
                    pkg = ai.packageName,
                    label = ri.loadLabel(pm).toString(),
                    banner = ai.loadBanner(pm) ?: ai.applicationInfo.loadBanner(pm),
                    icon = ri.loadIcon(pm),
                    intent = launch,
                    favorite = ai.packageName in favorites,
                    category = categoryOf(ai.packageName, ai.applicationInfo, cfg),
                )
            }

        return apps.sortedWith(
            compareBy<AppItem>(
                { favorites.indexOf(it.pkg).let { i -> if (i < 0) Int.MAX_VALUE else i } },
                { it.label.lowercase() },
            )
        )
    }
}
