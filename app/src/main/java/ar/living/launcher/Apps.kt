package ar.living.launcher

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable

data class AppItem(
    val pkg: String,
    val label: String,
    val banner: Drawable?,
    val icon: Drawable?,
    val intent: Intent,
    val favorite: Boolean,
) {
    val isSettingsTile get() = pkg == SETTINGS_TILE

    companion object {
        const val SETTINGS_TILE = "__settings__"
    }
}

object Apps {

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
