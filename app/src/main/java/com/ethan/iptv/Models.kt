package com.ethan.iptv

import android.content.Context
import android.util.AttributeSet
import android.util.Xml
import android.widget.FrameLayout
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream

/** Hôte d'une adresse de flux (« http://serveur.com:8080/live/… » → « serveur.com »). */
private val HOST = Regex("^[a-zA-Z]+://([^/:]+)")

/** L'hôte d'une adresse, ou "" si elle n'en contient pas. HOST reste privé : voici la porte. */
fun hostOf(url: String): String = HOST.find(url)?.groupValues?.get(1).orEmpty()

const val LIVE = 0
const val MOVIE = 1
const val SERIES = 2

/** Une chaîne, un film, une série ou un épisode. */
data class Item(
    val kind: Int,
    val id: String,
    val name: String,
    val logo: String,
    val group: String,
    val url: String,
    val tvgId: String = "",
    val rating: String = "",
    val year: String = "",
    var num: Int = 0,
    val adult: Boolean = false,
    /** Replay disponible sur la chaîne (nombre de jours), 0 si aucun. */
    val archive: Int = 0,
    /** Identifiant à utiliser pour le guide des programmes (une autre version de la même chaîne peut l'avoir). */
    val epgSid: String = "",
    /**
     * Hôte du fournisseur, pour les contenus dont l'adresse ne le contient pas.
     * Les séries Xtream naissent avec `url = ""` (leurs épisodes n'arrivent qu'après) : sans ce
     * champ, leur favKey retombait sur « 2:123 » et le series_id 42 de deux fournisseurs donnait
     * la même clé, donc les mêmes favoris.
     */
    val host: String = ""
) {
    /** Clé utilisée pour relier une chaîne au guide TV (XMLTV). */
    val key: String get() = tvgId.ifEmpty { name }.lowercase()

    /**
     * Clé stable pour les favoris et l'historique. L'hôte en fait partie, pour exactement la même
     * raison que dans pkey : deux fournisseurs numérotent tous les deux à partir de 1, et sans lui
     * les favoris et les récents d'une playlist contaminaient ceux de l'autre.
     * Sans identifiant (M3U), c'est l'adresse qui sert de clé : elle contient déjà l'hôte.
     */
    val favKey: String get() {
        if (id.isEmpty()) return "$kind:$url"
        // l'adresse d'abord, le champ `host` en repli : une série n'a pas encore d'adresse
        val hote = hostOf(url).ifEmpty { host }
        return if (hote.isEmpty()) "$kind:$id" else "$kind:$hote:$id"
    }

    fun toJson(): JSONObject = JSONObject()
        .put("kind", kind).put("id", id).put("name", name).put("logo", logo)
        .put("group", group).put("url", url).put("tvg", tvgId).put("rating", rating)
        .put("year", year).put("num", num).put("adult", adult).put("archive", archive)
        .put("epgSid", epgSid).put("host", host)

    companion object {
        fun from(o: JSONObject) = Item(
            o.optInt("kind"), o.optString("id"), o.optString("name"), o.optString("logo"),
            o.optString("group"), o.optString("url"), o.optString("tvg"), o.optString("rating"),
            o.optString("year"), o.optInt("num"), o.optBoolean("adult"), o.optInt("archive"),
            o.optString("epgSid"), o.optString("host")
        )
    }
}

data class Episode(
    val id: String,
    val season: Int,
    val num: Int,
    val title: String,
    val url: String,
    val image: String,
    /** Durée telle que le panel l'écrit (« 00:42:13 »), affichée sur la vignette de l'épisode. */
    val duration: String,
    /** La même durée en secondes quand le panel la donne (0 sinon) : un entier ne s'interprète pas. */
    val durationSecs: Int = 0
)

/** Une catégorie (id côté serveur + nom affiché). */
data class Cat(val id: String, val name: String)

data class Prog(val start: Long, val stop: Long, val title: String, val desc: String)

class Playlist(
    val items: List<Item>,
    val epgUrl: String,
    val info: String = "",
    val expiry: String = ""
)

/** Une playlist enregistrée : compte Xtream Codes (utilisateur + mot de passe + serveur) ou simple lien M3U. */
data class Profile(
    val name: String,
    val xtream: Boolean,
    val user: String,
    val pass: String,
    val url: String,
    val epg: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("xtream", xtream).put("user", user)
        .put("pass", pass).put("url", url).put("epg", epg)

    companion object {
        fun from(o: JSONObject) = Profile(
            o.optString("name"), o.optBoolean("xtream"), o.optString("user"),
            o.optString("pass"), o.optString("url"), o.optString("epg")
        )
    }
}

