package com.ethan.iptv

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TreeMap

/** Client de l'API Xtream Codes (celle qu'utilisent IPTV Smarters & co). */
class Xtream(rawUrl: String, private val user: String, private val pass: String, private val forceTs: Boolean) {

    val base: String = normalize(rawUrl)
    private val q = "username=${URLEncoder.encode(user, "UTF-8")}&password=${URLEncoder.encode(pass, "UTF-8")}"
    private val api = "$base/player_api.php?$q"

    companion object {
        fun normalize(raw: String): String {
            var s = raw.trim()
            if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://$s"
            for (cut in listOf("/player_api.php", "/get.php", "/xmltv.php", "/c/")) {
                val i = s.indexOf(cut, ignoreCase = true)
                if (i > 0) s = s.substring(0, i)
            }
            return s.trimEnd('/')
        }
    }

    private fun categories(action: String): Map<String, String> {
        val out = HashMap<String, String>()
        Net.readArray("$api&action=$action", setOf("category_id", "category_name")) {
            out[it["category_id"] ?: ""] = it["category_name"] ?: ""
        }
        return out
    }

    private fun year(m: Map<String, String>): String =
        (m["year"] ?: m["releaseDate"] ?: m["release_date"] ?: "").take(4).takeIf { it.all(Char::isDigit) } ?: ""

    private fun rating(m: Map<String, String>): String {
        val r = (m["rating"] ?: "").replace(',', '.').toDoubleOrNull() ?: return ""
        return if (r <= 0.0) "" else String.format(Locale.US, "%.1f", r)
    }

    /** Vérifie le compte puis charge chaînes, films et séries. */
    fun login(): Playlist {
        val auth = try {
            JSONObject(Net.text(api))
        } catch (e: Exception) {
            throw Exception("serveur injoignable ou URL incorrecte")
        }
        val ui = auth.optJSONObject("user_info")
            ?: throw Exception("ce serveur ne répond pas comme un serveur Xtream Codes")
        if (ui.optInt("auth", 0) != 1) throw Exception("nom d'utilisateur ou mot de passe incorrect")
        val st = ui.optString("status", "")
        if (st.isNotEmpty() && !st.equals("Active", true)) throw Exception("compte $st")

        val formats = ui.optJSONArray("allowed_output_formats")?.toString() ?: ""
        val ext = if (!forceTs && (formats.isEmpty() || formats.contains("m3u8"))) "m3u8" else "ts"
        val exp = ui.optString("exp_date", "").toLongOrNull()
        val expiry = if (exp != null && exp > 0)
            SimpleDateFormat("dd/MM/yyyy", Locale.FRANCE).format(Date(exp * 1000)) else ""
        val maxC = ui.optString("max_connections", "")
        val info = listOfNotNull(
            "Utilisateur : $user",
            "Statut : ${st.ifEmpty { "Active" }}",
            if (expiry.isNotEmpty()) "Expire le $expiry" else "Pas de date d'expiration",
            maxC.takeIf { it.isNotEmpty() }?.let { "Écrans simultanés : $it" },
            "Serveur : $base"
        ).joinToString("\n")

        val out = ArrayList<Item>()
        val fields = setOf(
            "name", "stream_icon", "cover", "epg_channel_id", "category_id", "stream_id", "series_id",
            "container_extension", "rating", "year", "releaseDate", "release_date"
        )

        val liveCats = categories("get_live_categories")
        Net.readArray("$api&action=get_live_streams", fields) {
            val id = it["stream_id"] ?: return@readArray
            out += Item(LIVE, id, it["name"] ?: id, it["stream_icon"] ?: "",
                liveCats[it["category_id"]] ?: "Autres", "$base/live/$user/$pass/$id.$ext", it["epg_channel_id"] ?: "")
        }
        try {
            val vodCats = categories("get_vod_categories")
            Net.readArray("$api&action=get_vod_streams", fields) {
                val id = it["stream_id"] ?: return@readArray
                out += Item(MOVIE, id, it["name"] ?: id, it["stream_icon"] ?: "",
                    vodCats[it["category_id"]] ?: "Films",
                    "$base/movie/$user/$pass/$id.${it["container_extension"] ?: "mp4"}",
                    "", rating(it), year(it))
            }
        } catch (e: Exception) { /* pas de films sur ce serveur */ }
        try {
            val serCats = categories("get_series_categories")
            Net.readArray("$api&action=get_series", fields) {
                val id = it["series_id"] ?: return@readArray
                out += Item(SERIES, id, it["name"] ?: id, it["cover"] ?: "",
                    serCats[it["category_id"]] ?: "Séries", "", "", rating(it), year(it))
            }
        } catch (e: Exception) { /* pas de séries sur ce serveur */ }

        return Playlist(out, "$base/xmltv.php?$q", info, expiry)
    }

    /** Détails d'un film : résumé, durée, genre, image de fond. */
    fun vodInfo(id: String): JSONObject? = try {
        JSONObject(Net.text("$api&action=get_vod_info&vod_id=$id")).optJSONObject("info")
    } catch (e: Exception) {
        null
    }

    /** Détails d'une série : infos + épisodes rangés par saison. */
    fun seriesInfo(id: String): Pair<JSONObject?, Map<Int, List<Episode>>> {
        val o = try {
            JSONObject(Net.text("$api&action=get_series_info&series_id=$id"))
        } catch (e: Exception) {
            return null to emptyMap()
        }
        val out = TreeMap<Int, MutableList<Episode>>()
        fun add(arr: JSONArray) {
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                val eid = e.optString("id")
                if (eid.isEmpty()) continue
                val s = e.optInt("season", 1)
                val info = e.optJSONObject("info")
                out.getOrPut(s) { ArrayList() } += Episode(
                    eid, s, e.optInt("episode_num", i + 1), e.optString("title"),
                    "$base/series/$user/$pass/$eid.${e.optString("container_extension", "mp4")}",
                    info?.optString("movie_image") ?: "",
                    info?.optString("duration") ?: ""
                )
            }
        }
        when (val eps = o.opt("episodes")) {
            is JSONObject -> eps.keys().forEach { k -> eps.optJSONArray(k)?.let { add(it) } }
            is JSONArray -> for (i in 0 until eps.length()) eps.optJSONArray(i)?.let { add(it) }
        }
        out.values.forEach { list -> list.sortBy { it.num } }
        return o.optJSONObject("info") to out
    }
}
