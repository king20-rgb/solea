package com.ethan.iptv

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TreeMap

/** Résultat de la connexion : infos du compte + catégories (les contenus se chargent catégorie par catégorie). */
class XLogin(
    val info: String,
    val expiry: String,
    val live: List<Cat>,
    val vod: List<Cat>,
    val series: List<Cat>
)

/**
 * Client de l'API Xtream Codes (celle qu'utilisent IPTV Smarters & co).
 * Pensé pour les très gros catalogues (des centaines de milliers de titres) :
 * rien n'est chargé en entier, tout passe par les catégories ou par une lecture en flux.
 */
class Xtream(rawUrl: String, private val user: String, private val pass: String, private val forceTs: Boolean) {

    val base: String = normalize(rawUrl)
    private val q = "username=${URLEncoder.encode(user, "UTF-8")}&password=${URLEncoder.encode(pass, "UTF-8")}"
    private val api = "$base/player_api.php?$q"
    private var ext = "m3u8"
    private var tz: java.util.TimeZone = java.util.TimeZone.getDefault()
    private val catNames = HashMap<String, String>()   // "kind:id" -> nom
    private val rawCats = HashMap<String, String>()    // "kind:id" -> nom brut du fournisseur
    // écrit à la connexion sur un fil, relu depuis les fils qui ouvrent une catégorie : sans
    // @Volatile, le verrou de `rubric()` ne protège rien — un fil pourrait voir une carte encore
    // à moitié construite et afficher une rubrique vide.
    @Volatile
    private var rubricCache: Map<String, List<Item>>? = null
    private val RUB = "rub:"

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

        /** Séries : « Grimm (2011) (US) » → « Grimm (2011) » (le pays de production n'est pas la langue). */
        private val ORIGIN = Regex("\\s*\\([A-Z]{2}\\)\\s*$")