// ======================= Noms propres =======================

object Names {
    /** Catégories et contenus adultes : jamais affichés dans Soléa. */
    val ADULT = Regex("adult|xxx|\\+18|18\\+|porn|erot|sexy|for adults", RegexOption.IGNORE_CASE)

    private val PREFIX = Regex("^\\s*[\\[(]?([A-Za-z0-9+&][A-Za-z0-9+&-]{0,8})[\\])]?\\s*[:|]\\s*")
    private val SPACES = Regex("\\s{2,}")
    /** « FR - Anora (2024) » : code pays suivi d'un tiret (films et séries de ce fournisseur). */
    private val DASHPREFIX = Regex("^\\s*([A-Z]{2,3})\\s+-\\s+")
    private val COUNTRY_WORDS = mapOf(
        "FRANCE" to "FR", "FRENCH" to "FR", "GERMANY" to "DE", "DEUTSCHLAND" to "DE", "ESPAÑA" to "ES", "SPAIN" to "ES",
        "ITALY" to "IT", "ITALIA" to "IT", "BELGIUM" to "BE", "NETHERLANDS" to "NL", "PORTUGAL" to "PT", "TURKISH" to "TR",
        "TURKEY" to "TR", "GREECE" to "GR", "POLAND" to "PL", "ROMANIAN" to "RO", "ENGLISH" to "EN", "QUÉBEC" to "QC",
        "SWEDEN" to "SE", "NORSK" to "NO", "DANSK" to "DK", "SUOMI" to "FI", "INDIA" to "IN", "HINDI" to "IN",
        "PAKISTAN" to "PK", "PHILIPPINES" to "PH", "ARABIC" to "AR", "RUSSIA" to "RU", "BRAZIL" to "BR"
    )
    private val TAGS = Regex(
        "^((8K|4K|FHD|UHD|HD)\\s*)?EXCLUSIVE$|^ALL$|^\\(?\\d{4}-\\d{2}-\\d{2}.*|^\\d{1,2}:\\d{2}.*|^(MON|TUE|WED|THU|FRI|SAT|SUN)\\s+\\d.*",
        RegexOption.IGNORE_CASE
    )
    private val STATE = Regex("^(LIVE|NEXT|END|ENDED|UPCOMING|SOON|REPLAY)$", RegexOption.IGNORE_CASE)
    private val PAREN = Regex("\\(([^()]*[A-Za-z][^()]*)\\)")
    private val DATEP = Regex("\\(\\d{4}-\\d{2}-\\d{2}[^)]*\\)")
    private val BALL = Regex("(?<=[A-Za-z])⚽(?=[A-Za-z])")
    private val WORDPART = Regex("[^/\\-]+")
    private val KEEP = setOf(
        "DAZN", "ESPN", "HEVC", "UEFA", "FIFA", "WNBA", "NCAA", "CNBC", "MSNBC", "RTBF", "TVNZ", "SSPORT", "ARTE",
        "NHK", "MBC", "OSN", "BBC", "ITV", "RAI", "RTL", "NOS", "NPO", "ORF", "SRF", "TSN", "TVE", "DSTV", "HBO",
        "AMC", "CNN", "FOX", "NBC", "CBS", "ABC", "TLC", "MTV", "VH1", "EPL", "MLS", "NBA", "NFL", "NHL", "MLB",
        "WWE", "UFC", "PPV", "VIP", "TNT", "TF1", "LCI", "RMC", "BFM", "TMC", "TFX", "CMT", "ZDF", "ARD", "SVT",
        "DR1", "TV2", "TV3", "TV4", "SKY"
    )
    private val MAP = mapOf("BEIN" to "beIN", "DISCOVERY+" to "Discovery+", "CANAL+" to "Canal+", "PARAMOUNT+" to "Paramount+")
    private val SMALL = setOf("AND", "THE", "OF", "DE", "DU", "DES", "LA", "LE", "LES", "ET", "EN", "AU", "Y", "DEL", "DI", "X", "V", "VS")

