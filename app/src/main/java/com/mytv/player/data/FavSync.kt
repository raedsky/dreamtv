package com.mytv.player.data

import com.google.gson.Gson
import com.mytv.player.App
import com.mytv.player.PanelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder

/**
 * مزامنة المفضلة والقروبات مع اللوحة، مربوطة بحساب Xtream + الملف الشخصي.
 * لو غيّر العميل الجهاز ودخل بنفس الحساب، ترجع له مفضلته.
 */
object FavSync {
    private val gson = Gson()
    private data class Remote(val ok: Boolean = false, val data: GroupStore.Snapshot? = null, val updated: Long = 0)
    @Volatile private var lastRun = 0L

    private fun url(): String? {
        if (!PanelConfig.enabled) return null
        val p = App.instance.prefs.profile ?: return null
        val (server, user, pass) = when {
            p.kind == Profile.XTREAM && p.server.isNotBlank() -> Triple(p.server, p.username, p.password)
            p.kind == Profile.M3U -> xtreamFromM3u(p.m3uUrl) ?: return null
            else -> return null
        }
        if (user.isBlank()) return null
        val (mac, key) = Panel.deviceIds(App.instance)
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        return PanelConfig.API_URL + (if ('?' in PanelConfig.API_URL) "&" else "?") +
            "act=favs&key=${e(PanelConfig.API_KEY)}&mac=${e(mac)}&dkey=${e(key)}" +
            "&xs=${e(server)}&xu=${e(user)}&xp=${e(pass)}&prof=${e(Profiles.current().id)}" +
            (if (PanelConfig.RESELLER.isNotBlank()) "&r=${e(PanelConfig.RESELLER)}" else "")
    }

    /** [force] = بدون انتظار (مثلاً بعد تغيير الملف) */
    suspend fun run(force: Boolean = false) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!force && now - lastRun < 2 * 60_000L) return@withContext
        lastRun = now
        val u = url() ?: return@withContext
        val g = App.instance.groups
        runCatching {
            val remote = App.http.newCall(Request.Builder().url(u).build()).execute().use {
                if (!it.isSuccessful) return@runCatching
                gson.fromJson(it.body?.string(), Remote::class.java)
            } ?: return@runCatching
            val local = g.rev
            if (remote.data != null && remote.updated > local) {
                g.import(remote.data, remote.updated)
            } else if (local > remote.updated) {
                val body = gson.toJson(mapOf("updated" to local, "data" to g.export()))
                App.http.newCall(Request.Builder().url(u)
                    .post(body.toRequestBody("application/json".toMediaType())).build()).execute().close()
            }
        }
    }
}