        private val FIELDS = setOf(
            "name", "num", "stream_icon", "cover", "epg_channel_id", "category_id", "stream_id", "series_id",
            "container_extension", "rating", "year", "releaseDate", "release_date", "is_adult",
            "tv_archive", "tv_archive_duration"
        )
    }

    private fun categories(kind: Int, action: String): List<Cat> {
        val out = ArrayList<Cat>()
        Net.readArray("$api&action=$action", setOf("category_id", "category_name")) {
            val raw = it["category_name"] ?: ""
            if (Names.ADULT.containsMatchIn(raw)) return@readArray     // contenu adulte : jamais affiché
            val c = Cat(it["category_id"] ?: "", Names.category(raw))
            catNames["$kind:${c.id}"] = c.name
            rawCats["$kind:${c.id}"] = raw
            out += c
        }
        // deux catégories peuvent avoir le même nom une fois nettoyées : on les distingue
        val seen = HashMap<String, Int>()
        return out.map { c ->
            val n = (seen[c.name] ?: 0) + 1
            seen[c.name] = n
            if (n == 1) c else Cat(c.id, "${c.name} ($n)").also { catNames["$kind:${c.id}"] = it.name }
        }
    }

    private fun year(m: Map<String, String>): String =
        (m["year"] ?: m["releaseDate"] ?: m["release_date"] ?: "").take(4).takeIf { it.length == 4 && it.all(Char::isDigit) } ?: ""

    private fun rating(m: Map<String, String>): String {
        val r = (m["rating"] ?: "").replace(',', '.').toDoubleOrNull() ?: return ""
        return if (r <= 0.0) "" else String.format(Locale.US, "%.1f", r)
    }

    private fun group(kind: Int, m: Map<String, String>, fallback: String) =
        catNames["$kind:${m["category_id"]}"] ?: fallback

    private fun toItem(kind: Int, m: Map<String, String>): Item? {
        val adult = m["is_adult"] == "1"
        if (adult || Names.ADULT.containsMatchIn(m["name"] ?: "")) return null     // contenu adulte : jamais affiché
        if ((kind == LIVE || kind == MOVIE) && catNames["$kind:${m["category_id"]}"] == null && m["category_id"] != null &&
            catNames.keys.any { it.startsWith("$kind:") }) return null            // appartient à une catégorie adulte retirée
        if (kind == LIVE && Rubrics.isSep(m["name"] ?: "")) return null            // lignes « #### TITRE #### » du fournisseur
        return when (kind) {
            LIVE -> {
                val id = m["stream_id"] ?: return null
                Item(LIVE, id, Names.channel(m["name"] ?: id), m["stream_icon"] ?: "", group(LIVE, m, "Chaînes"),
                    "$base/live/$user/$pass/$id.$ext", m["epg_channel_id"] ?: "", "", "",
                    m["num"]?.toIntOrNull() ?: 0, adult,
                    if (m["tv_archive"] == "1") (m["tv_archive_duration"]?.toIntOrNull() ?: 1).coerceAtLeast(1) else 0)
            }
            MOVIE -> {
                val id = m["stream_id"] ?: return null
                Item(MOVIE, id, Names.channel(m["name"] ?: id), m["stream_icon"] ?: "", group(MOVIE, m, "Films"),
                    "$base/movie/$user/$pass/$id.${m["container_extension"] ?: "mp4"}", "", rating(m), year(m), 0, adult)
            }
            else -> {
                val id = m["series_id"] ?: return null
                // `host` : une série n'a pas d'adresse à ce stade, et sans lui sa clé de favori
                // serait la même chez deux fournisseurs qui numérotent tous deux à partir de 1
                Item(SERIES, id, Names.channel(m["name"] ?: id).replace(ORIGIN, "").ifBlank { m["name"] ?: id }, m["cover"] ?: "", group(SERIES, m, "Séries"), "", "",
                    rating(m), year(m), 0, adult, host = hostOf(base))
            }
        }
    }

    private fun action(kind: Int) = when (kind) {
        LIVE -> "get_live_streams"
        MOVIE -> "get_vod_streams"
        else -> "get_series"
    }

    /** Vérifie le compte et charge seulement les catégories (quelques dizaines de Ko). */
    fun login(): XLogin {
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

        auth.optJSONObject("server_info")?.optString("timezone")?.takeIf { it.isNotEmpty() }?.let { tz = java.util.TimeZone.getTimeZone(it) }
        val formats = ui.optJSONArray("allowed_output_formats")?.toString() ?: ""
        ext = if (!forceTs && (formats.isEmpty() || formats.contains("m3u8"))) "m3u8" else "ts"
        val exp = ui.optString("exp_date", "").toLongOrNull()
        val expiry = if (exp != null && exp > 0)
            SimpleDateFormat("dd/MM/yyyy à HH:mm", Locale.FRANCE).format(Date(exp * 1000)) else ""
        val maxC = ui.optString("max_connections", "")
        val live = withRubrics(categories(LIVE, "get_live_categories"))
        val vod = try { categories(MOVIE, "get_vod_categories") } catch (e: Exception) { android.util.Log.e("SoleaTest", "vodCategoriesFailed $e"); emptyList() }
        val ser = try { categories(SERIES, "get_series_categories") } catch (e: Exception) { android.util.Log.e("SoleaTest", "seriesCategoriesFailed $e"); emptyList() }
        val info = listOfNotNull(
            "Utilisateur : $user",
            "Statut : ${st.ifEmpty { "Active" }}" + if (ui.optString("is_trial") == "1") " (essai)" else "",
            if (expiry.isNotEmpty()) "Expire le $expiry" else "Pas de date d'expiration",
            maxC.takeIf { it.isNotEmpty() }?.let { "Écrans simultanés : $it" },
            "Catégories : ${live.size} TV · ${vod.size} films · ${ser.size} séries",
            "Serveur : $base"
        ).joinToString("\n")
        return XLogin(info, expiry, live, vod, ser)
    }

    /**
     * Les catégories françaises du fournisseur (« Général HD/4K », « France VIP RAW », « PPV »…) mélangent tout :
     * on les remplace par des rubriques propres (Généralistes, Info, Sport, Matchs & événements…).
     */
    private fun withRubrics(cats: List<Cat>): List<Cat> {
        val src = cats.filter { Rubrics.isSource(rawCats["$LIVE:${it.id}"] ?: "") }
        if (src.isEmpty()) return cats
        val ids = src.map { it.id }
        val at = cats.indexOf(src.first())
        // on classe tout de suite : seules les rubriques qui contiennent des chaînes sont affichées
        val all = try { buildRubrics(ids) } catch (e: Exception) { return cats }
        rubricCache = all
        val rubs = Rubrics.ORDER.filter { all[it].orEmpty().isNotEmpty() }
            .map { Cat("$RUB$it:${ids.joinToString(",")}", "FR · $it") }
        val rest = cats.filter { it !in src }
        val pos = (at - cats.subList(0, at).count { it in src }).coerceIn(0, rest.size)
        return rest.subList(0, pos) + rubs + rest.subList(pos, rest.size)
    }

    private fun buildRubrics(ids: List<String>): Map<String, List<Item>> {
        val b = Rubrics.Builder()
        for (id in ids) {
            val sn = Rubrics.sourceNorm(rawCats["$LIVE:$id"] ?: "") ?: continue
            Net.readArray("$api&action=get_live_streams&category_id=$id", FIELDS) { m ->
                if (m["category_id"] == null || m["category_id"] == id) {
                    toItem(LIVE, m)?.let { b.add(m["name"] ?: "", it, sn) }
                }
            }
        }
        return b.result()
    }

    /** Résumé du classement (journal de test) : « Généralistes:3,Info:2… ». */
    fun rubricSummary(): String = Rubrics.ORDER.mapNotNull { r -> rubricCache?.get(r)?.takeIf { it.isNotEmpty() }?.let { "$r:${it.size}" } }.joinToString(",")

    private fun rubric(catId: String): List<Item> {
        val rub = catId.removePrefix(RUB).substringBefore(':')
        val all = rubricCache ?: synchronized(this) {
            rubricCache ?: buildRubrics(catId.substringAfter(':').substringAfter(':').split(',')).also { rubricCache = it }
        }
        return all[rub].orEmpty()
    }

    /** Contenu d'une catégorie. */
    fun streams(kind: Int, catId: String): List<Item> {
        if (catId.startsWith(RUB)) return rubric(catId)
        val out = ArrayList<Item>()
        Net.readArray("$api&action=${action(kind)}&category_id=${URLEncoder.encode(catId, "UTF-8")}", FIELDS) { m ->
            // certains serveurs ignorent category_id : on filtre aussi de notre côté
            if (m["category_id"] == null || m["category_id"] == catId) toItem(kind, m)?.let { out += it }
        }
        return out
    }

    /**
     * Toutes les chaînes du compte, toutes catégories confondues.
     * En Xtream rien n'est chargé tant qu'on n'ouvre pas une catégorie : sans cette liste,
     * le zapping par numéro, les rappels du guide et la bascule de qualité n'ont rien à chercher.
     */
    fun allLive(max: Int = 20000): List<Item> {
        val out = ArrayList<Item>()
        try {
            Net.readArray("$api&action=get_live_streams", FIELDS) { m ->
                if (out.size >= max) throw StopReading   // inutile de lire 100 000 chaînes pour rien
                toItem(LIVE, m)?.let { out += it }
            }
        } catch (e: Exception) {
            if (e !== StopReading) throw e
        }
        // le num du panel n'est pas fiable (souvent renuméroté par catégorie) : on impose le nôtre
        out.forEachIndexed { i, c -> c.num = i + 1 }
        return out
    }

    private object StopReading : RuntimeException(null, null, false, false)

    /** Recherche dans tout le catalogue, lu en flux sans le garder en mémoire. */
    fun search(kind: Int, query: String, max: Int = 150): List<Item> {
        val out = ArrayList<Item>()
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        try {
            Net.readArray("$api&action=${action(kind)}", FIELDS) { m ->
                if (out.size >= max) throw StopReading   // inutile de lire la suite du catalogue
                val n = (m["name"] ?: "").lowercase()
                if (words.all { n.contains(it) }) toItem(kind, m)?.let { out += it }
            }
        } catch (e: Exception) {
            if (e !== StopReading) throw e
        }
        return out
    }

    /** Guide TV court d'une chaîne (programme en cours + suivants), sans télécharger le XMLTV géant. */
    fun shortEpg(streamId: String): List<Prog> = epg("$api&action=get_short_epg&stream_id=$streamId&limit=8")

    /** Guide complet d'une chaîne avec replay (programmes passés inclus). */
    fun fullEpg(streamId: String): List<Prog> =
        epg("$api&action=get_simple_data_table&stream_id=$streamId").ifEmpty { shortEpg(streamId) }

    /** Lien de replay d'un programme passé (format Xtream « timeshift », heure du serveur). */
    fun replayUrl(streamId: String, start: Long, stop: Long): String {
        val f = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = tz }
        val minutes = ((stop - start) / 60_000L).coerceAtLeast(1)
        return "$base/timeshift/$user/$pass/$minutes/${f.format(Date(start))}/$streamId.ts"
    }

    private fun epg(url: String): List<Prog> = try {
        val o = JSONObject(Net.text(url))
        val arr = o.optJSONArray("epg_listings") ?: JSONArray()
        val dec = { s: String ->
            try { String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8) } catch (e: Exception) { s }
        }
        (0 until arr.length()).mapNotNull { i ->
            val e = arr.optJSONObject(i) ?: return@mapNotNull null
            val start = e.optString("start_timestamp").toLongOrNull() ?: return@mapNotNull null
            val stop = e.optString("stop_timestamp").toLongOrNull() ?: return@mapNotNull null
            Prog(start * 1000, stop * 1000, dec(e.optString("title")), dec(e.optString("description")))
        }.sortedBy { it.start }
    } catch (e: Exception) {
        emptyList()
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
                // duration_secs est tantôt dans « info », tantôt à la racine de l'épisode
                val secs = (info?.optInt("duration_secs", 0) ?: 0).takeIf { it > 0 } ?: e.optInt("duration_secs", 0)
                out.getOrPut(s) { ArrayList() } += Episode(
                    eid, s, e.optInt("episode_num", i + 1), e.optString("title"),
                    "$base/series/$user/$pass/$eid.${e.optString("container_extension", "mp4")}",
                    info?.optString("movie_image") ?: "",
                    info?.optString("duration") ?: "",
                    secs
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