    /** Retire symboles décoratifs, exposants (ᴴᴰ ᴿᴬᵂ…) et émojis. */
    private fun stripSymbols(raw: String): String {
        val s = BALL.replace(raw, "O")          // « SP⚽RTS » → « SPORTS »
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val t = Character.getType(cp)
            val drop = t == Character.OTHER_SYMBOL.toInt() || t == Character.MODIFIER_LETTER.toInt() ||
                t == Character.MODIFIER_SYMBOL.toInt() || t == Character.SURROGATE.toInt() ||
                cp in 0x1D00..0x1DBF || cp in 0x2070..0x209F
            if (drop) sb.append(' ') else sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    /** Majuscules adoucies, en gardant les sigles et marques connus. */
    private fun soften(s: String): String {
        if (s.any { it.isLowerCase() }) return s
        return s.split(' ').mapIndexed { i, w ->
            val u = w.uppercase()
            when {
                u in MAP -> MAP.getValue(u)
                u in KEEP -> u
                i > 0 && u in SMALL -> w.lowercase()
                w.length <= 2 || w.any { it.isDigit() } || w.contains('+') || w.startsWith("(") -> w
                else -> WORDPART.replace(w) { m -> m.value.lowercase().replaceFirstChar { it.uppercase() } }
            }
        }.joinToString(" ")
    }

    private fun simple(raw: String): String {
        val s = DATEP.replace(DASHPREFIX.replaceFirst(PREFIX.replaceFirst(stripSymbols(raw), ""), ""), "")
        val c = SPACES.replace(soften(s.trim().trim('|', '-', ':', '•', '#', ' ')), " ").trim()
        return c.ifEmpty { raw.trim() }
    }

    /**
     * Nom de chaîne propre :
     * « UK: GOLD 4K ◉ » → « Gold 4K » ;
     * « Next | Match A - B | … | 8K EXCLUSIVE | ES: DAZN PPV 23 » → « DAZN PPV 23 · Match A - B ».
     */
    fun channel(raw: String): String {
        val parts = stripSymbols(raw).split('|').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size <= 1) return simple(raw)
        val ci = parts.indexOfLast { PREFIX.containsMatchIn(it) }
        var chan = if (ci >= 0) simple(parts[ci]) else ""
        var skip0 = false
        if (chan.isEmpty()) {
            PAREN.find(parts[0])?.let { chan = simple(it.groupValues[1]); skip0 = true }
        }
        if (chan.isEmpty()) return simple(raw)
        val noEvent = parts.any { it.contains("NO EVENT", ignoreCase = true) }
        val event = parts.withIndex().firstOrNull { (i, p) ->
            i != ci && !(i == 0 && skip0) && !TAGS.matches(p) && !STATE.matches(p) &&
                !p.contains("NO EVENT", ignoreCase = true) && simple(DATEP.replace(p, "")).isNotEmpty()
        }?.let { simple(DATEP.replace(it.value, "")) }
        return if (noEvent || event.isNullOrEmpty()) chan else "$chan · $event"
    }

    /** Catégories : on garde le pays en tête : « FR| EURO SPORT ᴿᴬᵂ » → « FR · Euro Sport ». */
    fun category(raw: String): String {
        val s = stripSymbols(raw)
        val m = PREFIX.find(s)
        val d = if (m == null) DASHPREFIX.find(s) else null
        var rest = if (m != null) PREFIX.replaceFirst(s, "") else if (d != null) DASHPREFIX.replaceFirst(s, "") else s
        var country = (m ?: d)?.groupValues?.get(1)?.uppercase()
        if (country == null) {       // « FRANCE SÉRIES », « GERMANY DRAMA » : le pays est le premier mot
            val first = rest.trim().substringBefore(' ').uppercase()
            val code = COUNTRY_WORDS[first]
            if (code != null && rest.trim().contains(' ')) { country = code; rest = rest.trim().substringAfter(' ') }
        }
        val body = SPACES.replace(soften(rest.trim().trim('|', '-', ':', '#', ' ')), " ").trim()
        return when {
            body.isEmpty() -> raw.trim()
            country != null -> "$country · $body"
            else -> body
        }
    }
}

// ======================= Playlist M3U =======================

object M3u {
    private fun attr(line: String, key: String): String =
        Regex("$key=\"([^\"]*)\"", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1) ?: ""

    private fun kindOf(url: String) = when {
        url.contains("/movie/", true) -> MOVIE
        url.contains("/series/", true) -> MOVIE   // épisode isolé : lu comme un film
        else -> LIVE
    }

    fun parse(text: String): Playlist {
        val out = ArrayList<Item>()
        var epg = ""
        var name = ""
        var logo = ""
        var group = ""
        var id = ""
        var pending = false
        for (raw in text.lineSequence()) {
            val l = raw.trim()
            if (l.isEmpty()) continue
            when {
                l.startsWith("#EXTM3U") ->
                    epg = attr(l, "x-tvg-url").ifEmpty { attr(l, "url-tvg") }.split(',').first().trim()
                l.startsWith("#EXTINF") -> {
                    name = l.substringAfterLast("\",", l.substringAfter(",", "")).trim()
                        .ifEmpty { attr(l, "tvg-name") }
                    logo = attr(l, "tvg-logo")
                    group = attr(l, "group-title").ifEmpty { "Autres" }
                    id = attr(l, "tvg-id")
                    pending = true
                }
                l.startsWith("#EXTGRP:") && pending -> group = l.removePrefix("#EXTGRP:").trim()
                l.startsWith("#") -> Unit
                else -> {
                    val g = Names.category(group)
                    if (!Names.ADULT.containsMatchIn(group) && !Names.ADULT.containsMatchIn(name)) {
                        out += if (pending) Item(kindOf(l), "", Names.channel(name.ifEmpty { l }), logo, g, l, id)
                        else Item(kindOf(l), "", l.substringAfterLast('/'), "", "Autres", l)
                    }
                    pending = false
                }
            }
        }
        return Playlist(out, epg)
    }
}

// ======================= Guide TV (XMLTV) =======================

object Epg {
    /**
     * Horodatage XMLTV, dans toutes les formes rencontrées chez les fournisseurs :
     * « 20270101203000 +0100 », « 20270101203000+0100 », « 20270101203000Z »,
     * « 202701012030 » (précision à la minute), « 2027010120 », « 20270101 ».
     * Le fuseau est facultatif, avec ou sans deux-points.
     */
    private val STAMP = Regex(
        "^(\\d{4})(\\d{2})(\\d{2})(\\d{2})?(\\d{2})?(\\d{2})?\\s*(Z|[+-]\\d{2}:?\\d{2})?$",
        RegexOption.IGNORE_CASE
    )

    /**
     * Sans fuseau, la norme XMLTV dit « heure locale du diffuseur » : on prend donc celle de
     * l'appareil, et non UTC — sinon tout le guide était décalé d'une à deux heures en France.
     */
    private fun time(s: String?): Long {
        val t = s?.trim() ?: return 0L
        val g = (STAMP.find(t) ?: return 0L).groupValues
        val annee = g[1].toInt()
        val mois = g[2].toInt()
        val jour = g[3].toInt()
        val heure = g[4].ifEmpty { "0" }.toInt()
        val minute = g[5].ifEmpty { "0" }.toInt()
        val seconde = g[6].ifEmpty { "0" }.toInt()
        // un horodatage absurde est écarté, pas deviné : sans ce garde-fou « 20271301… » devenait
        // janvier 2028 et plantait un programme fantôme dans le guide.
        // L'heure 24 reste acceptée : quelques fournisseurs écrivent minuit ainsi.
        if (mois !in 1..12 || jour !in 1..31 || heure > 24 || minute > 59 || seconde > 60) return 0L
        val zone = g[7]
        return try {
            val cal = java.util.GregorianCalendar(
                if (zone.isEmpty()) java.util.TimeZone.getDefault()
                else java.util.TimeZone.getTimeZone(if (zone.equals("Z", true)) "GMT" else "GMT$zone")
            )
            cal.clear()
            cal.set(annee, mois - 1, jour, heure, minute, seconde)
            cal.timeInMillis
        } catch (e: Exception) {
            0L
        }
    }

    /**
     * Plafond du nombre de programmes gardés pour une seule chaîne.
     * La fenêtre fait 39 h : 80 programmes, c'est une grille d'une demi-heure de bout en bout
     * (78 créneaux), donc au-dessus de toutes les grilles réelles (1 h le plus souvent). Seuls les
     * flux pathologiques — un « programme » toutes les cinq minutes — sont coupés, et coupés dans
     * l'ordre du fichier : les XMLTV des fournisseurs listent chaque chaîne chronologiquement,
     * ce qui sacrifie le futur lointain et laisse intactes l'heure courante et la soirée.
     */
    const val MAX_PAR_CHAINE = 80

    /**
     * Plafond global, mémoire oblige. Un Prog coûte environ 800 octets (deux longs, un titre, un
     * résumé plafonné à 300 caractères, soit 600 octets en UTF-16), donc 20 000 programmes
     * plafonnent le guide autour de 16 Mo.
     *
     * Le chiffre a été ramené de 40 000 à 20 000 : le raisonnement d'origine tablait sur un tas de
     * 192 Mo, or il n'y a pas de largeHeap dans le manifeste. Le tas réel d'un Stick à 1 Go de RAM
     * vaut 96 à 128 Mo, dont Coil réserve déjà 15 % pour les images, et il faut y loger jusqu'à
     * 20 000 Item de liveAll en plus du lecteur vidéo. Une playlist française réaliste compte 200 à
     * 600 chaînes et une quarantaine de programmes chacune sur la fenêtre de 39 h, soit 24 000 au
     * plus : le plafond ne mord que sur les catalogues hors norme, ceux-là mêmes qui saturaient.
     */
    const val MAX_PROGRAMMES = 20_000

    /**
     * Le guide lu, et les deux façons dont un plafond a pu l'amputer — distinguées parce qu'elles
     * ne veulent pas dire la même chose à l'utilisateur. `tronque` signale le plafond global, donc
     * un vrai manque de mémoire. `coupeChaine` signale qu'une chaîne très chargée s'arrête avant la
     * fin : une chaîne musicale qui annonce un clip par entrée y suffit, sur un guide par ailleurs
     * complet, et l'annoncer comme un problème de mémoire serait une fausse alerte.
     */
    data class Guide(val map: Map<String, List<Prog>>, val tronque: Boolean, val coupeChaine: Boolean)

    /**
     * Coupe à n caractères sans scinder une paire de substituts UTF-16 : `take(300)` pouvait
     * trancher un emoji en deux, et la moitié restante s'affichait en carré vide.
     */
    private fun coupe(s: String, n: Int): String =
        if (s.length <= n) s
        else s.substring(0, if (Character.isHighSurrogate(s[n - 1])) n - 1 else n)

    /** Lit un fichier XMLTV en flux et ne garde que les chaînes de la playlist, de -3 h à +36 h. */
    fun load(
        stream: InputStream,
        keys: Set<String>,
        maxProgrammes: Int = MAX_PROGRAMMES,
        maxParChaine: Int = MAX_PAR_CHAINE
    ): Guide {
        val now = System.currentTimeMillis()
        val from = now - 3 * 3_600_000L
        val to = now + 36 * 3_600_000L
        val out = HashMap<String, MutableList<Prog>>()
        var total = 0
        var tronque = false
        var coupeChaine = false
        val p = Xml.newPullParser()
        p.setInput(stream, null)
        var ch: String? = null
        var start = 0L
        var stop = 0L
        var title = ""
        var desc = ""
        var tag = ""
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    tag = p.name
                    if (tag == "programme") {
                        ch = p.getAttributeValue(null, "channel")?.lowercase()
                        start = time(p.getAttributeValue(null, "start"))
                        stop = time(p.getAttributeValue(null, "stop"))
                        title = ""
                        desc = ""
                    }
                }
                XmlPullParser.TEXT -> if (ch != null) {
                    if (tag == "title" && title.isEmpty()) title = p.text.trim()
                    // 300 caractères suffisent largement à l'affichage : un gros XMLTV garde
                    // une description pour chaque programme de chaque chaîne, soit des dizaines de Mo
                    else if (tag == "desc" && desc.isEmpty()) desc = coupe(p.text.trim(), 300)
                }
                XmlPullParser.END_TAG -> {
                    if (p.name == "programme") {
                        val c = ch
                        if (c != null && c in keys && stop > from && start < to) {
                            val list = out.getOrPut(c) { ArrayList() }
                            if (list.size >= maxParChaine) coupeChaine = true
                            else {
                                list.add(Prog(start, stop, title, desc))
                                total++
                            }
                        }
                        ch = null
                    }
                    tag = ""
                }
            }
            // plafond global atteint : on arrête de lire. Continuer ne ferait que brûler du réseau
            // et du processeur pour des programmes qu'on ne garderait pas de toute façon.
            if (total >= maxProgrammes) {
                tronque = true
                break
            }
            ev = p.next()
        }
        out.values.forEach { list -> list.sortBy { it.start } }
        return Guide(out, tronque, coupeChaine)
    }
}

/** Cadre qui garde un ratio hauteur/largeur fixe (ratio lu dans android:tag, ex. "1.5" pour une affiche). */
class AspectFrame @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : FrameLayout(c, a) {
    private val ratio = (tag as? String)?.toFloatOrNull() ?: 1f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((w * ratio).toInt(), MeasureSpec.EXACTLY)
        )
    }
}
