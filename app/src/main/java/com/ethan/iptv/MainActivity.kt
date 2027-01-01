package com.ethan.iptv

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

@androidx.annotation.OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    companion object {
        const val ALL = "Tout"
        /** Au-delà de cette part, le contenu est considéré comme vu. Un seul seuil pour toute l'app. */
        const val DONE_AT = 0.92f
        const val FAV = "★ Favoris"
        const val RECENT = "🕘 Récents"
        const val CONT = "▶ Continuer"
        const val SEARCH = 3
        /** En dessous de ce nombre d'entrées, le fichier de préférences ne coûte rien : on n'y touche pas. */
        const val PRUNE_FROM = 200
        const val DEFAULT_URL = "https://iptv-org.github.io/iptv/countries/fr.m3u"
        val ADULT = Regex("adult|xxx|\\+18|18\\+|porn", RegexOption.IGNORE_CASE)
        val PALETTE = intArrayOf(   // teintes sourdes, une par chaîne ou affiche sans image
            0xFF3B2F3F.toInt(), 0xFF2F3E37.toInt(), 0xFF40362A.toInt(), 0xFF2C3446.toInt(),
            0xFF43302F.toInt(), 0xFF2E3A3E.toInt(), 0xFF3A3340.toInt(), 0xFF33402F.toInt()
        )
    }

    // ---------- vues ----------
    private lateinit var player: ExoPlayer
    private lateinit var fullView: PlayerView
    private lateinit var previewView: PlayerView
    private lateinit var status: TextView
    private lateinit var catsView: RecyclerView
    private lateinit var listView: RecyclerView
    private lateinit var seasonsView: RecyclerView
    private lateinit var epsView: RecyclerView
    private lateinit var gridView: RecyclerView
    private lateinit var epgRows: RecyclerView
    private var epgChannels: List<Item> = emptyList()
    private var epgStart = 0L

    /** Une carte des écrans en grille (réglages, compte, playlists, contrôle parental). */
    class Row(val icon: Int, val title: String, val sub: String = "", val on: Boolean? = null, val action: (() -> Unit)? = null)
    private class GridState(val title: String, val intro: String, val columns: Int, val builder: () -> List<Row>)
    private var grid: GridState? = null
    private val gridHistory = ArrayList<GridState>()
    private var gridRows: List<Row> = emptyList()
    private var sleepUntil = 0L
    private val screens = LinkedHashMap<String, View>()
    private val lastFocus = HashMap<String, View>()
    private val stack = ArrayList<String>()
    private var screen = ""
    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("iptv", Context.MODE_PRIVATE) }
    private val hhmm = SimpleDateFormat("HH:mm", Locale.FRANCE)

    // ---------- données ----------
    private var live: List<Item> = emptyList()

    /** En Xtream, `live` reste vide : voici la liste complète, chargée en fond après la connexion. */
    private var liveAll: List<Item> = emptyList()
    private var liveGen = 0   // un chargement lent ne doit pas écraser un plus récent

    /** Les chaînes utilisables pour chercher par numéro, par identifiant ou par nom. */
    private fun channels(): List<Item> = if (live.isNotEmpty()) live else liveAll

    /** Numéro imposé par l'app : la même table sert à l'affichage et au zapping. */
    private var liveNums: Map<String, Int> = emptyMap()
    private var liveFailed = false            // les trois tentatives ont échoué : plus rien ne sera retenté

    /**
     * `allLive` s'arrête à 20 000 chaînes : au-delà, l'absence d'une chaîne dans `channels()` ne
     * prouve plus qu'elle a disparu du catalogue. Sans ce drapeau, toute chaîne classée après la
     * 20 000e était déclarée supprimée sur un 404, et le conseil « essaie MPEG-TS » était masqué.
     * Toujours false en M3U, où la playlist est chargée en entier.
     */
    private var liveTruncated = false
    private fun numOf(c: Item): Int = liveNums[c.favKey] ?: 0
    private var movies: List<Item> = emptyList()

    /**
     * Lu depuis un fil de fond (lighterEpisode, et la recherche de la série au lancement d'un
     * épisode) alors qu'il est écrit sur le fil principal : sans @Volatile, rien ne garantit que
     * le fil de fond voie la dernière écriture. Le risque est réel au changement de playlist —
     * le fil verrait encore les séries de l'ancien compte et fabriquerait un épisode avec ses
     * adresses. Le coût d'une lecture volatile, sur une liste relue quelques fois par film, est nul.
     */
    @Volatile
    private var series: List<Item> = emptyList()
    private var catList: Map<Int, List<Cat>> = emptyMap()
    /**
     * ConcurrentHashMap et non HashMap : vodPool parcourt ce cache depuis un fil de fond pendant
     * qu'une catégorie qui finit de charger l'écrit sur le fil principal. Un HashMap modifié en
     * cours de parcours lève une exception, et la bascule automatique de qualité se retrouvait
     * sans vivier où chercher une version plus légère — au hasard du moment où elle tombait.
     */
    private val cache = java.util.concurrent.ConcurrentHashMap<String, List<Item>>()
    private val epgShort = HashMap<String, List<Prog>>()
    /** Dernière interrogation du guide court, par chaîne : un guide périmé doit pouvoir être redemandé. */
    private val epgAskedAt = HashMap<String, Long>()
    /** Lien XMLTV à charger dès que la liste complète des chaînes sera arrivée (comptes Xtream). */
    private var epgUrlPending = ""
    private var epgShown: Item? = null
    private var searchResults: List<Item> = emptyList()
    private var loadGen = 0
    private var epg: Map<String, List<Prog>> = emptyMap()
    /** Lu depuis les fils de fond (lighterEpisode) : voir la note sur `series`. */
    @Volatile
    private var xt: Xtream? = null
    private var accountInfo = ""
    private var expiry = ""
    private val profiles = ArrayList<Profile>()
    private var active = 0
    private var editing: Int? = null
    private var loginXtream = true
    private val favItems = LinkedHashMap<String, Item>()
    private val favs: Set<String> get() = favItems.keys
    private val recentItems = ArrayList<Item>()
    private val locked = HashSet<String>()
    /**
     * Les catégories dont le code a été donné, et elles seules. Un unique booléen global faisait
     * qu'entrer le code pour UNE catégorie les ouvrait TOUTES jusqu'au changement de playlist.
     * Vidé au changement de playlist et à la bascule d'un verrou, pas en sortie de veille :
     * retaper le code à chaque réveil de la box n'a pas été jugé souhaitable.
     */
    private val unlocked = HashSet<String>()

    // ---------- navigation / lecture ----------
    private var mode = LIVE
    private var cats: List<String> = emptyList()
    private var curCat = ALL
    private var shown: List<Item> = emptyList()
    private var query = ""
    private var current: Item? = null
    private var retries = 0
    private var altTried = false
    private var audioNoted = ""

    /** Code de langue de piste audio (fre, fra, fr-FR…) → code à 2 lettres. */
    private fun lang2(code: String?): String? {
        val c = code?.lowercase()?.trim() ?: return null
        if (c.isEmpty() || c == "und" || c == "mul") return null
        return when (c.take(3)) {
            "fra", "fre" -> "fr"; "eng" -> "en"; "deu", "ger" -> "de"; "spa" -> "es"; "ita" -> "it"; "por" -> "pt"
            "nld", "dut" -> "nl"; "tur" -> "tr"; "ara" -> "ar"; "rus" -> "ru"; "pol" -> "pl"; "gre", "ell" -> "el"
            else -> c.take(2)
        }
    }

    /** Essaie l'autre format de flux (HLS <-> TS) une seule fois ; faux s'il n'y a rien à essayer. */
    private fun tryAltFormat(): Boolean {
        val c = current ?: return false
        if (c.kind != LIVE || altTried || xt == null) return false
        val alt = if (c.url.endsWith(".m3u8")) c.url.removeSuffix(".m3u8") + ".ts"
                  else if (c.url.endsWith(".ts")) c.url.removeSuffix(".ts") + ".m3u8" else return false
        altTried = true
        trace("altFormat ${alt.substringAfterLast('.')}")
        showStatus("Autre format…", 0)
        val mi = MediaItem.Builder().setUri(alt)
        if (alt.endsWith(".m3u8")) mi.setMimeType(MimeTypes.APPLICATION_M3U8)
        player.setMediaItem(mi.build()); player.prepare(); player.playWhenReady = true
        ui.removeCallbacks(watchdog); ui.postDelayed(watchdog, 12_000)
        return true
    }

    private var decodeFallbacks = 0

    // ---- Qualité automatique : la box n'arrive pas à suivre la 4K, on bascule en HD toute seule ----
    private var stalls = 0            // nombre de recharges apr\u00e8s que l'image a d\u00e9marr\u00e9
    private var droppedFrames = 0     // images perdues par le d\u00e9codeur
    private var everReady = false     // la lecture a-t-elle vraiment commenc\u00e9 une fois
    private var downgraded = false    // on ne bascule qu'une seule fois par cha\u00eene

    private val heavyRx = Regex("(?i)\\b(4k|uhd|8k|hevc|h265|x265)\\b")

    /** L'appareil sait-il vraiment décoder de la 4K ? (déclaré par la puce, pas toujours fiable) */
    private val can4k: Boolean by lazy {
        try {
            android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                !info.isEncoder && info.supportedTypes.any { t ->
                    (t.equals("video/hevc", true) || t.equals("video/avc", true)) &&
                        info.getCapabilitiesForType(t).videoCapabilities?.isSizeSupported(3840, 2160) == true
                }
            }
        } catch (e: Exception) { true }
    }

    /** Nom de la chaîne sans sa mention de qualité : sert de mémoire (« TF1 4K » et « TF1 UHD » comptent pour « TF1 »). */
    private fun heavyKey(name: String) =
        heavyRx.replace(name, " ").replace(Regex("\\s+"), " ").trim().lowercase()

    /** Les chaînes dont la version lourde a déjà saturé cet appareil. */
    private fun heavyKO(): MutableSet<String> =
        HashSet(prefs.getStringSet("heavyKO", emptySet()) ?: emptySet())

    private fun rememberHeavyKO(name: String) {
        val s = heavyKO(); s += heavyKey(name)
        prefs.edit().putStringSet("heavyKO", s).apply()
    }

    /** La bascule automatique est-elle active ? (réglable) */
    private fun autoQuality() = prefs.getBoolean("autoQuality", true)

    /**
     * Avant même de lancer : si la chaîne demandée est lourde et qu'on sait que ça ne passera pas
     * (puce incapable, ou cette chaîne a déjà saturé ici), on prend directement la version normale.
     */
    private fun preferLighter(item: Item): Item? {
        if (!autoQuality()) return null
        if (!heavyRx.containsMatchIn(item.name)) return null
        if (can4k && heavyKey(item.name) !in heavyKO()) return null
        // chaînes et films : on connaît déjà la version plus légère sans appel réseau
        return if (item.kind == LIVE) lighterLive(item)
               else if (item.kind == MOVIE && !item.id.startsWith("ep")) alternativeVersion(item)
               else null
    }

    /** La lecture patine (recharges à répétition ou images perdues) : on passe en version normale. */
    private fun downgradeIfStruggling() {
        if (!autoQuality() || downgraded) return
        val c = current ?: return
        if (!heavyRx.containsMatchIn(c.name) && !heavyRx.containsMatchIn(c.group)) return
        if (stalls < 3 && droppedFrames < 240) return
        downgraded = true
        trace("autoQuality stalls=$stalls dropped=$droppedFrames")
        when {
            c.kind == LIVE -> lighterLive(c)?.let { switchLighter(c, it) }
            c.kind == MOVIE && !c.id.startsWith("ep") -> alternativeVersion(c)?.let { switchLighter(c, it) }
            // épisode de série : retrouver la version légère demande un appel réseau, hors écran
            c.kind == MOVIE -> thread {
                val alt = try { lighterEpisode(c) } catch (e: Exception) { null }
                runOnUiThread { if (current == c && alt != null) switchLighter(c, alt) }
            }
        }
    }

    /** Bascule effective vers la version plus légère, et on s'en souvient pour la prochaine fois. */
    private fun switchLighter(from: Item, alt: Item) {
        rememberHeavyKO(from.name)
        trace("autoQuality -> ${alt.name}")
        showStatus("Cet appareil ne suit pas en 4K : passage en ${alt.name}.", 6_000)
        // on reprend là où on en était : une saccade à 1 h 20 ne doit pas renvoyer au générique.
        // L'autre version a une autre adresse, donc une autre clé : la position ne suit pas toute seule.
        val pos = if (from.kind == LIVE) -1L else player.currentPosition.coerceAtLeast(0)
        play(alt, pos)
        downgraded = true   // après play(), qui remet le drapeau à zéro : une seule bascule par contenu
    }

    /** Nom d'un film sans ses mentions de qualité, pour retrouver les autres versions du même film. */
    private fun baseTitle(name: String): String =
        name.replace(Regex("(?i)\\b(4k|uhd|fhd|hd|sd|hevc|h265|h264|x265|vf|vostfr|multi|fr)\\b"), " ")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().lowercase()

    /** Mention de langue d'un titre (VF, VOSTFR, MULTI…), vide s'il n'y en a pas. */
    private fun langTag(name: String): String {
        val n = name.uppercase()
        return when {
            Regex("\\bVOSTFR\\b|\\bVOST\\b").containsMatchIn(n) -> "vostfr"
            Regex("\\bMULTI\\b").containsMatchIn(n) -> "multi"
            Regex("\\bVFF?\\b|\\bTRUEFRENCH\\b|\\bFRENCH\\b").containsMatchIn(n) -> "vf"
            Regex("\\bVOSTA\\b|\\bVO\\b").containsMatchIn(n) -> "vo"
            else -> ""
        }
    }

    /**
     * La version de rechange doit se regarder dans la même langue que celle qu'on avait lancée :
     * jamais de bascule d'une VF vers une VOSTFR. MULTI contient le français, il convient donc aussi.
     */
    private fun sameLang(courant: String, autre: String) = when (courant) {
        "" -> autre == "" || autre == "vf" || autre == "multi"
        "vf" -> autre == "vf" || autre == "multi" || autre == ""
        "multi" -> autre == "multi" || autre == "vf"
        else -> autre == courant || autre == "multi"
    }

    /** Qualité d'une chaîne, hors 4K : « TF1 HD » vaut mieux que « TF1 » tout court. */
    private fun liveRank(name: String): Int {
        val n = name.uppercase()
        return when {
            Regex("\\bFHD\\b|\\b1080P?\\b").containsMatchIn(n) -> 4
            Regex("\\bHD\\b|\\b720P?\\b").containsMatchIn(n) -> 3
            Regex("\\bSD\\b").containsMatchIn(n) -> 1
            else -> 2
        }
    }

    /** Qualité d'une version, hors 4K : plus c'est haut, mieux c'est. Sans mention, on suppose du 1080p. */
    private fun vodRank(name: String): Int {
        val n = name.uppercase()
        return when {
            Regex("\\bFHD\\b|\\b1080P?\\b|\\bFULL ?HD\\b").containsMatchIn(n) -> 4
            Regex("\\bHD\\b|\\b720P?\\b").containsMatchIn(n) -> 2
            Regex("\\bSD\\b|\\b480P?\\b|\\bCAM\\b").containsMatchIn(n) -> 1
            else -> 3
        }
    }

    /** Une version plus légère (sans 4K ni HEVC) du même film, dans la même langue, si le catalogue en propose une. */
    private fun alternativeVersion(c: Item): Item? {
        val heavyRx2 = Regex("(?i)4k|uhd|hevc|h265|x265")
        if (!heavyRx2.containsMatchIn(c.name)) return null
        val base = baseTitle(c.name)
        val lang = langTag(c.name)
        val memeFilm = vodPool(MOVIE).filter {
            it.id != c.id && baseTitle(it.name) == base && !heavyRx2.containsMatchIn(it.name)
        }
        // même langue d'abord, et parmi elles la meilleure qualité restante (1080p avant HD avant SD)
        return memeFilm.filter { langTag(it.name) == lang }.maxByOrNull { vodRank(it.name) }
            ?: memeFilm.filter { sameLang(lang, langTag(it.name)) }.maxByOrNull { vodRank(it.name) }
    }

    /** La même chaîne en version normale (« Ligue 1+ 4K » → « Ligue 1+ 01 »), si la playlist en propose une. */
    private fun lighterLive(c: Item): Item? {
        val heavy = Regex("(?i)\\s*(4k|uhd|hevc|h265|x265)\\b\\s*")
        if (!heavy.containsMatchIn(c.name)) return null
        val base = c.name.replace(heavy, " ").replace(Regex("\\s+"), " ").trim()
        // la meilleure des versions restantes : « TF1 HD » plutôt que « TF1 » tout court
        return channels().filter {
            it.id != c.id && it.group == c.group && !heavy.containsMatchIn(it.name) && it.name.startsWith(base, ignoreCase = true)
        }.maxByOrNull { liveRank(it.name) }
    }

    /** Le même épisode dans une version plus légère (sans 4K ni HEVC) de la série, si le catalogue en propose une. */
    private fun lighterEpisode(c: Item): Item? {
        val x = xt ?: return null
        val heavy = Regex("(?i)4k|uhd|hevc|h265|x265")
        if (!heavy.containsMatchIn(c.group)) return null
        val se = Regex("S(\\d+) E(\\d+)").find(c.name) ?: return null
        val season = se.groupValues[1].toInt()
        val num = se.groupValues[2].toInt()
        val base = baseTitle(c.group)
        val lang = langTag(c.group)
        val memeSerie = vodPool(SERIES).filter { baseTitle(it.name) == base && !heavy.containsMatchIn(it.name) }
        // même règle que pour les films : on reste dans la langue de la version regardée
        val alt = memeSerie.filter { langTag(it.name) == lang }.maxByOrNull { vodRank(it.name) }
            ?: memeSerie.filter { sameLang(lang, langTag(it.name)) }.maxByOrNull { vodRank(it.name) } ?: return null
        val (_, eps) = x.seriesInfo(alt.id)
        val ep = eps[season]?.firstOrNull { it.num == num } ?: return null
        return epItem(alt, ep)
    }

    /** Relance la lecture sur la version plus légère, une seule fois. */
    private fun switchToLighter(alt: Item) {
        trace("decodeFallback ${alt.name}")
        showStatus("Autre version…", 0)
        val pos = if (current?.kind == LIVE) -1L else player.currentPosition.coerceAtLeast(0)
        play(alt, pos)
        decodeFallbacks = 1
    }

    /** Code HTTP exact d'une erreur de lecture (0 si ce n'est pas une erreur HTTP). */
    private fun httpStatus(e: PlaybackException): Int {
        var c: Throwable? = e.cause
        while (c != null) {
            if (c is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) return c.responseCode
            c = c.cause
        }
        return 0
    }

    /** Erreur de lecture sans solution de rechange : on dit exactement ce que le serveur a répondu. */
    private fun handlePlayError(error: PlaybackException) {
        val code = httpStatus(error)
        val nom = current?.name ?: ""
        trace("playError ${error.errorCodeName} http=$code")
        when {
            (code == 403 || code == 401) && uaSwappedFor != current?.favKey && current != null -> {
                // le serveur refuse peut-être la signature VLC sur les flux : on retente sous notre propre nom
                uaSwappedFor = current?.favKey
                httpFactory.setUserAgent(if (streamUa() == Net.UA) Net.UA_SOLEA else Net.UA)
                trace("uaRetry")
                showStatus("Nouvelle tentative…", 0)
                ui.postDelayed({ current?.let { play(it) } }, 1_200)
            }
            // le serveur refuse : relancer ne ferait que reprendre le créneau du compte
            code == 403 || code == 456 || code == 512 ->
                showStatus("« $nom » refusée par le serveur (HTTP $code) : une autre lecture est sans doute en cours sur ton abonnement. Ferme l'appli IPTV de ton téléphone, attends 30 s, puis réessaie.", 14_000)
            code == 401 ->
                showStatus("Identifiants refusés par le serveur (HTTP 401) : vérifie tes codes dans Réglages › Mes playlists.", 14_000)
            // un replay n'existe que quelques jours : ce n'est pas un problème de format
            code == 404 && current?.id?.startsWith("replay") == true ->
                showStatus("Ce replay n'est plus disponible chez ton fournisseur (HTTP 404).", 14_000)
            // chaîne retirée du catalogue mais restée en favori ou en récent : changer le format
            // des flux rechargeait toute la playlist pour rien
            code == 404 && current?.kind == LIVE && channels().isNotEmpty() && !liveTruncated &&
                channels().none { it.favKey == current?.favKey } ->
                showStatus("« $nom » n'existe plus chez ton fournisseur (HTTP 404) : retire-la de tes favoris " +
                    "(appui long sur la chaîne) et choisis-en une autre.", 14_000)
            code == 404 ->
                showStatus("Flux introuvable (HTTP 404) : essaie « Format des flux : MPEG-TS » dans les Réglages.", 14_000)
            code >= 500 ->
                showStatus("Le serveur du fournisseur répond mal (HTTP $code). Réessaie dans quelques minutes.", 14_000)
            retries < 2 -> {                 // coupure réseau : relance automatique
                retries++
                showStatus("Reconnexion…")
                ui.postDelayed({ player.prepare(); player.play() }, 2000)
            }
            else ->
                showStatus("« $nom » est indisponible (${error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')}).")
        }
    }

    /** Un flux qui reste en « Chargement… » sans jamais échouer : après 10 s on tente l'autre format, puis on prévient. */
    private val watchdog = Runnable {
        if (current?.kind == LIVE && player.playbackState != Player.STATE_READY) {
            trace("watchdog stuck")
            if (!tryAltFormat()) showStatus("« ${current?.name ?: ""} » ne répond pas. Essaie une autre chaîne ou « Actualiser la playlist ».", 8_000)
        }
    }
    private var detail: Item? = null
    private var seasons: Map<Int, List<Episode>> = emptyMap()
    private var curSeason = 0

    private val hideOsd = Runnable {
        screens["player"]?.findViewById<View>(R.id.osd)?.visibility = View.GONE
        screens["player"]?.findViewById<View>(R.id.p_back)?.visibility = View.GONE
    }
    private val hideStatus = Runnable { status.visibility = View.GONE }
    private val sleepRun = Runnable {
        sleepUntil = 0L
        player.pause()
        showStatus("Minuteur de veille : lecture arrêtée. Bonne nuit !")
    }
    private val clockTick = object : Runnable {
        override fun run() {
            val now = Date()
            val date = SimpleDateFormat("EEEE d MMMM", Locale.FRANCE).format(now).replaceFirstChar { it.uppercase() }
            screens.values.forEach { s ->
                s.findViewById<TextView?>(R.id.h_clock)?.text = hhmm.format(now)
                s.findViewById<TextView?>(R.id.h_date)?.text = date
            }
            ui.postDelayed(this, 30_000)
        }
    }
    private val progressTick = object : Runnable {
        override fun run() {
            if (current?.kind != LIVE && player.isPlaying) {
                saveProgress()
                if (screen == "player" && screens["player"]!!.findViewById<View>(R.id.osd).visibility == View.VISIBLE) updateOsd()
            }
            ui.postDelayed(this, 2_000)
        }
    }

    // ======================= Démarrage =======================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.isSoundEffectsEnabled = false   // pas de « clic » sonore en naviguant
        setContentView(R.layout.activity_main)
        mapOf(
            "login" to R.id.screen_login, "loading" to R.id.screen_loading, "home" to R.id.screen_home,
            "browse" to R.id.screen_browse, "detail" to R.id.screen_detail, "player" to R.id.screen_player,
            "grid" to R.id.screen_grid, "epg" to R.id.screen_epg
        ).forEach { (k, id) -> screens[k] = findViewById(id) }
        status = findViewById(R.id.status)
        fullView = findViewById(R.id.full)
        previewView = findViewById(R.id.preview)
        catsView = findViewById(R.id.b_cats)
        listView = findViewById(R.id.b_list)
        seasonsView = findViewById(R.id.d_seasons)
        epsView = findViewById(R.id.d_eps)
        gridView = findViewById(R.id.g_list)
        epgRows = findViewById(R.id.epg_rows)
        epgRows.layoutManager = LinearLayoutManager(this)
        epgRows.itemAnimator = null
        listOf(catsView, listView, seasonsView, epsView, gridView).forEach {
            it.itemAnimator = null
            it.setHasFixedSize(true)
            it.setItemViewCacheSize(24)
        }
        catsView.layoutManager = LinearLayoutManager(this)
        seasonsView.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        epsView.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        findViewById<View>(R.id.b_video).apply {
            clipToOutline = true
            setOnClickListener { if (current != null) goFull() }
        }

        readItems("favItems").filter { !it.id.startsWith("replay") }.forEach { favItems[it.favKey] = it }
        recentItems += readItems("recentItems")
        locked += prefs.getStringSet("locked", emptySet()) ?: emptySet()
        // après les favoris et les récents : l'élagage a besoin de savoir ce qui est encore à portée
        pruneProgress()

        setupPlayer()
        setupHeaders()
        setupLogin()
        setupHome()
        setupDetail()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = askLeave()
        })
        clockTick.run()
        ui.postDelayed(progressTick, 2_000)

        try {
            val arr = JSONArray(prefs.getString("profiles", "[]"))
            for (i in 0 until arr.length()) profiles += Profile.from(arr.getJSONObject(i))
        } catch (e: Exception) {
            profiles.clear()
        }
        active = prefs.getInt("active", 0).coerceIn(0, (profiles.size - 1).coerceAtLeast(0))
        // Configuration automatique (tests, installation à distance) : seulement si aucune playlist n'existe encore
        intent?.getStringExtra("solea_url")?.let { u ->
            if (profiles.isEmpty()) {
                prefs.edit().putBoolean("countriesAsked", true).apply()
                profiles += Profile(
                    intent.getStringExtra("solea_name") ?: "Ma TV", true,
                    intent.getStringExtra("solea_user") ?: "", intent.getStringExtra("solea_pass") ?: "", u, ""
                )
                active = 0
            }
        }
        if (profiles.isEmpty()) editProfile(null) else use(active)
    }

    // ---- Format d'image : toutes les télés ne sont pas au même format, le choix est conservé ----
    private fun aspectMode() = when (prefs.getString("aspect", "fit")) {
        "zoom" -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        "fill" -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
        else -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
    }

    private fun aspectLabel() = when (prefs.getString("aspect", "fit")) {
        "zoom" -> "Plein écran (recadré)"
        "fill" -> "Étiré à l'écran"
        else -> "Original (bandes noires possibles)"
    }

    /** Applique le format choisi aux deux lecteurs, celui de l'aperçu et celui du plein écran. */
    private fun applyAspect() {
        val m = aspectMode()
        fullView.resizeMode = m
        previewView.resizeMode = m
    }

    private fun setAspect(v: String) {
        prefs.edit().putString("aspect", v).apply()
        applyAspect()
    }

    // ---- Apparence des sous-titres : lisibles depuis le canapé, et selon le goût de chacun ----
    private fun applySubStyle() {
        val taille = when (prefs.getString("subSize", "n")) {
            "s" -> 0.055f; "l" -> 0.090f; "xl" -> 0.110f; else -> 0.070f
        }
        val encre = if (prefs.getString("subColor", "w") == "y") 0xFFFFE082.toInt() else android.graphics.Color.WHITE
        val fond = prefs.getString("subBg", "shadow")
        val style = androidx.media3.ui.CaptionStyleCompat(
            encre,
            if (fond == "box") 0xCC000000.toInt() else android.graphics.Color.TRANSPARENT,
            android.graphics.Color.TRANSPARENT,
            // « Aucun » rendait exactement le même résultat que « Contour » : le choix ne servait
            // à rien. Seul « Contour » dessine maintenant un contour.
            if (fond == "shadow") androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE
            else androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_NONE,
            android.graphics.Color.BLACK, null
        )
        listOf(fullView.subtitleView, previewView.subtitleView).forEach {
            it?.setApplyEmbeddedStyles(false)
            it?.setStyle(style)
            it?.setFractionalTextSize(taille)
        }
    }

    private fun setSub(cle: String, valeur: String) {
        prefs.edit().putString(cle, valeur).apply()
        applySubStyle()
    }

    private fun subSizeLabel() = when (prefs.getString("subSize", "n")) {
        "s" -> "Petite"; "l" -> "Grande"; "xl" -> "Très grande"; else -> "Normale"
    }

    private fun subColorLabel() = if (prefs.getString("subColor", "w") == "y") "Jaune" else "Blanc"

    private fun subBgLabel() = when (prefs.getString("subBg", "shadow")) {
        "box" -> "Bandeau noir"; "none" -> "Aucun"; else -> "Contour"
    }

    // ---- Rappels du guide : être prévenu quand une émission repérée commence ----
    private fun reminderKey(c: Item, p: Prog) = "${c.favKey}|${p.start}|${p.title}"
    private fun reminders(): MutableSet<String> =
        HashSet(prefs.getStringSet("reminders", emptySet()) ?: emptySet())

    private fun hasReminder(c: Item, p: Prog) = reminderKey(c, p) in reminders()

    private fun toggleReminder(c: Item, p: Prog) {
        val s = reminders()
        val k = reminderKey(c, p)
        if (s.remove(k)) toast("Rappel retiré")
        else { s += k; toast("Rappel posé : « ${p.title} » à ${hhmm.format(Date(p.start))} sur ${c.name} — garde Soléa ouvert") }
        prefs.edit().putStringSet("reminders", s).apply()
        epgRows.adapter?.notifyDataSetChanged()
    }

    /** Vérifié toutes les 30 secondes tant que l'app est ouverte. */
    private val reminderTick = object : Runnable {
        override fun run() {
            checkReminders()
            ui.postDelayed(this, 30_000)
        }
    }

    private fun checkReminders() {
        val s = reminders()
        if (s.isEmpty()) return
        val now = System.currentTimeMillis()
        var change = false
        for (k in s.toList()) {
            val p = k.split("|")
            val debut = p.getOrNull(1)?.toLongOrNull()
            if (p.size < 3 || debut == null) { s.remove(k); change = true; continue }
            // l'émission est finie depuis longtemps : on oublie
            if (now > debut + 7_200_000L) { s.remove(k); change = true; continue }
            if (now >= debut - 30_000) {
                // la liste complète des chaînes n'est pas encore arrivée : on garde le rappel
                // pour le prochain passage, au lieu de le détruire faute de pouvoir le servir
                if (channels().isEmpty() && now < debut + 300_000) continue
                s.remove(k); change = true
                // box rallumée en retard : on le dit, au lieu d'effacer le rappel sans un mot
                if (now > debut + 600_000) toast("« ${p[2]} » a commencé à ${hhmm.format(Date(debut))}")
                if (!fireReminder(p[0], p[2]))
                    toast("Rappel « ${p[2]} » : chaîne introuvable, le guide a peut-être changé")
            }
        }
        if (change) prefs.edit().putStringSet("reminders", s).apply()
    }

    /** Faux seulement quand on n'a rien pu dire du tout à l'utilisateur. */
    private fun fireReminder(favKey: String, titre: String): Boolean {
        // reminderKey est la seule donnée stockée en dur qui contienne un favKey : les rappels
        // posés avant que l'hôte n'entre dans la clé valent « 0:123 » et non « 0:serveur:123 ».
        // Sans ce repli, chacun d'eux annonçait « chaîne introuvable » après la mise à jour.
        // Essayé seulement après l'échec de la clé exacte : deux playlists restent séparées.
        // Le repli n'est accepté que s'il ne désigne QU'UNE chaîne : deux playlists peuvent porter
        // le même identifiant, et lancer la mauvaise chaîne sous le bon nom ne se verrait pas.
        val c = channels().firstOrNull { it.favKey == favKey }
            ?: channels().filter { it.id.isNotEmpty() && "${it.kind}:${it.id}" == favKey }
                .singleOrNull()
            ?: return false
        // chaîne devenue verrouillée : on prévient sans lancer et sans nommer la chaîne
        if (!visible(c)) { toast("« $titre » commence sur une chaîne verrouillée"); return true }
        trace("reminder ${c.name} $titre")
        val auto = prefs.getBoolean("reminderAuto", true)
        if (!auto) { toast("« $titre » commence sur ${c.name}"); return true }
        toast("« $titre » commence sur ${c.name} — on y va")
        // six secondes pour laisser le temps de lire : d'ici là l'app peut avoir été quittée, et une
        // lecture lancée en arrière-plan occuperait le créneau de l'abonnement sans écran pour la voir
        ui.postDelayed({ if (aLEcran) { play(c); goFull() } }, 6_000)
        return true
    }

    // ---- Son : beaucoup de flux IPTV sortent très bas, et la musique couvre les dialogues ----
    private var loud: android.media.audiofx.LoudnessEnhancer? = null
    private var comp: android.media.audiofx.DynamicsProcessing? = null

    /** Gain demandé, en millibels (600 mB = 6 dB). */
    private fun gainMb() = when (prefs.getString("boost", "1")) {
        "0" -> 0; "2" -> 1200; "3" -> 1800; else -> 600
    }

    private fun gainLabel() = when (prefs.getString("boost", "1")) {
        "0" -> "Normal"; "2" -> "+12 dB"; "3" -> "+18 dB"; else -> "+6 dB"
    }

    /**
     * Applique le renfort de volume et, si demandé, le mode voix : on remonte les passages
     * faibles (les dialogues) et on freine les pics (la musique, les explosions).
     */
    private fun applyAudioFx() {
        val sid = player.audioSessionId
        if (sid == C.AUDIO_SESSION_ID_UNSET) return
        try {
            loud?.release(); loud = null
            val g = gainMb()
            if (g > 0) loud = android.media.audiofx.LoudnessEnhancer(sid).also {
                it.setTargetGain(g); it.enabled = true
            }
        } catch (e: Exception) { trace("loudness ko ${e.message}") }
        try {
            comp?.release(); comp = null
            if (prefs.getBoolean("voiceMode", true) && android.os.Build.VERSION.SDK_INT >= 28) comp = buildVoice(sid)
        } catch (e: Exception) { trace("voice ko ${e.message}") }
        trace("audioFx gain=${gainMb()} voix=${prefs.getBoolean("voiceMode", true)}")
    }

    @androidx.annotation.RequiresApi(28)
    private fun buildVoice(sid: Int): android.media.audiofx.DynamicsProcessing {
        val n = 4
        val cfg = android.media.audiofx.DynamicsProcessing.Config.Builder(
            android.media.audiofx.DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            2, false, n, true, n, false, n, true
        ).build()
        val dp = android.media.audiofx.DynamicsProcessing(0, sid, cfg)
        val coupures = floatArrayOf(250f, 1200f, 4000f, 12000f)
        for (ch in 0 until 2) {
            val mbc = dp.getMbcByChannelIndex(ch)
            for (b in 0 until n) {
                val band = mbc.getBand(b)
                band.setEnabled(true)
                band.setCutoffFrequency(coupures[b])
                band.setAttackTime(8f)
                band.setReleaseTime(150f)
                band.setKneeWidth(6f)
                band.setNoiseGateThreshold(-90f)
                band.setExpanderRatio(1f)
                band.setPreGain(0f)
                // bandes 1 et 2 = la voix : peu compressées et remontées ;
                // les graves et les aigus = musique et effets : bien plus freinés
                val voix = b == 1 || b == 2
                band.setRatio(if (voix) 1.5f else 4f)
                band.setThreshold(if (voix) -30f else -26f)
                band.setPostGain(if (voix) 5f else 0f)
                mbc.setBand(b, band)
            }
            dp.setMbcByChannelIndex(ch, mbc)
            val lim = dp.getLimiterByChannelIndex(ch)   // évite la saturation après le gain
            lim.setEnabled(true)
            lim.setThreshold(-1f)
            lim.setRatio(10f)
            lim.setAttackTime(1f)
            lim.setReleaseTime(60f)
            lim.setPostGain(0f)
            dp.setLimiterByChannelIndex(ch, lim)
        }
        dp.enabled = true
        return dp
    }

    /** Signature envoyée aux flux : VLC par défaut, ou la nôtre si l'utilisateur la préfère. */
    private fun streamUa() = if (prefs.getBoolean("uaSolea", false)) Net.UA_SOLEA else Net.UA
    private lateinit var httpFactory: DefaultHttpDataSource.Factory
    /**
     * Clé de la chaîne pour laquelle la signature a été échangée après un 403.
     * Un simple booléen restait vrai pour toute la session : la signature envoyée restait
     * l'inverse du réglage affiché, et plus aucune reprise n'était tentée sur les chaînes
     * suivantes. On repart donc du réglage à chaque nouvelle lecture.
     */
    private var uaSwappedFor: String? = null

    private fun setupPlayer() {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(streamUa())
            .also { httpFactory = it }
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        val load = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(30_000, 90_000, 2_500, 5_000)   // plus de marge réseau : moins de saccades
            .setPrioritizeTimeOverSizeThresholds(true).build()
        val renderers = SoleaRenderers(this).setEnableDecoderFallback(true)
        player = ExoPlayer.Builder(this, renderers).setLoadControl(load)
            .setAudioAttributes(androidx.media3.common.AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http)).build()
        // qualité maximale : pas de plafond de résolution (4K/8K si l'appareil sait), meilleur débit, son multicanal
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE).setMaxVideoBitrate(Int.MAX_VALUE).build()
        previewView.player = player
        immersive()
        applyAspect()
        applyAudioFx()
        applySubStyle()
        ui.postDelayed(reminderTick, 30_000)
        // images perdues : signe que la puce n'arrive pas à suivre (saccades sans erreur)
        player.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onAudioSessionIdChanged(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                audioSessionId: Int
            ) = applyAudioFx()

            override fun onDroppedVideoFrames(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                dropped: Int, elapsedMs: Long
            ) {
                droppedFrames += dropped
                downgradeIfStruggling()
            }
        })
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                trace("playerError ${error.errorCodeName}")
                if (tryAltFormat()) return
                // fichier que la télé ne sait pas décoder (souvent 4K / HEVC) : on bascule toute seule sur une version plus légère
                val c = current
                if (error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED && decodeFallbacks < 1 && c != null && c.kind == LIVE) {
                    // chaîne 4K que l'appareil ne sait pas décoder : on passe sur la même chaîne en version normale
                    lighterLive(c)?.let { switchToLighter(it); return }
                }
                if (error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED && decodeFallbacks < 1 && c != null && c.kind == MOVIE) {
                    if (!c.id.startsWith("ep")) {
                        alternativeVersion(c)?.let { switchToLighter(it); return }
                    } else {
                        // épisode de série : on cherche le même épisode dans une version plus légère (appel réseau, hors écran)
                        thread {
                            val alt = try { lighterEpisode(c) } catch (e: Exception) { null }
                            runOnUiThread {
                                if (current != c) return@runOnUiThread
                                if (alt != null) switchToLighter(alt) else handlePlayError(error)
                            }
                        }
                        return
                    }
                }
                handlePlayError(error)
            }
            override fun onTracksChanged(tracks: Tracks) {
                val c = current ?: return
                if (c.kind == LIVE || audioNoted == c.url) return
                val langs = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 }
                    .mapNotNull { lang2(it.getTrackFormat(0).language) }.distinct()
                if (langs.isEmpty()) return
                audioNoted = c.url
                val names = langs.joinToString(", ") { Locale(it).getDisplayLanguage(Locale.FRENCH) }
                val want = mainLanguage()
                val vost = c.name.contains("VOSTFR", true) || c.group.contains("VOSTFR", true)
                trace("audio=${langs.joinToString(",")}")
                if (want != null && !vost && want !in langs) {
                    // pas de piste dans ta langue : on le dit franchement ; sous-titres au choix (touche Menu)
                    showStatus("Pas de version " + Locale(want).getDisplayLanguage(Locale.FRENCH) + " : audio $names · sous-titres dans le menu ☰", 7_000)
                } else if (langs.size > 1 || (want != null && want !in langs)) {
                    showStatus("Audio : $names", 4_000)
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_BUFFERING) {
                    showStatus("Chargement…", 0)
                    // recharger une fois est normal ; y revenir sans cesse veut dire que l'appareil ne suit pas
                    if (everReady) { stalls++; downgradeIfStruggling() }
                }
                if (state == Player.STATE_READY) {
                    status.visibility = View.GONE; ui.removeCallbacks(watchdog); everReady = true; trace("ready")
                }
                if (state == Player.STATE_ENDED && current?.kind != LIVE) {
                    current?.let { markDone(it.url) }
                    // série : on enchaîne tout seul sur l'épisode suivant
                    if (!playNextEpisode() && screen == "player") back()
                }
            }
        })
    }

    // ======================= Navigation entre écrans =======================

    /** Journal des étapes clés (lu par les tests automatiques, invisible pour l'utilisateur). */
    /**
     * Vrai plein écran : certaines box affichent en permanence la barre de navigation Android
     * par-dessus l'application. On la masque, elle revient d'un geste ou d'un appui si besoin.
     */
    private fun immersive() {
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
    }

    private fun trace(msg: String) = Log.i("SoleaTest", msg)

    private fun show(name: String, push: Boolean = true) {
        trace("screen=$name")
        if (screen.isNotEmpty()) currentFocus?.let { lastFocus[screen] = it }
        if (push && screen.isNotEmpty() && screen != name && screen != "loading" && screen != "login") stack.add(screen)
        screen = name
        screens.forEach { (k, v) -> v.visibility = if (k == name) View.VISIBLE else View.GONE }
        when (name) {
            "player" -> PlayerView.switchTargetView(player, previewView, fullView)
            "browse" -> {
                PlayerView.switchTargetView(player, fullView, previewView)
                if (mode != LIVE) stopPlayback()
                listView.adapter?.notifyDataSetChanged()
                if (mode == LIVE) showEpg(current?.takeIf { it.kind == LIVE } ?: shown.firstOrNull())
            }
            "home" -> { stopPlayback(); refreshHome() }
            "detail" -> { stopPlayback(); refreshDetailButtons(); epsView.adapter?.notifyDataSetChanged() }
            else -> stopPlayback()
        }
        val f = lastFocus[name]
        screens[name]!!.post {
            if (f != null && f.isShown) f.requestFocus() else defaultFocus(name)?.requestFocus()
        }
    }

    private fun defaultFocus(name: String): View? = when (name) {
        "home" -> findViewById(R.id.t_live)
        "browse" -> listView.getChildAt(0) ?: catsView.getChildAt(0)
        "detail" -> findViewById(R.id.d_play)
        "login" -> findViewById(R.id.lg_xt)
        "grid" -> gridView.getChildAt(0)
        "epg" -> epgRows.getChildAt(0)?.findViewById<android.view.ViewGroup>(R.id.r_progs)?.getChildAt(0)
        else -> null
    }

    /**
     * Retour pendant un film ou un épisode : on demande avant de sortir, et on dit clairement
     * que la place est gardée. Une sortie par mégarde en plein film est vite arrivée.
     */
    private fun askLeave() {
        val c = current
        if (screen != "player" || sideOpen() || c == null || c.kind == LIVE || player.currentPosition < 60_000) {
            back(); return
        }
        saveProgress()
        // un replay est écarté de « Reprendre », de « Récents » et de l'accueil : il repart
        // toujours de zéro. Promettre le contraire était un mensonge pour ce seul cas.
        val replay = c.id.startsWith("replay")
        AlertDialog.Builder(this)
            .setTitle("Quitter la lecture ?")
            .setMessage("Tu es à ${fmtTime(player.currentPosition)}. " + (if (replay)
                "Un replay ne se reprend pas : en revenant, il repartira du début."
            else "Soléa garde ta place et te la reproposera sur l'accueil."))
            .setPositiveButton(if (replay) "Quitter" else "Reprendre plus tard") { _, _ -> back() }
            .setNegativeButton("Continuer à regarder", null)
            .show()
    }

    private fun back() {
        if (screen == "player" && sideOpen()) { closeSide(); return }
        if (screen == "grid" && gridHistory.isNotEmpty()) {
            val g = gridHistory.removeAt(gridHistory.size - 1)
            showGrid(g, false)
            return
        }
        when (screen) {
            "loading" -> return
            "player" -> saveProgress()
        }
        val prev = if (stack.isEmpty()) null else stack.removeAt(stack.size - 1)
        when {
            prev != null -> show(prev, false)
            screen == "home" || profiles.isEmpty() -> finish()
            else -> show("home", false)
        }
    }

    private fun stopPlayback() {
        saveProgress()
        // le minuteur de fin et ses bandeaux n'ont rien à faire en dehors du lecteur
        ui.removeCallbacks(endTick)
        ui.removeCallbacks(introTimeout)
        // ni la surveillance du flux ni un numéro en attente : sinon la lecture repart toute
        // seule sur l'accueil, et en arrière-plan elle reprend le créneau de l'abonnement
        ui.removeCallbacks(watchdog)
        ui.removeCallbacks(zapGo)
        zapNum = ""
        if (introPrompt || nextEp != null) {
            introPrompt = false; nextEp = null; status.visibility = View.GONE
        }
        player.stop()
    }

    // ======================= En-têtes =======================

    private fun setupHeaders() {
        for (s in screens.values) {
            s.findViewById<View?>(R.id.h_search)?.setOnClickListener { askSearch() }
            s.findViewById<View?>(R.id.h_lists)?.setOnClickListener { playlistsScreen() }
            s.findViewById<View?>(R.id.h_settings)?.setOnClickListener { settingsScreen() }
            s.findViewById<View?>(R.id.h_back)?.setOnClickListener { back() }
            s.findViewById<View?>(R.id.p_back)?.let { it.setOnClickListener { back() }; zoom(it, 1.1f) }
            s.findViewById<View?>(R.id.h_logo)?.setOnClickListener { goHome() }
            if (s === screens["home"]) s.findViewById<View?>(R.id.h_back)?.visibility = View.GONE
            listOf(R.id.h_back, R.id.h_search, R.id.h_lists, R.id.h_settings, R.id.h_logo).forEach { id -> s.findViewById<View?>(id)?.let { zoom(it, 1.1f) } }
        }
    }

    /** Clic sur « Soléa » : retour direct à l'accueil, depuis n'importe quel écran. */
    private fun goHome() {
        if (screen == "login" || screen == "loading" || profiles.isEmpty()) return
        if (screen == "home") return
        gridHistory.clear()
        stack.clear()
        saveProgress()
        show("home", false)
    }

    private fun crumb(screenName: String, text: String) {
        screens[screenName]!!.findViewById<TextView>(R.id.h_crumb).text = if (text.isEmpty()) "" else "/  $text"
    }

    // ======================= Connexion =======================

    private fun setupLogin() {
        val r = screens["login"]!!
        r.findViewById<View>(R.id.lg_xt).setOnClickListener { loginXtream = true; refreshLogin() }
        r.findViewById<View>(R.id.lg_m3u).setOnClickListener { loginXtream = false; refreshLogin() }
        r.findViewById<View>(R.id.lg_go).setOnClickListener { submitLogin() }
        r.findViewById<EditText>(R.id.lg_url).apply {
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { _, id, ev ->
                if (id == android.view.inputmethod.EditorInfo.IME_ACTION_GO || id == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                    (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) {
                    submitLogin(); true
                } else false
            }
        }
        r.findViewById<View>(R.id.lg_demo).setOnClickListener {
            profiles += Profile("Chaînes gratuites", false, "", "", DEFAULT_URL, "")
            use(profiles.size - 1)
        }
        r.findViewById<View>(R.id.lg_cancel).setOnClickListener { back() }
    }

    private fun editProfile(index: Int?) {
        editing = index
        val p = index?.let { profiles[it] }
        val r = screens["login"]!!
        r.findViewById<TextView>(R.id.lg_title).text = if (p == null) "Ajouter une playlist" else "Modifier « ${p.name} »"
        r.findViewById<EditText>(R.id.lg_name).setText(p?.name ?: "")
        r.findViewById<EditText>(R.id.lg_user).setText(p?.user ?: "")
        r.findViewById<EditText>(R.id.lg_pass).setText(p?.pass ?: "")
        r.findViewById<EditText>(R.id.lg_url).setText(p?.url ?: "")
        r.findViewById<View>(R.id.lg_demo).visibility = if (profiles.isEmpty()) View.VISIBLE else View.GONE
        r.findViewById<View>(R.id.lg_cancel).visibility = if (profiles.isEmpty()) View.GONE else View.VISIBLE
        loginXtream = p?.xtream ?: true
        refreshLogin()
        lastFocus.remove("login")
        show("login")
    }

    private fun refreshLogin() {
        val r = screens["login"]!!
        r.findViewById<View>(R.id.lg_xt).isSelected = loginXtream
        r.findViewById<View>(R.id.lg_m3u).isSelected = !loginXtream
        r.findViewById<View>(R.id.lg_creds).visibility = if (loginXtream) View.VISIBLE else View.GONE
        r.findViewById<TextView>(R.id.lg_url_label).text = if (loginXtream) "URL du serveur" else "Lien de la playlist M3U"
        r.findViewById<EditText>(R.id.lg_url).hint = if (loginXtream) "http://serveur.com:8080" else "https://…/playlist.m3u"
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        currentFocus?.let { imm.hideSoftInputFromWindow(it.windowToken, 0) }
    }

    private fun submitLogin() {
        hideKeyboard()
        val r = screens["login"]!!
        val user = r.findViewById<EditText>(R.id.lg_user).text.toString().trim()
        val pass = r.findViewById<EditText>(R.id.lg_pass).text.toString().trim()
        val url = r.findViewById<EditText>(R.id.lg_url).text.toString().trim()
        val name = r.findViewById<EditText>(R.id.lg_name).text.toString().trim()
            .ifEmpty { if (loginXtream && user.isNotEmpty()) user else "Ma TV" }
        val err = when {
            url.isEmpty() -> if (loginXtream) "Entre l'URL du serveur" else "Entre le lien de la playlist"
            loginXtream && (user.isEmpty() || pass.isEmpty()) -> "Entre ton nom d'utilisateur et ton mot de passe"
            else -> null
        }
        if (err != null) {
            toast(err)
            return
        }
        val idx = editing
        val p = Profile(name, loginXtream, user, pass, url, idx?.let { profiles[it].epg } ?: "")
        if (idx == null) {
            profiles += p
            use(profiles.size - 1)
        } else {
            profiles[idx] = p
            use(idx)
        }
    }

    private fun saveProfiles() {
        val arr = JSONArray()
        profiles.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("profiles", arr.toString()).putInt("active", active).apply()
    }

    private fun use(i: Int) {
        active = i
        saveProfiles()
        loadProfile(profiles[i])
    }

    private var splashShown = false

    /** Animation d'ouverture (une fois par lancement), puis le texte de chargement apparaît doucement. */
    private fun playSplash() {
        val r = screens["loading"]!!
        val sp = r.findViewById<SplashView>(R.id.ld_splash)
        val txt = r.findViewById<View>(R.id.ld_text)
        val spin = r.findViewById<View>(R.id.ld_spin)
        if (splashShown) { sp.finish(); txt.alpha = 1f; spin.alpha = 1f; return }
        splashShown = true
        txt.alpha = 0f; spin.alpha = 0f
        sp.start()
        txt.animate().alpha(1f).setStartDelay(2100).setDuration(400).start()
        spin.animate().alpha(1f).setStartDelay(2300).setDuration(400).start()
    }

    private fun loadProfile(p: Profile) {
        stack.clear()
        screens["loading"]!!.findViewById<TextView>(R.id.ld_text).text =
            "Connexion à « ${p.name} »… chargement des chaînes, films et séries"
        show("loading", false)
        val animated = !splashShown
        playSplash()
        val t0 = System.currentTimeMillis()
        thread {
            try {
                val x = if (p.xtream) Xtream(p.url, p.user, p.pass, prefs.getBoolean("forceTs", false)) else null
                val lg = x?.login()
                val pl = if (x == null) M3u.parse(Net.text(p.url)) else null
                // laisser l'animation d'ouverture se terminer avant d'afficher l'accueil
                val wait = 2400 - (System.currentTimeMillis() - t0)
                if (animated && wait > 0) Thread.sleep(wait)
                runOnUiThread {
                    if (pl != null && pl.items.isEmpty()) {
                        loginFailed(p, "aucune chaîne trouvée dans cette playlist")
                        return@runOnUiThread
                    }
                    xt = x
                    cache.clear(); epgShort.clear(); epgAskedAt.clear(); epgUrlPending = ""
                    // on change de compte : plus rien de l'ancien, et tout chargement en vol est périmé.
                    // loadGen protège les catégories et la recherche : sans lui, un chargement de
                    // l'ancien compte revenait remplir le cache du nouveau, avec ses propres flux.
                    loadGen++
                    liveAll = emptyList(); liveNums = emptyMap(); liveTruncated = false
                    val gen = ++liveGen
                    if (lg != null) {
                        accountInfo = lg.info
                        expiry = lg.expiry
                        live = emptyList(); movies = emptyList(); series = emptyList()
                        catList = mapOf(LIVE to lg.live, MOVIE to lg.vod, SERIES to lg.series)
                    } else if (pl != null) {
                        accountInfo = ""
                        expiry = ""
                        live = pl.items.filter { it.kind == LIVE }
                        live.forEachIndexed { i, c -> c.num = i + 1 }
                        liveNums = live.associate { it.favKey to it.num }
                        movies = pl.items.filter { it.kind == MOVIE }
                        series = pl.items.filter { it.kind == SERIES }
                        catList = listOf(LIVE, MOVIE, SERIES).associateWith { k ->
                            mList(k).map { it.group }.distinct().map { Cat(it, it) }
                        }
                    }
                    epg = emptyMap()
                    unlocked.clear()
                    xt?.let { trace("rubrics=${it.rubricSummary()}") }
                    trace("cats live=${catList[LIVE].orEmpty().size} adult=${catList.values.flatten().any { Names.ADULT.containsMatchIn(it.name) }}")

                    lastFocus.clear()
                    show("home", false)
                    stack.clear()
                    if (!prefs.getBoolean("countriesAsked", false) && countriesAll().size >= 5) countriesMenu(first = true)
                    else if (intent?.getStringExtra("solea_url") == null) checkUpdate(false)
                    if (prefs.getBoolean("autostart", false)) {
                        // jamais de reprise automatique sur une chaîne verrouillée : personne n'est là pour le code
                        lastLive()?.takeIf(::visible)?.let { play(it); goFull() }
                    }
                    // M3U : guide XMLTV complet, les chaînes sont déjà là. Xtream : `live` reste vide,
                    // le XMLTV n'est chargé qu'une fois la liste complète arrivée en fond (plus bas),
                    // sans quoi ses clés seraient vides et il ne garderait aucun programme.
                    val epgUrl = p.epg.ifEmpty { pl?.epgUrl ?: "" }
                    if (epgUrl.isNotEmpty()) {
                        if (live.isNotEmpty()) loadEpg(epgUrl)
                        else if (lg != null) epgUrlPending = epgUrl
                    }
                    // chargée en fond : le zapping par numéro et les rappels en ont besoin
                    if (lg != null) {
                        fun charger(essai: Int) {
                            thread {
                                val all = try { x.allLive() } catch (e: Exception) { trace("liveAll ko $e"); null }
                                runOnUiThread {
                                    if (gen != liveGen) return@runOnUiThread
                                    if (all.isNullOrEmpty()) {
                                        // réseau capricieux : on retente, au lieu de rester vide pour toujours
                                        if (essai < 3) ui.postDelayed({ if (gen == liveGen) charger(essai + 1) }, 15_000L * essai)
                                        else {
                                            // le dire franchement : sans cette liste, ni numéros ni rappels
                                            liveFailed = true
                                            epgUrlPending = ""
                                            showStatus("Liste complète des chaînes indisponible : le zapping par numéro " +
                                                "et les rappels ne fonctionneront pas. Vérifie la connexion puis rouvre Soléa.", 8_000)
                                        }
                                    } else {
                                        liveFailed = false
                                        liveAll = all
                                        liveNums = all.associate { it.favKey to it.num }
                                        trace("liveAll=${all.size}")
                                        // la liste est là : le lien du guide TV peut enfin servir
                                        if (epgUrlPending.isNotEmpty()) {
                                            val u = epgUrlPending
                                            epgUrlPending = ""
                                            loadEpg(u)
                                        }
                                        liveTruncated = all.size >= 20000
                                        if (all.size >= 20000) showStatus(
                                            "Catalogue très grand : seules les ${all.size} premières chaînes ont un numéro.", 6_000)
                                        if (screen == "browse" && mode == LIVE) listView.adapter?.notifyDataSetChanged()
                                    }
                                }
                            }
                        }
                        charger(1)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { loginFailed(p, e.message ?: "erreur inconnue") }
            }
        }
    }

    private fun loginFailed(p: Profile, why: String) {
        trace("loginFailed $why")
        editProfile(active)
        AlertDialog.Builder(this)
            .setTitle("Connexion impossible")
            .setMessage("« ${p.name} » : $why.\n\nVérifie l'URL, le nom d'utilisateur et le mot de passe.")
            .setPositiveButton("Réessayer") { _, _ -> use(active) }
            .setNegativeButton("Corriger", null)
            .apply { if (profiles.size > 1) setNeutralButton("Autre playlist") { _, _ -> playlistsScreen() } }
            .show()
    }

    /**
     * Charge le guide XMLTV et ne garde que les chaînes de la playlist. `channels()` et non `live` :
     * en Xtream les chaînes arrivent dans `liveAll`, et avec `live` les clés étaient toutes vides.
     */
    private fun loadEpg(url: String) {
        val keys = channels().map { it.key }.toHashSet()
        if (keys.isEmpty()) {
            trace("epg keys=0")
            showStatus("Guide TV : la liste des chaînes n'est pas encore chargée, réessaie dans un instant.", 6_000)
            return
        }
        val gen = liveGen
        thread {
            try {
                val guide = Net.open(url).use { Epg.load(it, keys) }
                val map = guide.map
                runOnUiThread {
                    // playlist changée entre-temps : ce guide-là n'est plus le bon
                    if (gen != liveGen) return@runOnUiThread
                    epg = map
                    trace("epg channels=${map.size}/${keys.size} tronque=${guide.tronque} coupe=${guide.coupeChaine}")
                    // un guide qui se charge sans correspondre à aucune chaîne ressemblait
                    // exactement à un guide absent : on le dit, sinon le lien semble ignoré
                    when {
                        map.isEmpty() -> showStatus(
                            "Guide TV chargé, mais aucune de tes chaînes n'y figure : ce lien XMLTV ne " +
                                "correspond pas à cette playlist.", 12_000)
                        // le plafond global ampute vraiment le guide : le taire laisserait croire
                        // que le fournisseur ne publie rien pour les chaînes restées vides
                        guide.tronque -> showStatus(
                            "Guide TV trop volumineux pour cet appareil : ${map.size} chaînes sur " +
                                "${keys.size} ont un programme, le reste a été écarté faute de mémoire.", 12_000)
                        // une chaîne très chargée coupée avant la fin n'est pas un manque de mémoire :
                        // l'annoncer comme tel serait une fausse alerte sur un guide par ailleurs complet
                        guide.coupeChaine -> showStatus(
                            "Guide TV chargé. Les chaînes les plus chargées s'arrêtent avant la fin " +
                                "des 36 h.", 8_000)
                    }
                    if (screen == "browse") listView.adapter?.notifyDataSetChanged()
                    if (screen == "home") refreshHome()
                    if (screen == "epg") epgRows.adapter?.notifyDataSetChanged()
                }
            } catch (e: Throwable) {
                // Throwable et non Exception : un gros XMLTV lève un OutOfMemoryError, qui est un
                // Error. Non attrapé, il tuait le fil et fermait l'application à chaque ouverture,
                // puisque le lien du guide est enregistré dans le profil.
                val quoi = if (e is OutOfMemoryError)
                    "Guide TV trop volumineux pour la mémoire de cet appareil : il n'a pas pu être chargé. " +
                        "Les chaînes et la lecture fonctionnent normalement."
                else "Guide TV indisponible (${e.message})"
                trace("epg ko $e")
                runOnUiThread {
                    if (gen != liveGen) return@runOnUiThread
                    epg = emptyMap()
                    showStatus(quoi, 12_000)
                }
            }
        }
    }

    // ======================= Accueil =======================

    private fun setupHome() {
        val r = screens["home"]!!
        r.findViewById<View>(R.id.t_live).setOnClickListener { openBrowse(LIVE) }
        r.findViewById<View>(R.id.t_movies).setOnClickListener {
            when {
                // « Continuer » ne contenait souvent que des épisodes : la tuile Films
                // emmenait alors sur des séries et le catalogue devenait inaccessible
                catList[MOVIE].isNullOrEmpty() -> toast("Pas de films dans cette playlist")
                else -> openBrowse(MOVIE)
            }
        }
        r.findViewById<View>(R.id.t_series).setOnClickListener {
            if (catList[SERIES].isNullOrEmpty()) toast("Pas de séries dans cette playlist") else openBrowse(SERIES)
        }
        r.findViewById<View>(R.id.m_guide).setOnClickListener { epgScreen() }
        r.findViewById<View>(R.id.m_favs).setOnClickListener { favScreen() }
        r.findViewById<View>(R.id.m_search).setOnClickListener { askSearch() }
        r.findViewById<View>(R.id.m_account).setOnClickListener { accountScreen() }
        listOf(R.id.t_live, R.id.t_movies, R.id.t_series).forEach { zoom(r.findViewById(it), 1.04f) }
        listOf(R.id.m_guide, R.id.m_favs, R.id.m_search, R.id.m_account).forEach { zoom(r.findViewById(it), 1.05f) }
    }

    private fun refreshHome() {
        val r = screens["home"]!!
        crumb("home", "")
        fun count(k: Int, unit: String, none: String): String {
            val cats = catList[k].orEmpty()
            return when {
                cats.isEmpty() -> none
                xt == null -> "${mList(k).size} $unit"
                else -> "${cats.size} catégories"
            }
        }
        // Reprendre : jusqu'à quatre films ou épisodes commencés, cliquables à la télécommande
        val resume = r.findViewById<android.widget.LinearLayout>(R.id.resume_items)
        val inProg = inProgress().take(4)
        r.findViewById<View>(R.id.resume_row).visibility = if (inProg.isEmpty()) View.GONE else View.VISIBLE
        resume.removeAllViews()
        for (item in inProg) {
            val titre = TextView(this).apply {
                text = item.name
                setTextColor(col(R.color.ink))
                textSize = 15f
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            // chaque tuile montre aussi où on en est : la barre jaune doit se voir partout
            val barre = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = (progressOf(item.url) * 100).toInt()
                progressDrawable = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.progress)
            }
            val tile = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(dp(14f).toInt(), dp(12f).toInt(), dp(14f).toInt(), dp(12f).toInt())
                setBackgroundResource(R.drawable.hero_card_bg)
                isFocusable = true
                addView(titre, android.widget.LinearLayout.LayoutParams(-1, -2))
                addView(barre, android.widget.LinearLayout.LayoutParams(-1, dp(4f).toInt()).apply {
                    topMargin = dp(8f).toInt()
                })
                setOnFocusChangeListener { _, f -> titre.setTextColor(if (f) col(R.color.onsun) else col(R.color.ink)) }
                // sans goFull(), la lecture démarrait en restant sur l'aperçu caché : du son et un écran noir
                // playGuarded et non play : un film d'une catégorie verrouillée restait dans
                // « Reprendre » et repartait sans demander le code, alors que partout ailleurs
                // (zapping, guide, listes, bandeau d'accueil) il est bien protégé
                setOnClickListener { playGuarded(item) }
            }
            resume.addView(tile, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12f).toInt()
            })
        }
        r.findViewById<TextView>(R.id.home_movies_count).text = count(MOVIE, "films", "Aucun film")
        r.findViewById<TextView>(R.id.home_series_count).text = count(SERIES, "séries", "Aucune série")

        // une chaîne verrouillée ne s'annonce pas par son nom sur l'écran d'accueil
        val c = lastLive()?.takeIf(::visible)
        r.findViewById<TextView>(R.id.home_live_extra).text =
            c?.let { "Dernière : ${it.name}" + (nowNext(it).first?.let { n -> " · ${n.title}" } ?: "") } ?: "Choisis une chaîne pour commencer"
        // un épisode n'est pas un film : chaque carte annonce ce qui la concerne vraiment
        val v = recentItems.firstOrNull {
            it.kind == MOVIE && !it.id.startsWith("ep") && !it.id.startsWith("replay") && !isDone(it.url)
        }
        r.findViewById<TextView>(R.id.home_movies_extra).text =
            if (v != null) "Reprendre : ${v.name}" else "Reprise auto là où tu t'es arrêté"
        val e = recentItems.firstOrNull { it.id.startsWith("ep") && !isDone(it.url) }
        r.findViewById<TextView>(R.id.home_series_extra).text = when {
            e != null -> "Reprendre : ${e.name}"
            xt != null -> "Toutes les saisons et épisodes"
            else -> "${catList[SERIES].orEmpty().size} catégories"
        }
        r.findViewById<TextView>(R.id.home_live_count).text = count(LIVE, "chaînes", "Aucune chaîne")

        // bandeau « Reprendre » : le dernier programme regardé
        // Ce qu'on propose de reprendre : d'abord un film ou un épisode commencé et pas fini,
        // puis le dernier film ou épisode ouvert même sans position, et seulement en dernier
        // recours une chaîne — on ne veut pas voir W9 à la place de sa série.
        val h = inProgress().firstOrNull()
            ?: recentItems.firstOrNull {
                it.kind == MOVIE && !it.id.startsWith("replay") && !isDone(it.url)
            }
            ?: recentItems.firstOrNull { it.kind == LIVE }
        val bloc = r.findViewById<View>(R.id.hero_block)
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val hello = if (hour in 5..17) "Bonjour" else "Bonsoir"
        val bar = r.findViewById<View>(R.id.hero_bar)
        if (h == null) {
            r.findViewById<TextView>(R.id.hero_label).text = hello
            r.findViewById<TextView>(R.id.hero_title).text = "Bienvenue sur Soléa"
            r.findViewById<TextView>(R.id.hero_sub).text = "Choisis une chaîne, un film ou une série pour commencer."
            bar.visibility = View.GONE
            bloc.isFocusable = false
            bloc.setOnClickListener(null)
            bloc.setBackgroundResource(0)
        } else {
            r.findViewById<TextView>(R.id.hero_label).text = if (h.kind == LIVE) "$hello · tu regardais" else "Reprendre"
            r.findViewById<TextView>(R.id.hero_title).text = h.name
            r.findViewById<TextView>(R.id.hero_sub).text =
                if (h.kind == LIVE) (nowNext(h).first?.title ?: "En direct maintenant") else h.group
            val pr = if (h.kind == LIVE) 0f else progressOf(h.url)
            bar.visibility = if (pr in 0.01f..0.97f) View.VISIBLE else View.GONE
            r.findViewById<View>(R.id.hero_fill).layoutParams.width = (220 * resources.displayMetrics.density * pr).toInt()
            r.findViewById<View>(R.id.hero_fill).requestLayout()
            // le bandeau est un vrai bouton : un appui et on repart où on s'était arrêté
            if (h.kind != LIVE) {
                val min = (getPos(h.url) / 60_000).toInt()
                r.findViewById<TextView>(R.id.hero_sub).text =
                    if (min > 0) "${h.group} · reprise à $min min" else h.group
            }
            bloc.isFocusable = true
            bloc.setOnFocusChangeListener { v, f -> v.setBackgroundResource(if (f) R.drawable.hero_card_bg else 0) }
            bloc.setOnClickListener { playGuarded(h) }
        }

        // carte « direct » : la chaîne en cours et les trois prochaines émissions
        val card = r.findViewById<android.widget.LinearLayout>(R.id.hero_card)
        if (c == null) {
            card.visibility = View.GONE
        } else {
            card.visibility = View.VISIBLE
            fetchEpg(c)
            val t = System.currentTimeMillis()
            val list = epgOf(c)
            val cur = list.firstOrNull { it.start <= t && t < it.stop }
            val next = list.filter { it.start > t }.take(3)
            r.findViewById<TextView>(R.id.hc_name).text = c.name
            r.findViewById<TextView>(R.id.hc_now).text =
                cur?.let { "${hhmm.format(it.start)} · ${it.title}" } ?: "Pas de programme disponible"
            val times = listOf(R.id.hc_t1, R.id.hc_t2, R.id.hc_t3)
            val titles = listOf(R.id.hc_p1, R.id.hc_p2, R.id.hc_p3)
            for (i in 0..2) {
                val pr = next.getOrNull(i)
                r.findViewById<TextView>(times[i]).text = pr?.let { hhmm.format(it.start) } ?: ""
                r.findViewById<TextView>(titles[i]).text = pr?.title ?: ""
            }
        }

        val p = profiles.getOrNull(active)
        r.findViewById<TextView>(R.id.f_left).text =
            p?.let { "Playlist : ${it.name} · ${if (it.xtream) "Xtream Codes" else "M3U"}" } ?: ""
        r.findViewById<TextView>(R.id.f_right).text =
            if (expiry.isNotEmpty()) "Abonnement actif jusqu'au $expiry" else ""
    }

    private fun lastVod(): Item? = try {
        prefs.getString("lastVod", null)?.let { Item.from(JSONObject(it)) }
    } catch (e: Exception) {
        null
    }

    // ======================= Listes : direct, films, séries, recherche =======================

    /**
     * Le vivier où chercher une autre version d'un film ou d'un épisode : la playlist en M3U,
     * et en Xtream les catégories déjà ouvertes, puisque `movies` et `series` y restent vides.
     * Sans cela la bascule automatique 4K → HD ne trouvait jamais rien.
     */
    private fun vodPool(kind: Int): List<Item> =
        if (xt == null) mList(kind) else cache.filterKeys { it.startsWith("$kind:") }.values.flatten()

    private fun mList(kind: Int): List<Item> = when (kind) {
        LIVE -> live
        MOVIE -> movies
        else -> series
    }

    private fun lastLive(): Item? = try {
        prefs.getString("lastLiveItem", null)?.let { Item.from(JSONObject(it)) }
    } catch (e: Exception) {
        null
    }

    private fun readItems(key: String): List<Item> = try {
        val a = JSONArray(prefs.getString(key, "[]"))
        (0 until a.length()).map { Item.from(a.getJSONObject(it)) }
    } catch (e: Exception) {
        emptyList()
    }

    private fun writeItems(key: String, items: Collection<Item>) {
        val a = JSONArray()
        items.forEach { a.put(it.toJson()) }
        prefs.edit().putString(key, a.toString()).apply()
    }

    /** Pays d'une catégorie nettoyée (« FR · Euro Sport » → « FR »). */
    private fun countryOf(cat: String): String? {
        val i = cat.indexOf(" · ")
        return if (i in 1..9) cat.substring(0, i) else null
    }

    /** Pays présents dans le catalogue, du plus fourni au moins fourni. */
    private fun countriesAll(): List<Pair<String, Int>> =
        catList.values.flatten().mapNotNull { countryOf(it.name) }.groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }.map { it.key to it.value }

    private fun countryOk(cat: String): Boolean {
        val sel = prefs.getStringSet("countries", emptySet()) ?: emptySet()
        if (sel.isEmpty()) return true
        val c = countryOf(cat) ?: return true
        return c in sel
    }

    private fun countriesLabel(): String {
        val sel = prefs.getStringSet("countries", emptySet()) ?: emptySet()
        return if (sel.isEmpty()) "tous" else sel.sorted().joinToString(", ")
    }

    /** Choix des pays affichés (catégories des autres pays masquées). */
    private fun countriesMenu(first: Boolean = false) {
        val all = countriesAll()
        if (all.isEmpty()) { toast("Ta playlist ne range pas ses catégories par pays"); return }
        val sel = (prefs.getStringSet("countries", emptySet()) ?: emptySet()).ifEmpty { if (first) setOf("FR") else emptySet() }
        val names = all.map { (c, n) -> "$c   ($n catégories)" }.toTypedArray()
        val checked = BooleanArray(all.size) { all[it].first in sel }
        AlertDialog.Builder(this)
            .setTitle(if (first) "Quels pays veux-tu voir ?" else "Pays affichés")
            .setMultiChoiceItems(names, checked) { _, i, on -> checked[i] = on }
            .setPositiveButton("Enregistrer") { _, _ ->
                val chosen = all.indices.filter { checked[it] }.map { all[it].first }.toSet()
                prefs.edit().putStringSet("countries", chosen).putBoolean("countriesAsked", true).apply()
                trace("countries=${chosen.sorted()}")
                toast(if (chosen.isEmpty()) "Tous les pays sont affichés" else "Pays affichés : ${chosen.sorted().joinToString(", ")}")
                // on arrive toujours depuis les Réglages : sans refreshGrid la ligne « Pays
                // affichés » continuait d'annoncer « Tous » juste après l'enregistrement
                if (screen == "home") refreshHome() else if (screen == "grid") refreshGrid()
            }
            .setNeutralButton("Tout afficher") { _, _ ->
                prefs.edit().putStringSet("countries", emptySet()).putBoolean("countriesAsked", true).apply()
                toast("Tous les pays sont affichés")
                if (screen == "home") refreshHome() else if (screen == "grid") refreshGrid()
            }
            .show()
    }

    /** Avancement d'une série : celui du dernier épisode commencé et pas terminé. */
    /**
     * Le dernier épisode d'une série qu'il reste à reprendre. Un seul lieu de vérité : la vignette,
     * la barre d'avancement et la fiche doivent toutes désigner le même épisode, sans quoi la
     * vignette annonce « Reprendre S2 E4 » et la fiche s'ouvre sur la saison 3.
     */
    private fun resumeEpisode(serieName: String): Item? = recentItems.firstOrNull {
        it.id.startsWith("ep") && it.group == serieName && !isDone(it.url)
    }

    private fun seriesProgress(s: Item): Float = resumeEpisode(s.name)?.let { progressOf(it.url) } ?: 0f

    /** « S2 E4 » du dernier épisode commencé d'une série, vide s'il n'y en a pas. */
    private fun seriesResumeLabel(s: Item): String =
        resumeEpisode(s.name)?.let { Regex("S\\d+ E\\d+").find(it.name)?.value } ?: ""

    /** Vu jusqu'au bout : on ne le propose plus sur l'accueil. */
    /** Marqué « vu » explicitement. À lire sans passer par la position, que markDone efface. */
    private fun doneFlag(url: String) =
        prefs.getBoolean("done:${pkey(url)}", false) ||
            prefs.getBoolean("done:${pkeyShort(url)}", false) ||
            prefs.getBoolean("done:$url", false)

    private fun isDone(url: String) = doneFlag(url) || progressOf(url) > DONE_AT

    /** Oublie le marquage « vu » : on recommence, le contenu doit pouvoir se reprendre à nouveau. */
    private fun clearDone(url: String) {
        prefs.edit().remove("done:${pkey(url)}").remove("done:${pkeyShort(url)}")
            .remove("done:$url").apply()
    }

    /** Marque un film ou un épisode comme terminé et oublie sa position. */
    private fun markDone(url: String) {
        prefs.edit().putBoolean("done:${pkey(url)}", true)
            .remove("pos:${pkey(url)}").remove("pos:${pkeyShort(url)}").remove("pos:$url").apply()
    }

    /**
     * Ménage au démarrage. Pourquoi : chaque film ou épisode ouvert laisse derrière lui une
     * position, une durée et parfois un marquage « vu », et rien ne les effaçait jamais.
     * SharedPreferences relit tout le fichier au lancement de l'app : sur un Fire TV Stick, les
     * entrées mortes se paient en temps de démarrage, à chaque ouverture.
     *
     * On ne retire que ce que plus aucun écran ne peut lire. Une barre jaune qui disparaît ou une
     * reprise qui repart du générique seraient bien pires qu'un fichier un peu gros : tout ce qui
     * touche aux récents, aux favoris, au dernier film et à la dernière chaîne est protégé en
     * bloc, et les marquages « vu » ne sont jamais touchés — ce sont eux, et eux seuls, qui disent
     * quel épisode reste à voir d'une série dont les épisodes sont sortis des récents depuis
     * longtemps.
     */
    private fun pruneProgress() {
        val all = prefs.all
        if (all.size < PRUNE_FROM) return
        // ce qui reste à portée de l'utilisateur, ramené à la famille de clés (les trois formes
        // successives désignent le même contenu : getPos et getDur les lisent toutes les trois)
        val vivants = HashSet<String>()
        val groupes = HashSet<String>()
        for (i in favItems.values + recentItems + listOfNotNull(lastVod(), lastLive(), current)) {
            if (i.url.isNotEmpty()) { vivants += famille(pkey(i.url)); vivants += famille(i.url) }
            groupes += i.group
            if (i.kind == SERIES) groupes += i.name
        }
        // positions et marquages réellement présents, quelle que soit la forme de leur clé
        val avecPos = HashSet<String>()
        val vus = HashSet<String>()
        for (k in all.keys) {
            if (k.startsWith("pos:")) avecPos += famille(k.removePrefix("pos:"))
            else if (k.startsWith("done:")) vus += famille(k.removePrefix("done:"))
        }
        val e = prefs.edit()
        var n = 0
        for (k in all.keys) {
            val garder = when {
                k.startsWith("dur:") -> {
                    val f = famille(k.removePrefix("dur:"))
                    // une durée sans position ni « vu » n'est lue par personne : la reprise, la barre
                    // d'avancement et « épisode suivant » partent tous de la position. Et le serveur
                    // la réannonce dès qu'on rouvre le contenu.
                    f in vivants || f in avecPos || f in vus
                }
                k.startsWith("pos:") -> {
                    val f = famille(k.removePrefix("pos:"))
                    // position éclipsée par un « vu » : ni resumePos ni progressOf ne la regarderont
                    // plus, tous deux s'arrêtent au marquage
                    f in vivants || f !in vus
                }
                // repère de générique d'une série qu'on ne suit plus : un seul appui le réapprend
                k.startsWith("intro:") -> k.removePrefix("intro:") in groupes
                else -> true
            }
            if (!garder) { e.remove(k); n++ }
        }
        if (n > 0) { e.apply(); trace("prune $n/${all.size}") }
    }

    /** Les trois formes de clé d'un même contenu ramenées à un seul identifiant, pour les compter ensemble. */
    private fun famille(cle: String): String =
        if (cle.contains("://")) pkeyShort(cle) else cle.substringAfter('|')

    /**
     * À reprendre : films et épisodes commencés, pas terminés, du plus récent au plus ancien,
     * avec une seule entrée par série — on ne veut pas quatre épisodes de la même série à l'accueil.
     */
    private fun inProgress(): List<Item> = recentItems
        .filter {
            it.kind == MOVIE && !it.id.startsWith("replay") &&
                // au moins trente secondes vues : marche aussi quand le serveur ne donne pas la durée
                !isDone(it.url) && getPos(it.url) > 30_000
        }
        .distinctBy { if (it.id.startsWith("ep")) it.group else it.favKey }

    private fun catId(kind: Int, name: String) = catList[kind]?.firstOrNull { it.name == name }?.id

    /** Contenu d'une catégorie : immédiat en M3U, chargé à la demande (puis gardé en cache) en Xtream. */
    private fun itemsFor(kind: Int, cat: String, cb: (List<Item>) -> Unit) {
        when {
            kind == SEARCH -> cb(searchResults)
            cat == FAV -> cb(favList(kind))
            // un épisode est stocké comme un film : on le sort de la rubrique Films,
            // et dans Séries on montre la série plutôt que l'épisode
            cat == RECENT && kind == MOVIE -> cb(recentItems.filter {
                it.kind == MOVIE && !it.id.startsWith("ep") && !it.id.startsWith("replay")
            })
            // en Xtream la liste des séries est vide : à défaut de la fiche, on garde l'épisode,
            // qui reste lisible d'un clic
            cat == RECENT && kind == SERIES -> cb(
                (recentItems.filter { it.kind == SERIES } +
                    recentItems.filter { it.id.startsWith("ep") }
                        .map { e -> series.firstOrNull { it.name == e.group } ?: e })
                    .distinctBy { if (it.kind == SERIES) it.name else it.group }
            )
            cat == RECENT -> cb(recentItems.filter { it.kind == kind })
            cat == CONT -> cb(inProgress())
            xt == null -> cb(if (cat == ALL) mList(kind) else mList(kind).filter { it.group == cat })
            else -> {
                val id = catId(kind, cat) ?: return cb(emptyList())
                val key = "$kind:$id"
                cache[key]?.let { return cb(it) }
                val x = xt!!
                val gen = ++loadGen
                showStatus("Chargement de « $cat »…", 0)
                thread {
                    val r = try { x.streams(kind, id) } catch (e: Exception) { null }
                    runOnUiThread {
                        if (gen != loadGen) return@runOnUiThread
                        status.visibility = View.GONE
                        if (r == null) {
                            // le message d'erreur en dernier, sinon « Rien ici. » l'écrase aussitôt
                            cb(emptyList())
                            showStatus("Impossible de charger « $cat ». Réessaie dans un instant.")
                        } else {
                            if (cache.size > 40) cache.clear()   // garde la mémoire sous contrôle
                            cache[key] = r
                            cb(r)
                        }
                    }
                }
            }
        }
    }

    /**
     * Visible à l'écran : catégorie non verrouillée, ou code déjà donné pour cette catégorie-là.
     * Le contenu adulte reste écarté dans tous les cas. Il est déjà filtré à la lecture de la
     * playlist (M3u.parse et Xtream.toItem) : ce drapeau n'est plus qu'un dernier garde-fou,
     * pour un favori enregistré par une version plus ancienne de l'app.
     */
    private fun visible(i: Item) = !i.adult && (i.group !in locked || i.group in unlocked)

    private fun openBrowse(kind: Int, cat: String? = null) {
        mode = kind
        crumb("browse", when (kind) { LIVE -> "TV en direct"; MOVIE -> "Films"; SERIES -> "Séries"; else -> "Recherche" })
        val sel = prefs.getStringSet("countries", emptySet()) ?: emptySet()
        // les pays choisis passent en premier (même ordre que le fournisseur à l'intérieur), puis le reste
        val real = catList[kind].orEmpty().map { it.name }.filter(::countryOk)
            .let { l -> if (sel.isEmpty()) l else l.filter { countryOf(it) in sel } + l.filter { countryOf(it) !in sel } }
        cats = when {
            kind == SEARCH -> listOf("🔍 « $query »")
            xt == null -> listOf(ALL, FAV, RECENT) + real
            else -> listOf(FAV, RECENT) + real
        }.let { l -> if (kind == MOVIE && inProgress().isNotEmpty()) listOf(CONT) + l else l }
        val start = when {
            kind == SEARCH -> cats[0]
            cat != null -> cat
            xt == null -> ALL
            else -> real.firstOrNull { it !in locked } ?: FAV
        }
        findViewById<View>(R.id.b_preview).visibility = if (kind == LIVE) View.VISIBLE else View.GONE
        listView.layoutManager = if (kind == LIVE) LinearLayoutManager(this) else GridLayoutManager(this, 5)
        shown = emptyList()
        listView.adapter = if (kind == LIVE) ChannelAdapter() else PosterAdapter()
        catsView.adapter = CatAdapter()
        lastFocus.remove("browse")
        show("browse")
        selectCat(start, true)
        catsView.scrollToPosition(cats.indexOf(start).coerceAtLeast(0))
    }

    private fun selectCat(c: String, focusList: Boolean) {
        curCat = c
        catsView.adapter?.notifyDataSetChanged()
        val m = mode
        itemsFor(m, c) { list ->
            if (curCat != c || mode != m) return@itemsFor
            shown = list.filter(::visible).let { l ->
                if (prefs.getString("sort", "num") == "name" && c != RECENT && c != CONT) l.sortedBy { it.name.lowercase() } else l
            }
            trace("list mode=$m cat=$c n=${shown.size} first=${shown.firstOrNull()?.name}")
            listView.adapter = if (m == LIVE) ChannelAdapter() else PosterAdapter()
            catsView.adapter?.notifyDataSetChanged()
            if (shown.isEmpty()) {
                showStatus(when (c) {
                    FAV -> "Pas encore de favoris : reste appuyé sur OK sur une chaîne ou un film."
                    RECENT -> "Rien de regardé récemment."
                    else -> "Rien ici."
                })
            }
            if (m == LIVE) showEpg(current?.takeIf { shown.contains(it) } ?: shown.firstOrNull())
            if (focusList) listView.post { (listView.getChildAt(0) ?: catsView.getChildAt(cats.indexOf(c).coerceAtLeast(0)))?.requestFocus() }
        }
    }

    /**
     * Programmes d'une chaîne : le guide XMLTV d'abord (lien donné dans les Réglages, valable
     * aussi pour un compte Xtream), le guide court du panel seulement à défaut.
     */
    private fun epgOf(c: Item): List<Prog> {
        val xmltv = epg[c.key].orEmpty()
        if (xt == null) return xmltv
        // un XMLTV chargé la veille ne dit plus rien de l'heure courante : le guide court du
        // panel, lui, vient d'être rafraîchi — on ne laisse pas le périmé masquer le frais
        if (xmltv.isNotEmpty() && covers(xmltv)) return xmltv
        return epgShort[c.id].orEmpty().ifEmpty { xmltv }
    }

    /**
     * Une requête de guide court est-elle réellement partie pour cette chaîne sans être revenue ?
     * C'est la seule chose qui justifie « Chargement du programme… ». Le test précédent,
     * `c.id !in epgShort`, affirmait un chargement en cours dès que rien n'avait été enregistré —
     * or `fetchEpg` se retire sans rien enregistrer quand le XMLTV couvre déjà l'heure courante.
     * Un simple trou dans le XMLTV sur le créneau affiché laissait alors le texte pour la soirée.
     */
    private fun epgPending(c: Item): Boolean =
        xt != null && c.id in epgAskedAt && c.id !in epgShort

    /** Le guide gardé pour cette chaîne dit-il encore quelque chose de l'heure qui vient ? */
    private fun covers(list: List<Prog>): Boolean {
        val now = System.currentTimeMillis()
        return list.any { it.stop > now }
    }

    /** Xtream : demande le guide court d'une chaîne, et le redemande quand il a vieilli. */
    private fun fetchEpg(c: Item) {
        val x = xt ?: return
        if (c.kind != LIVE) return
        // le lien XMLTV couvre déjà cette chaîne : inutile d'interroger le panel
        if (covers(epg[c.key].orEmpty())) return
        val last = epgAskedAt[c.id]
        if (last != null) {
            // Le guide court ne couvre que 8 à 16 h. Après une nuit il ne dit plus rien de
            // l'heure courante et tout retombait sur le nom des chaînes jusqu'au changement de
            // playlist : on le redemande, au plus une fois par quart d'heure. Une chaîne qui
            // n'a jamais eu de guide n'est pas redemandée — ce serait une requête par affichage.
            val prev = epgShort[c.id]
            val perime = prev != null && prev.isNotEmpty() && !covers(prev)
            if (!perime || System.currentTimeMillis() - last < 900_000L) return
            trace("epgRefresh ${c.name}")
        }
        epgAskedAt[c.id] = System.currentTimeMillis()
        thread {
            // essaie chaque variante de la chaîne (identifiants séparés par des virgules) jusqu'à trouver des programmes
            val sids = (c.epgSid.split(",") + c.id).filter { it.isNotBlank() }.distinct()
            var l: List<Prog> = emptyList()
            for (sid in sids) {
                l = if (c.archive > 0) x.fullEpg(sid) else x.shortEpg(sid)
                if (l.isNotEmpty()) break
            }
            runOnUiThread {
                // un rafraîchissement qui revient vide ne doit pas effacer le guide qu'on avait ;
                // une première réponse vide, elle, est enregistrée pour arrêter « Chargement… »
                if (l.isNotEmpty() || epgShort[c.id].isNullOrEmpty()) epgShort[c.id] = l
                if (epgShown == c && screen == "browse") showEpg(c)
                if (screen == "epg") {
                    val i = epgChannels.indexOf(c)
                    if (i >= 0) epgRows.adapter?.notifyItemChanged(i)
                }
                if (screen == "player" && current == c) updateOsd()
                if (screen == "home") refreshHome()
                if (l.isNotEmpty() && screen == "browse") {
                    val i = shown.indexOf(c)
                    if (i >= 0) listView.adapter?.notifyItemChanged(i)
                }
            }
        }
    }

    /** Donne la sélection à la catégorie affichée (utilisé par ◀ depuis la liste). */
    private fun focusCat() {
        val i = cats.indexOf(curCat).coerceAtLeast(0)
        val lm = catsView.layoutManager as LinearLayoutManager
        lm.scrollToPositionWithOffset(i, catsView.height / 3)
        catsView.post {
            val ok = (catsView.findViewHolderForAdapterPosition(i)?.itemView ?: catsView.getChildAt(0))?.requestFocus() ?: false
            trace("focusCat cat=$curCat ok=$ok")
        }
    }

    /** ◀ sur la 1re colonne d'une liste ou d'une grille → catégories. */
    private fun leftToCats(v: View, column: Int) {
        v.setOnKeyListener { _, code, e ->
            if (code == KeyEvent.KEYCODE_DPAD_LEFT && e.action == KeyEvent.ACTION_DOWN && column == 0) {
                focusCat(); true
            } else false
        }
    }

    private fun nowNext(c: Item): Pair<Prog?, Prog?> {
        val list = epgOf(c)
        if (list.isEmpty()) return null to null
        val t = System.currentTimeMillis()
        val i = list.indexOfFirst { it.start <= t && t < it.stop }
        return if (i < 0) null to list.firstOrNull { it.start > t } else list[i] to list.getOrNull(i + 1)
    }

    private fun showEpg(c: Item?) {
        val r = screens["browse"]!!
        val time = r.findViewById<TextView>(R.id.e_time)
        val title = r.findViewById<TextView>(R.id.e_title)
        val bar = r.findViewById<ProgressBar>(R.id.e_prog)
        val desc = r.findViewById<TextView>(R.id.e_desc)
        val next = r.findViewById<TextView>(R.id.e_next)
        if (c == null) {
            time.text = ""; title.text = ""; desc.text = ""; next.text = ""; bar.visibility = View.INVISIBLE
            return
        }
        epgShown = c
        fetchEpg(c)
        val list = epgOf(c)
        val now = System.currentTimeMillis()
        val cur = list.firstOrNull { it.start <= now && now < it.stop }
        if (cur != null) {
            time.text = "${hhmm.format(Date(cur.start))} – ${hhmm.format(Date(cur.stop))}  ·  ${c.name}"
            title.text = cur.title
            bar.progress = ((now - cur.start) * 100 / (cur.stop - cur.start).coerceAtLeast(1)).toInt()
            bar.visibility = View.VISIBLE
            desc.text = cur.desc
            next.text = list.filter { it.start >= cur.stop }.take(6)
                .joinToString("\n") { "${hhmm.format(Date(it.start))}    ${it.title}" }
        } else {
            time.text = "En direct  ·  ${c.group}"
            title.text = c.name
            bar.visibility = View.INVISIBLE
            desc.text = if (epgPending(c)) "Chargement du programme…" else "Pas de programme disponible pour cette chaîne."
            next.text = ""
        }
    }

    // ======================= Fiche film / série =======================

    private fun setupDetail() {
        val r = screens["detail"]!!
        r.findViewById<View>(R.id.d_play).setOnClickListener {
            val d = detail ?: return@setOnClickListener
            if (d.kind == SERIES) {
                val ep = nextEpisode() ?: return@setOnClickListener toast("Épisodes en cours de chargement…")
                play(epItem(d, ep)); goFull()
            } else {
                // rien à reprendre (film déjà vu, ou jamais commencé) : c'est une lecture depuis
                // le début assumée, et le marquage « vu » peut alors être oublié
                play(d, if (resumePos(d.url) > 0) -1L else 0L); goFull()
            }
        }
        r.findViewById<View>(R.id.d_restart).setOnClickListener {
            val d = detail ?: return@setOnClickListener
            play(d, 0L); goFull()
        }
        r.findViewById<View>(R.id.d_fav).setOnClickListener {
            detail?.let { toggleFav(it); refreshDetailButtons() }
        }
        listOf(R.id.d_play, R.id.d_restart, R.id.d_fav).forEach { zoom(r.findViewById(it), 1.06f) }
    }

    private fun openDetail(item: Item) {
        detail = item
        seasons = emptyMap()
        curSeason = 0
        val r = screens["detail"]!!
        crumb("detail", if (item.kind == SERIES) "Séries" else "Films")
        r.findViewById<TextView>(R.id.d_title).text = item.name
        setMeta(item, "", "")
        r.findViewById<TextView>(R.id.d_plot).apply {
            text = if (xt != null) "Chargement du résumé…" else ""
            maxLines = if (item.kind == SERIES) 2 else 4
        }
        val bd = r.findViewById<ImageView>(R.id.d_backdrop)
        bd.background = fallback(item.name)
        loadBackdrop(bd, item.logo)
        seasonsView.visibility = View.GONE
        epsView.visibility = View.GONE
        lastFocus.remove("detail")
        show("detail")

        val x = xt ?: return
        thread {
            if (item.kind == MOVIE) {
                val info = x.vodInfo(item.id)
                runOnUiThread {
                    if (detail != item || info == null) return@runOnUiThread
                    r.findViewById<TextView>(R.id.d_plot).text = info.optString("plot").ifEmpty { info.optString("description") }
                    setMeta(item, info.optString("duration"), info.optString("genre"))
                    loadBackdrop(bd, backdropOf(info))
                }
            } else if (item.kind == SERIES) {
                val (info, s) = x.seriesInfo(item.id)
                runOnUiThread {
                    if (detail != item) return@runOnUiThread
                    seasons = s
                    trace("seasons n=${s.size}")
                    // reprendre dans la saison du dernier épisode regardé, pas forcément la première
                    val vu = resumeEpisode(item.name)
                    curSeason = vu?.let { Regex("S(\\d+) E").find(it.name)?.groupValues?.get(1)?.toIntOrNull() }
                        ?.takeIf { n -> s.containsKey(n) } ?: s.keys.firstOrNull() ?: 0
                    r.findViewById<TextView>(R.id.d_plot).text = info?.optString("plot") ?: ""
                    setMeta(item, if (s.isNotEmpty()) "${s.size} saison${if (s.size > 1) "s" else ""}" else "", info?.optString("genre") ?: "")
                    loadBackdrop(bd, info?.let { backdropOf(it) })
                    if (s.isNotEmpty()) {
                        seasonsView.adapter = SeasonAdapter()
                        epsView.adapter = EpisodeAdapter()
                        seasonsView.visibility = View.VISIBLE
                        epsView.visibility = View.VISIBLE
                        // Un surlignage que personne ne voit ne sert à rien : sur une série à huit
                        // saisons, la saison déduite restait hors écran, tout à droite, et la fiche
                        // s'ouvrait en montrant la saison 1 alors que le bouton annonçait « S6 E3 ».
                        // Un décalage est laissé à gauche pour qu'on voie qu'il y a des saisons avant.
                        val iSaison = s.keys.indexOf(curSeason)
                        if (iSaison > 0) (seasonsView.layoutManager as? LinearLayoutManager)
                            ?.scrollToPositionWithOffset(iSaison, dp(110f).toInt())
                        // même raison pour la bande d'épisodes : l'épisode que « Lecture » va lancer
                        // doit être visible, pas quatorze cases plus loin
                        val aLire = nextEpisode()
                        val iEp = s[curSeason].orEmpty().indexOfFirst { it.id == aLire?.id }
                        if (iEp > 0) (epsView.layoutManager as? LinearLayoutManager)
                            ?.scrollToPositionWithOffset(iEp, dp(60f).toInt())
                    } else {
                        r.findViewById<TextView>(R.id.d_plot).text = "Aucun épisode disponible pour cette série."
                    }
                    refreshDetailButtons()
                }
            }
        }
    }

    /** Beaucoup de jaquettes sont servies en petite taille : on demande la plus grande version disponible. */
    private fun bigImage(u: String) = u.replace(Regex("/(w|h)\\d{2,4}/"), "/original/")

    /**
     * Image de fond de la fiche. Une vignette de 300 px étirée sur un téléviseur devient de la bouillie :
     * on demande d'abord la grande version, et si la source est vraiment petite on l'adoucit
     * au lieu de l'afficher en gros pixels.
     */
    private fun loadBackdrop(bd: ImageView, url: String?) {
        val u = url?.takeIf { it.startsWith("http") }
        if (u == null) { bd.setImageDrawable(null); return }
        bd.load(bigImage(u)) {
            crossfade(true)
            listener(onSuccess = { _, result ->
                // une image de 400 px étirée sur 1920 ne peut pas être nette : on la montre
                // à sa taille réelle, calée à droite sur le fond dégradé, plutôt que floue en plein écran
                val lp = bd.layoutParams as? FrameLayout.LayoutParams ?: return@listener
                val large = result.drawable.intrinsicWidth
                val ecran = resources.displayMetrics.widthPixels
                if (large in 1 until ecran * 6 / 10) {
                    lp.width = large
                    lp.gravity = android.view.Gravity.END
                } else {
                    lp.width = FrameLayout.LayoutParams.MATCH_PARENT
                    lp.gravity = android.view.Gravity.NO_GRAVITY
                }
                bd.layoutParams = lp
            })
        }
    }

    private fun backdropOf(info: JSONObject): String? {
        val arr = info.optJSONArray("backdrop_path")
        val b = arr?.optString(0) ?: info.optString("backdrop_path")
        return b.takeIf { it.startsWith("http") } ?: info.optString("cover_big").takeIf { it.startsWith("http") }
    }

    private fun setMeta(item: Item, extra: String, genre: String) {
        screens["detail"]!!.findViewById<TextView>(R.id.d_meta).text = listOf(
            if (item.rating.isNotEmpty()) "★ ${item.rating}" else "", item.year, extra, genre.ifEmpty { item.group }
        ).filter { it.isNotBlank() }.joinToString("    ·    ")
    }

    /**
     * « 00:42:13 » en millisecondes ; 0 si le serveur n'annonce rien d'exploitable.
     * Volontairement strict : seul le format heures:minutes:secondes est accepté. « 1:30 » veut dire
     * une heure et demie chez certains fournisseurs et une minute et demie chez d'autres, et se
     * tromper marquerait l'épisode « vu » au bout de quelques secondes. Un résultat hors des bornes
     * plausibles est écarté plutôt que deviné.
     */
    private fun durMs(txt: String): Long {
        val p = txt.trim().split(':').map { it.trim().toLongOrNull() }
        if (p.size != 3 || p.any { it == null || it < 0 }) return 0L
        val ms = (p[0]!! * 3600 + p[1]!! * 60 + p[2]!!) * 1000
        return if (ms in 60_000..43_200_000) ms else 0L
    }

    /**
     * Mémorise la durée annoncée par le serveur, sinon la barre d'avancement ment.
     *
     * Le panel donne la durée sous deux formes : un entier `duration_secs`, qui ne s'interprète
     * pas, et la chaîne « 00:42:13 », qu'il faut décortiquer. On croit l'entier d'abord — mais
     * seulement s'il tient dans des bornes plausibles ET s'il ne contredit pas la chaîne quand
     * les deux sont là. Certains panels écrivent des minutes ou des millisecondes sous ce nom, et
     * une durée fausse marquerait l'épisode « vu » au bout de quelques secondes : en cas de
     * désaccord, c'est la chaîne, sans ambiguïté, qui tranche.
     */
    private fun rememberDur(url: String, secondes: Int, annonce: String) {
        if (getDur(url) > 0) return
        val texte = durMs(annonce)
        val entier = if (secondes in 60..43_200) secondes * 1000L else 0L
        val ms = when {
            entier > 0 && texte > 0 && kotlin.math.abs(entier - texte) > texte / 10 -> texte
            entier > 0 -> entier
            else -> texte
        }
        if (ms > 0) prefs.edit().putLong("dur:${pkey(url)}", ms).apply()
    }

    private fun epItem(s: Item, e: Episode): Item {
        // effet de bord assumé et nommé : un Item d'épisode n'existe que pour être lu
        rememberDur(e.url, e.durationSecs, e.duration)
        return Item(
            MOVIE, "ep${e.id}", "${s.name} · S${e.season} E${e.num}", e.image.ifEmpty { s.logo }, s.name, e.url
        )
    }

    // ---- Épisode suivant : ne pas subir deux minutes de générique ----
    private var epSeries: Item? = null                        // la série dont on lit un épisode
    private var epAll: Map<Int, List<Episode>> = emptyMap()    // ses saisons, gardées pour l'enchaînement
    private var nextEp: Item? = null                           // épisode suivant proposé à l'écran

    // ---- Passer le générique : jamais automatique, c'est toi qui appuies ----
    private var introPrompt = false   // la proposition est à l'écran
    private var introDone = false     // déjà passé sur cet épisode

    private fun introKey(c: Item) = "intro:${c.group}"

    /**
     * Fin de la fenêtre « Passer l'intro » : OK redevient pause, et on ne repropose plus.
     * Nommé, et non anonyme, pour pouvoir être retiré : une minuterie d'un épisode précédent
     * éteignait la proposition du suivant, et OK faisait alors l'inverse de ce qui est annoncé.
     */
    private val introTimeout = Runnable {
        if (introPrompt) { introPrompt = false; status.visibility = View.GONE }
        introDone = true   // proposé une fois, cela suffit : pas de bandeau clignotant
    }

    /**
     * Premier appui sur une série inconnue : on avance de 90 secondes et on retient ce point.
     * Les appuis suivants ajoutent 30 secondes et corrigent la mémoire. Sur les épisodes
     * d'après, un seul appui amène directement au bon endroit.
     */
    private fun skipIntro() {
        val c = current ?: return
        val connu = prefs.getLong(introKey(c), 0)
        val pos = player.currentPosition
        val dur = player.duration.takeIf { it > 0 } ?: getDur(c.url)
        var cible = if (connu > 0 && pos < connu) connu else pos + if (connu > 0) 30_000 else 90_000
        // jamais propulsé à la fin : un saut trop long déclencherait l'épisode suivant
        if (dur > 0) cible = cible.coerceAtMost(dur - 60_000)
        if (cible <= pos) {
            // Contenu trop court pour qu'un saut ait un sens. Sortir en silence laissait le bandeau
            // « appuie sur OK » revenir toutes les dix secondes sur un appui qui ne faisait rien :
            // on rend la touche à la pause et on ne repropose plus de la lecture.
            ui.removeCallbacks(introTimeout)
            introPrompt = false
            introDone = true
            showStatus("Pas de générique à passer ici — OK remet en pause", 4_000)
            return
        }
        ui.removeCallbacks(introTimeout)
        player.seekTo(cible)
        // on ne retient que ce qui ressemble vraiment à un générique de début
        if (cible <= 300_000) prefs.edit().putLong(introKey(c), cible).apply()
        introPrompt = false
        introDone = true
        showStatus("Générique passé — ${fmtTime(cible)}", 3_000)
        trace("skipIntro ${c.group} -> $cible")
    }

    // ---- Zapping par numéro : taper 6 et arriver sur la 6 ----
    private var zapNum = ""
    private val zapGo = Runnable {
        val n = zapNum.toIntOrNull()
        zapNum = ""
        val dispo = channels()
        val c = when {
            n == null || n < 1 -> null
            dispo.isEmpty() -> null
            // la position prime : c'est la numérotation qu'on impose et qu'on affiche
            else -> dispo.getOrNull(n - 1) ?: dispo.firstOrNull { it.num == n }
        }
        when {
            c == null -> showStatus(
                if (dispo.isEmpty()) "Liste des chaînes pas encore chargée, réessaie dans un instant"
                else "Aucune chaîne au numéro $n", 2_500)
            // on ne filtre pas la liste, sinon les numéros se décalent : on refuse l'accès
            !visible(c) -> showStatus("« ${c.name} » est verrouillée par le contrôle parental", 3_000)
            else -> { play(c); goFull() }
        }
    }

    /** Chiffre tapé pendant le direct : on attend une seconde et demie au cas où il y en ait un autre. */
    private fun zapDigit(d: Int) {
        if (zapNum.length >= 4) zapNum = ""
        zapNum += d
        showStatus("Chaîne $zapNum…", 0)
        ui.removeCallbacks(zapGo)
        ui.postDelayed(zapGo, 1_500)
    }

    /** L'épisode qui suit celui en cours : le suivant de la saison, sinon le premier de la saison d'après. */
    private fun followingEpisode(c: Item): Item? {
        // seconde porte, verrouillée elle aussi : seul un épisode a un épisode suivant. Le nom
        // d'une chaîne ou d'un film peut contenir « S1 E2 » sans que cela veuille dire quoi que ce soit.
        if (c.kind != MOVIE || !c.id.startsWith("ep")) return null
        val s = epSeries ?: return null
        val m = Regex("S(\\d+) E(\\d+)").find(c.name) ?: return null
        val season = m.groupValues[1].toInt()
        val num = m.groupValues[2].toInt()
        val suite = epAll[season].orEmpty().filter { it.num > num }.minByOrNull { it.num }
            ?: epAll.keys.filter { it > season }.minOrNull()?.let { epAll[it]?.minByOrNull { e -> e.num } }
            ?: return null
        return epItem(s, suite)
    }

    /** Lance l'épisode suivant. Faux s'il n'y en a pas. */
    private fun playNextEpisode(): Boolean {
        val c = current ?: return false
        val n = nextEp ?: followingEpisode(c) ?: return false
        nextEp = null
        status.visibility = View.GONE
        // « vu » seulement si on en est vraiment à la fin. Un appui sur « suivant » au milieu de
        // l'épisode ne doit pas l'effacer de l'accueil ni perdre la place. La fin naturelle est
        // déjà couverte par markDone() dans onPlaybackStateChanged.
        val dCur = player.duration.takeIf { it > 0 } ?: getDur(c.url)
        if (dCur > 0 && player.currentPosition > dCur * DONE_AT) markDone(c.url) else saveProgress()
        trace("nextEpisode ${n.name}")
        play(n)
        return true
    }

    /**
     * Toutes les 10 secondes pendant un film ou un épisode : on note où on en est, et on
     * propose l'épisode suivant quand le générique arrive. Noter en continu est indispensable :
     * si la box est débranchée ou l'app tuée, rien ne prévient, et la position serait perdue.
     */
    private val endTick = object : Runnable {
        override fun run() {
            val c = current
            if (c == null || c.kind == LIVE) return
            saveProgress()
            if (!c.id.startsWith("ep")) { ui.postDelayed(this, 10_000); return }
            // début d'épisode : on propose de passer le générique, sans jamais le faire tout seul
            val pos = player.currentPosition
            if (!introDone && nextEp == null && pos in 5_000..120_000) {
                if (!introPrompt) {
                    introPrompt = true
                    showStatus("Passer l'intro — appuie sur OK", 12_000)
                    // au-delà, OK retrouve son rôle normal : pause et informations
                    ui.removeCallbacks(introTimeout)
                    ui.postDelayed(introTimeout, 12_000)
                }
            } else if (introPrompt) {
                introPrompt = false
                status.visibility = View.GONE
            }
            val d = player.duration.takeIf { it > 0 } ?: getDur(c.url)
            val reste = if (d > 0) d - player.currentPosition else Long.MAX_VALUE
            if (reste in 1..75_000) {
                if (nextEp == null) followingEpisode(c)?.let {
                    nextEp = it
                    showStatus("Épisode suivant : ${it.name.substringAfterLast('·').trim()} — appuie sur OK", 0)
                }
            } else if (reste > 75_000) {
                nextEp = null
            }
            ui.postDelayed(this, 10_000)
        }
    }

    /** Premier épisode pas encore terminé de la saison affichée. */
    private fun nextEpisode(): Episode? {
        // la saison affichée d'abord, puis les autres dans l'ordre : une saison finie ne doit pas
        // ramener au tout premier épisode de la série
        val ordered = (listOf(curSeason) + seasons.keys.filter { it != curSeason }.sorted())
            .mapNotNull { seasons[it] }.flatten()
        return ordered.firstOrNull { !isDone(it.url) && progressOf(it.url) >= 0.01f }
            ?: ordered.firstOrNull { !isDone(it.url) }
            ?: ordered.firstOrNull()
    }

    private fun refreshDetailButtons() {
        val d = detail ?: return
        val r = screens["detail"]!!
        val play = r.findViewById<TextView>(R.id.d_play)
        val restart = r.findViewById<View>(R.id.d_restart)
        if (d.kind == SERIES) {
            val ep = nextEpisode()
            play.text = if (ep != null) "▶  S${ep.season} E${ep.num}" else "▶  Lecture"
            restart.visibility = View.GONE
        } else {
            val resume = resumePos(d.url) > 0
            play.text = if (resume) "▶  Reprendre" else "▶  Lecture"
            restart.visibility = if (resume) View.VISIBLE else View.GONE
        }
        r.findViewById<TextView>(R.id.d_fav).text = if (d.favKey in favs) "★  Dans mes favoris" else "☆  Favori"
        // la barre jaune se voit aussi sur la fiche, film ou série, quel que soit le chemin emprunté
        val dp0 = if (d.kind == SERIES) seriesProgress(d) else progressOf(d.url)
        r.findViewById<ProgressBar>(R.id.d_prog).apply {
            progress = (dp0 * 100).toInt()
            visibility = if (d.kind != LIVE && dp0 > 0.01f) View.VISIBLE else View.GONE
        }
    }

    // ======================= Lecture =======================

    /**
     * Clé de progression stable. L'adresse d'un flux peut changer sans que le film change :
     * extension .ts ou .m3u8 selon le réglage, port du serveur, bascule automatique de qualité.
     * On ne retient donc que le type et l'identifiant, pour ne jamais repartir de zéro.
     */
    /**
     * Clé de progression, stable quand l'adresse change (port, .ts vers .m3u8, bascule de qualité).
     * L'hôte en fait partie : deux fournisseurs numérotent tous les deux à partir de 1, et sans lui
     * le film 12345 de l'un héritait de la position et du marquage « vu » du 12345 de l'autre.
     */
    private fun pkey(url: String): String {
        val court = pkeyShort(url)
        if (court == url) return url
        val hote = Regex("^[a-z]+://([^/:]+)").find(url)?.groupValues?.get(1) ?: ""
        return if (hote.isEmpty()) court else "$hote|$court"
    }

    /** L'ancienne clé, sans l'hôte. Encore lue pour ne perdre aucune position déjà enregistrée. */
    private fun pkeyShort(url: String): String {
        val m = Regex("/(live|movie|series)/[^/]+/[^/]+/([^/?#]+)").find(url) ?: return url
        return m.groupValues[1] + "/" + m.groupValues[2].substringBeforeLast('.')
    }

    /** Position retenue, en reprenant l'ancienne clé si la nouvelle est vide. */
    // Trois formes successives de la clé sont lues : l'actuelle, puis les deux précédentes.
    // Une mise à jour ne doit jamais faire perdre une progression déjà enregistrée.
    private fun getPos(url: String) =
        prefs.getLong("pos:${pkey(url)}", 0).takeIf { it > 0 }
            ?: prefs.getLong("pos:${pkeyShort(url)}", 0).takeIf { it > 0 }
            ?: prefs.getLong("pos:$url", 0)

    private fun getDur(url: String) =
        prefs.getLong("dur:${pkey(url)}", 0).takeIf { it > 0 }
            ?: prefs.getLong("dur:${pkeyShort(url)}", 0).takeIf { it > 0 }
            ?: prefs.getLong("dur:$url", 0)

    private fun resumePos(url: String): Long {
        if (doneFlag(url)) return 0
        val p = getPos(url)
        val d = getDur(url)
        // sans durée connue, on reprend quand même : c'est le cas de beaucoup de flux
        return if (p > 15_000 && (d <= 0L || p < d * DONE_AT)) p else 0
    }

    private fun progressOf(url: String): Float {
        if (doneFlag(url)) return 1f      // vu jusqu'au bout : barre pleine, surtout pas barre vide
        val p = getPos(url)
        if (p <= 0) return 0f
        val d = getDur(url)
        // durée inconnue (flux .ts, très courants) : on montre quand même une barre, sur une base
        // de deux heures, plafonnée pour que le contenu ne se marque pas « vu » tout seul
        return if (d > 0) p.toFloat() / d else (p.toFloat() / 7_200_000f).coerceAtMost(0.9f)
    }

    private fun saveProgress() {
        val c = current ?: return
        if (c.kind == LIVE) return
        // déjà vu : ne jamais réécrire une position de fin, sinon la reprise repartirait du générique
        if (doneFlag(c.url)) return
        val p = player.currentPosition
        if (p < 10_000) return
        val d = player.duration
        val k = pkey(c.url)
        val e = prefs.edit()
        // Certains serveurs ne donnent aucune durée (flux .ts notamment) : on enregistrait alors
        // zéro, donc plus de barre jaune et plus rien dans « à reprendre ». On garde la position
        // dans tous les cas, et la durée seulement quand on la connaît.
        if (d > 0 && d != C.TIME_UNSET) {
            if (p > d * DONE_AT) { markDone(c.url); return }
            e.putLong("dur:$k", d)
        }
        e.putLong("pos:$k", p).apply()
        trace("saveProgress $k $p/$d")
    }

    private fun play(item0: Item, start: Long = -1L) {
        saveProgress()
        // version trop lourde pour cet appareil : on prend la normale sans rien demander
        val item = preferLighter(item0)?.also {
            trace("autoQuality pre ${item0.name} -> ${it.name}")
            showStatus("${item0.name} ne passe pas sur cet appareil : ${it.name}.", 5_000)
        } ?: item0
        // On garde la série sous la main pour pouvoir enchaîner. Peu importe par où on est arrivé :
        // fiche, favoris, accueil ou recherche. Si on n'a pas ses saisons, on va les chercher.
        if (item.kind == MOVIE && item.id.startsWith("ep")) {
            val d = detail
            if (d != null && seasons.isNotEmpty() && d.name == item.group) {
                epSeries = d; epAll = seasons
            } else if (epSeries?.name != item.group) {
                epSeries = null
                epAll = emptyMap()
                val x = xt
                if (x != null) thread {
                    try {
                        // en Xtream `series` est vide : on interroge le serveur pour retrouver la série
                        val s = series.firstOrNull { it.name == item.group }
                            ?: x.search(SERIES, item.group, 5).firstOrNull { it.name == item.group }
                            ?: return@thread
                        val (_, eps) = x.seriesInfo(s.id)
                        runOnUiThread {
                            // on ne rebranche l'enchaînement que si un épisode de cette série est
                            // toujours à l'écran : entre-temps l'utilisateur a pu partir sur une chaîne
                            val c = current
                            if (c != null && c.kind == MOVIE && c.id.startsWith("ep") && c.group == item.group) {
                                epSeries = s; epAll = eps; trace("epAll chargé")
                            }
                        }
                    } catch (e: Exception) { trace("epAll ko") }
                }
            }
        }
        // Toute autre lecture, chaîne en direct comprise, referme l'enchaînement : une série
        // laissée chargée pendant un direct suffisait à ce que « suivant » saute vers un épisode
        // dès qu'un nom de chaîne contenait « S1 E2 ». Au retour sur la série, les saisons sont
        // rechargées en fond : un appel réseau de plus vaut mieux qu'un épisode lancé pendant un match.
        else { epSeries = null; epAll = emptyMap() }
        nextEp = null
        introPrompt = false
        introDone = false
        ui.removeCallbacks(endTick)
        ui.removeCallbacks(introTimeout)
        if (item.kind != LIVE) ui.postDelayed(endTick, 10_000)
        current = item
        stalls = 0
        droppedFrames = 0
        everReady = false
        downgraded = false
        retries = 0
        altTried = false
        decodeFallbacks = 0
        // nouvelle chaîne : on repart du réglage affiché. Sans cela la signature échangée pour
        // réussir un 403 restait en place, et la reprise n'était plus retentée ailleurs.
        // La reprise elle-même rejoue la même chaîne : sa signature échangée est donc conservée.
        if (uaSwappedFor != null && uaSwappedFor != item.favKey) {
            uaSwappedFor = null
            httpFactory.setUserAgent(streamUa())
        }
        audioNoted = ""
        ui.removeCallbacks(watchdog)
        if (item.kind == LIVE) ui.postDelayed(watchdog, 10_000)
        trace("play kind=${item.kind} name=${item.name}")
        recentItems.removeAll { it.favKey == item.favKey }
        recentItems.add(0, item)
        while (recentItems.size > 40) recentItems.removeAt(recentItems.size - 1)
        writeItems("recentItems", recentItems)
        prefs.edit().putString(if (item.kind == LIVE) "lastLiveItem" else "lastVod", item.toJson().toString()).apply()
        fetchEpg(item)

        val mi = MediaItem.Builder().setUri(item.url)
        if (item.url.contains(".m3u8", ignoreCase = true)) mi.setMimeType(MimeTypes.APPLICATION_M3U8)
        // fichiers multi-langues : on lance la langue du pays choisi (ex. français), et les sous-titres français pour les « VOSTFR »
        val vost = item.name.contains("VOSTFR", true) || item.group.contains("VOSTFR", true)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverrides().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !vost)
            .setPreferredAudioLanguage(if (vost || item.kind == LIVE) null else mainLanguage())
            .setPreferredTextLanguage(if (vost) "fr" else null)
            .build()
        if (item.kind == LIVE) {
            player.setMediaItem(mi.build())
        } else {
            val pos = if (start >= 0) start else if (prefs.getBoolean("resume", true)) resumePos(item.url) else 0L
            // Relecture voulue, et elle seule : un départ à zéro explicitement demandé. Un simple
            // coup d'œil à un épisode déjà vu ne doit pas faire reculer l'épisode à reprendre, et
            // avec la reprise coupée dans les réglages la position vaut 0 pour tout le monde —
            // effacer là reviendrait à ne plus jamais rien retenir comme vu.
            if (start == 0L) clearDone(item.url)
            player.setMediaItem(mi.build(), pos)
            if (pos > 0) showStatus("Reprise à ${fmtTime(pos)}")
        }
        player.prepare()
        player.playWhenReady = true
    }

    /** Langue de lecture selon le premier pays choisi (FR → fr…). */
    private fun mainLanguage(): String? {
        val sel = prefs.getStringSet("countries", emptySet()) ?: emptySet()
        val c = (if ("FR" in sel) "FR" else sel.sorted().firstOrNull()) ?: return null
        return mapOf("FR" to "fr", "QC" to "fr", "BE" to "fr", "DE" to "de", "ES" to "es", "IT" to "it", "PT" to "pt", "BR" to "pt",
            "NL" to "nl", "TR" to "tr", "PL" to "pl", "RO" to "ro", "GR" to "el", "SE" to "sv", "NO" to "no", "DK" to "da",
            "FI" to "fi", "RU" to "ru", "AR" to "ar", "EN" to "en", "UK" to "en", "US" to "en", "GB" to "en", "IN" to "hi")[c]
    }

    private fun langName(code: String): String = when (code.take(2).lowercase()) {
        "fr" -> "française"; "en" -> "anglais"; "de" -> "allemand"; "es" -> "espagnol"; "it" -> "italien"; "pt" -> "portugais"
        "nl" -> "néerlandais"; "tr" -> "turc"; "ja" -> "japonais"; "ko" -> "coréen"; "ar" -> "arabe"; "ru" -> "russe"
        else -> code
    }

    private fun goFull() {
        applyAspect()
        val c = current
        val ext = prefs.getString("player", "internal") ?: "internal"
        if (c != null && ext != "internal") {
            val pkg = if (ext == "vlc") "org.videolan.vlc" else "com.mxtech.videoplayer.ad"
            try {
                val i = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(c.url), "video/*").setPackage(pkg)
                    .putExtra("title", c.name)
                player.stop()
                startActivity(i)
                trace("external=$ext")
                return
            } catch (e: Exception) {
                toast((if (ext == "vlc") "VLC" else "MX Player") + " n'est pas installé : lecture dans Soléa")
            }
        }
        show("player")
        showOsd()
    }

    private fun playerLabel(): String = when (prefs.getString("player", "internal")) {
        "vlc" -> "VLC"
        "mx" -> "MX Player"
        else -> "Soléa (intégré)"
    }

    // ======================= Mises à jour depuis l'app =======================

    private val RELEASES = "https://github.com/king20-rgb/solea/releases/latest"

    private fun myVersion(): Int = try {
        androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(packageManager.getPackageInfo(packageName, 0)).toInt()
    } catch (e: Exception) {
        0
    }

    /** Vérifie s'il existe une version plus récente sur GitHub (au plus deux fois par jour, ou à la demande). */
    private fun checkUpdate(manual: Boolean) {
        val last = prefs.getLong("lastUpdateCheck", 0)
        if (!manual && System.currentTimeMillis() - last < 12 * 3_600_000L) return
        if (manual) showStatus("Recherche d'une mise à jour…", 0)
        thread {
            try {
                val c = java.net.URL(RELEASES).openConnection() as java.net.HttpURLConnection
                c.instanceFollowRedirects = false
                c.connectTimeout = 15_000; c.readTimeout = 15_000
                c.setRequestProperty("User-Agent", Net.UA)
                val tag = (c.getHeaderField("Location") ?: "").substringAfterLast('/')
                c.disconnect()
                val latest = tag.substringAfter("build-").toIntOrNull() ?: 0
                val url = "https://github.com/king20-rgb/solea/releases/download/$tag/Solea.apk"
                val mine = myVersion()
                runOnUiThread {
                    status.visibility = View.GONE
                    trace("update latest=$latest mine=$mine")
                    // écrit seulement maintenant, et seulement si la balise a pu être lue : noté
                    // avant l'appel réseau, le moindre échec bloquait toute nouvelle vérification
                    // pendant douze heures ; écrit sur une balise illisible, il faisait la même
                    // chose alors qu'on n'avait rien appris du tout.
                    if (latest != 0) prefs.edit().putLong("lastUpdateCheck", System.currentTimeMillis()).apply()
                    if (latest == 0) {
                        // balise illisible : on n'en sait rien, surtout ne pas annoncer « à jour »
                        trace("updateTagUnreadable")
                        if (manual) toast("Impossible de lire la dernière version publiée : réessaie plus tard")
                    } else if (latest > mine) {
                        AlertDialog.Builder(this)
                            .setTitle("Nouvelle version de Soléa")
                            .setMessage("La version 1.0.$latest est disponible (tu as la 1.0.$mine).\nTes playlists et favoris sont conservés.")
                            .setPositiveButton("Installer") { _, _ -> installUpdate(url) }
                            .setNegativeButton("Plus tard", null)
                            .show()
                    } else if (manual) {
                        toast("Tu as déjà la dernière version (1.0.$mine)")
                    }
                }
            } catch (e: Exception) {
                trace("updateFailed ${e.message}")
                if (manual) runOnUiThread { showStatus("Impossible de vérifier les mises à jour pour l'instant.") }
            }
        }
    }

    private fun installUpdate(url: String) {
        showStatus("Téléchargement de la mise à jour…", 0)
        thread {
            // déclarés hors du try : le catch doit pouvoir supprimer le .part
            val base = if (Build.VERSION.SDK_INT >= 24) cacheDir else (externalCacheDir ?: cacheDir)
            val dir = java.io.File(base, "maj").apply { mkdirs() }
            val f = java.io.File(dir, "Solea.apk")
            // on télécharge à côté, puis on vérifie : un APK tronqué par une coupure réseau
            // faisait répondre « Application non installée » sans la moindre raison
            val part = java.io.File(dir, "Solea.apk.part")
            try {
                part.delete()
                Net.open(url).use { inp -> part.outputStream().use { out -> inp.copyTo(out) } }
                // getPackageArchiveInfo dit qu'un APK est lisible, pas lequel : on compare aussi
                // son nom de paquet au nôtre, sinon n'importe quel APK servi à la place de
                // Solea.apk partait à l'installation comme si c'était une mise à jour de Soléa.
                val info = packageManager.getPackageArchiveInfo(part.absolutePath, 0)
                if (info == null) {
                    part.delete()
                    trace("updateTruncated")
                    runOnUiThread { showStatus("Mise à jour incomplète : le téléchargement a été coupé. Réessaie.", 10_000) }
                    return@thread
                }
                if (info.packageName != packageName) {
                    part.delete()
                    trace("updateWrongPackage ${info.packageName}")
                    runOnUiThread { showStatus("Le fichier téléchargé n'est pas une mise à jour de Soléa : installation annulée.", 12_000) }
                    return@thread
                }
                f.delete()
                if (!part.renameTo(f)) {
                    part.delete()
                    runOnUiThread { showStatus("Mise à jour impossible : plus de place sur la box ?", 10_000) }
                    return@thread
                }
                runOnUiThread {
                    status.visibility = View.GONE
                    val uri = if (Build.VERSION.SDK_INT >= 24)
                        androidx.core.content.FileProvider.getUriForFile(this, "com.ethan.iptv.files", f)
                    else Uri.fromFile(f)
                    val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        startActivity(i)
                    } catch (e: Exception) {
                        showStatus("Installation impossible : autorise Soléa à installer des applications dans les réglages de la box.")
                    }
                }
            } catch (e: Exception) {
                // sans ça, un Solea.apk.part à moitié écrit restait dans le cache après chaque
                // coupure réseau, et personne ne venait jamais le ramasser
                try { part.delete() } catch (e2: Exception) {}
                runOnUiThread { showStatus("Échec du téléchargement de la mise à jour.") }
            }
        }
    }

    private fun showOsd() {
        val osd = screens["player"]!!.findViewById<View>(R.id.osd)
        updateOsd()
        osd.visibility = View.VISIBLE
        screens["player"]!!.findViewById<View>(R.id.p_back).visibility = View.VISIBLE
        ui.removeCallbacks(hideOsd)
        ui.postDelayed(hideOsd, 5_000)
    }

    private fun updateOsd() {
        val c = current ?: return
        val r = screens["player"]!!
        val line = r.findViewById<TextView>(R.id.o_line)
        val title = r.findViewById<TextView>(R.id.o_title)
        val bar = r.findViewById<ProgressBar>(R.id.o_prog)
        val sub = r.findViewById<TextView>(R.id.o_sub)
        val hint = r.findViewById<TextView>(R.id.o_hint)
        val init = r.findViewById<TextView>(R.id.o_init)
        init.text = initials(c.name)
        init.background = fallback(c.name)
        r.findViewById<ImageView>(R.id.o_logo).load(c.logo.ifEmpty { null })
        if (c.kind == LIVE) {
            val (now, next) = nowNext(c)
            line.text = (numOf(c).takeIf { it > 0 }?.let { "$it  ·  " } ?: "") +
                (now?.let { "${hhmm.format(Date(it.start))} – ${hhmm.format(Date(it.stop))}" } ?: "En direct")
            title.text = c.name + (now?.let { "  ·  ${it.title}" } ?: "")
            bar.progress = now?.let { ((System.currentTimeMillis() - it.start) * 1000 / (it.stop - it.start).coerceAtLeast(1)).toInt() } ?: 0
            bar.visibility = if (now != null) View.VISIBLE else View.INVISIBLE
            sub.text = next?.let { "Ensuite ${hhmm.format(Date(it.start))} : ${it.title}" } ?: c.group
            hint.text = "▲▼ zapper   ◀ liste   ☰ options"
        } else {
            // repli sur la durée enregistrée, comme le font déjà endTick et skipIntro :
            // sans lui un replay n'avait jamais de barre d'avancement
            val d = player.duration.takeIf { it > 0 } ?: getDur(c.url)
            val p = player.currentPosition
            line.text = if (player.isPlaying || player.playWhenReady) "▶  Lecture" else "⏸  Pause"
            title.text = c.name
            bar.progress = if (d > 0) (p * 1000 / d).toInt() else 0
            bar.visibility = View.VISIBLE
            sub.text = if (d > 0) "${fmtTime(p)} / ${fmtTime(d)}   ·   fin à ${hhmm.format(Date(System.currentTimeMillis() + d - p))}" else c.group
            hint.text = "◀ ▶ −10 s / +10 s   OK pause   ☰ options"
        }
    }

    private fun fmtTime(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) String.format(Locale.FRANCE, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        else String.format(Locale.FRANCE, "%d:%02d", s / 60, s % 60)
    }

    private fun seek(ms: Long) {
        // un direct n'a pas de fenêtre de retour arrière fiable : on ne touche pas au flux
        if (current?.kind == LIVE) { showOsd(); return }
        // même repli que updateOsd, endTick et skipIntro : sur un replay player.duration vaut 0
        // et, sans borne haute, on se déplaçait au-delà de la fin du programme
        val d = player.duration.takeIf { it > 0 } ?: current?.url?.let { getDur(it) } ?: 0L
        // durée inconnue (flux .ts) : on se déplace quand même, sans borne haute
        if (d <= 0) player.seekTo((player.currentPosition + ms).coerceAtLeast(0))
        else player.seekTo((player.currentPosition + ms).coerceIn(0, d))
        showOsd()
    }

    private fun zap(step: Int) {
        val cur = current
        // comparaison par favKey : le même flux lu par deux chemins n'est pas forcément le même objet
        val list = when {
            // les résultats de recherche mélangent chaînes, films et séries
            cur != null && shown.any { it.favKey == cur.favKey } -> shown.filter { it.kind == LIVE }
            cur != null -> cache.values.firstOrNull { l -> l.any { it.favKey == cur.favKey } }
                ?.filter(::visible) ?: channels().filter(::visible)
            else -> channels().filter(::visible)
        }.ifEmpty { channels().filter(::visible) }
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.favKey == current?.favKey }
        play(list[if (i < 0) 0 else ((i + step) % list.size + list.size) % list.size])
        showOsd()
    }

    /**
     * Rubrique sous laquelle un favori se range. Un épisode est stocké `kind = MOVIE` : partout
     * ailleurs l'app l'écarte de la rubrique Films, seuls les favoris l'y comptaient encore.
     */
    private fun favKind(i: Item): Int =
        if (i.kind == MOVIE && i.id.startsWith("ep")) SERIES else i.kind

    /** Les favoris d'un type donné. Un replay n'en est jamais : son adresse périme en quelques jours. */
    private fun favList(kind: Int): List<Item> =
        favItems.values.filter { !it.id.startsWith("replay") && favKind(it) == kind }

    private fun toggleFav(i: Item) {
        // un replay mis en favori était compté comme un film et son adresse périmait :
        // on refuse de l'ajouter, tout en laissant retirer ceux déjà enregistrés
        if (i.favKey !in favItems && i.id.startsWith("replay")) {
            toast("Un replay n'est disponible que quelques jours : il ne peut pas être mis en favori")
            return
        }
        val added = if (i.favKey in favItems) { favItems.remove(i.favKey); false } else { favItems[i.favKey] = i; true }
        writeItems("favItems", favItems.values)
        toast(if (added) "★ Ajouté aux favoris" else "Retiré des favoris")
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        val k = event.keyCode
        if (screen == "login") {
            // écran de connexion : haut/bas et Entrée font descendre ou remonter d'un champ, dans l'ordre affiché
            val r = screens["login"]!!
            val chain = listOf(R.id.lg_xt, R.id.lg_m3u, R.id.lg_name, R.id.lg_user, R.id.lg_pass, R.id.lg_url, R.id.lg_go, R.id.lg_demo, R.id.lg_cancel)
                .map { r.findViewById<View>(it) }.filter { it.isShown && it.isFocusable }
            val cur = currentFocus
            val i = chain.indexOfFirst { it === cur }
            if (i >= 0) {
                val down = k == KeyEvent.KEYCODE_DPAD_DOWN || ((k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER) && cur is EditText)
                val up = k == KeyEvent.KEYCODE_DPAD_UP
                if (down && i < chain.lastIndex) { chain[i + 1].requestFocus(); return true }
                if (up && i > 0) { chain[i - 1].requestFocus(); return true }
            }
        }
        if (k == KeyEvent.KEYCODE_SEARCH && screen != "login" && screen != "loading") { askSearch(); return true }
        if (k == KeyEvent.KEYCODE_VOICE_ASSIST && screen != "login" && screen != "loading") { voiceSearch(); return true }
        val typing = currentFocus is EditText
        if (!typing && screen != "login" && screen != "loading") {
            when (k) {
                KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_BUTTON_B -> { back(); return true }
                KeyEvent.KEYCODE_SLASH, KeyEvent.KEYCODE_F -> if (screen != "player") { askSearch(); return true }
                KeyEvent.KEYCODE_V -> { voiceSearch(); return true }
                KeyEvent.KEYCODE_S -> if (screen != "grid" && screen != "player") { settingsScreen(); return true }
                KeyEvent.KEYCODE_G -> if (screen == "home") { epgScreen(); return true }
                KeyEvent.KEYCODE_SPACE -> if (screen == "player") {
                    if (player.isPlaying) player.pause() else player.play(); showOsd(); return true
                }
                KeyEvent.KEYCODE_PAGE_UP -> if (screen == "player" && current?.kind == LIVE) { zap(-1); return true }
                KeyEvent.KEYCODE_PAGE_DOWN -> if (screen == "player" && current?.kind == LIVE) { zap(1); return true }
            }
        }
        // Zapping par numéro : depuis l'accueil, la liste des chaînes ou le direct.
        // Les claviers et télécommandes n'envoient pas tous le même code pour un chiffre.
        val chiffre = when (k) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> k - KeyEvent.KEYCODE_0
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> k - KeyEvent.KEYCODE_NUMPAD_0
            else -> null
        }
        if (chiffre != null && !typing &&
            (screen == "home" || (screen == "browse" && mode == LIVE) ||
                (screen == "player" && current?.kind == LIVE && !sideOpen()))
        ) {
            zapDigit(chiffre); return true
        }
        if (k == KeyEvent.KEYCODE_MENU) {
            when (screen) {
                "player" -> if (sideOpen()) closeSide() else openSide()
                "login", "loading", "grid" -> Unit
                else -> settingsScreen()
            }
            return true
        }
        if (screen == "player" && !sideOpen()) {
            val vod = current?.kind != LIVE
            when (k) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { if (vod) showOsd() else zap(-1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { if (vod) showOsd() else zap(1); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> { if (vod) seek(-10_000) else back(); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { if (vod) seek(10_000) else showOsd(); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { seek(-30_000); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seek(30_000); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    if (player.isPlaying) player.pause() else player.play()
                    showOsd(); return true
                }
                KeyEvent.KEYCODE_MEDIA_NEXT -> { if (!playNextEpisode()) showOsd(); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    // la touche n'est détournée que si la proposition est réellement à l'écran :
                    // un autre message (« Chargement… ») pouvait la masquer sans l'annuler, et OK
                    // faisait alors tout autre chose que ce que l'utilisateur venait de lire
                    val propose = status.visibility == View.VISIBLE
                    if (propose && nextEp != null) { playNextEpisode(); return true }
                    if (propose && introPrompt) { skipIntro(); return true }
                    if (vod) { if (player.isPlaying) player.pause() else player.play() }
                    showOsd(); return true
                }
                KeyEvent.KEYCODE_INFO -> { showOsd(); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** Vrai entre onStart et onStop : l'app est bien devant l'utilisateur. */
    private var aLEcran = false

    override fun onStart() {
        super.onStart()
        aLEcran = true
        // Les trois minuteurs de fond ne servent qu'à ce qui est à l'écran : l'heure des en-têtes,
        // la barre d'avancement et les rappels du guide (qui basculent sur la chaîne, ce qui n'a
        // aucun sens app fermée). On les relance ici et on les coupe dans onStop, plutôt que de
        // réveiller la box toutes les deux secondes pendant des jours.
        // removeCallbacks avant chaque postDelayed : onCreate les a déjà lancés au premier
        // démarrage, et sans cela chaque passage en veille doublerait la cadence.
        ui.removeCallbacks(clockTick); clockTick.run()
        ui.removeCallbacks(progressTick); ui.postDelayed(progressTick, 2_000)
        ui.removeCallbacks(reminderTick); ui.postDelayed(reminderTick, 30_000)
        if (screen == "player" || (screen == "browse" && mode == LIVE)) {
            if (current != null) {
                if (current?.kind == LIVE) player.seekToDefaultPosition()   // revient au direct
                // abonnement à un seul écran : on ne rouvre une connexion que si la lecture est vraiment arrêtée
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
                // le minuteur a été retiré en veille : on le relance avec la lecture
                if (current?.kind != LIVE) { ui.removeCallbacks(endTick); ui.postDelayed(endTick, 10_000) }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        aLEcran = false
        saveProgress()
        // plus de lecture : rien à surveiller en arrière-plan, inutile de réveiller la box toutes les dix secondes
        ui.removeCallbacks(endTick)
        ui.removeCallbacks(introTimeout)
        ui.removeCallbacks(watchdog)
        ui.removeCallbacks(zapGo)
        // rien de tout cela n'est visible app fermée ; onStart les relance, et un rappel manqué
        // pendant la veille est rattrapé par checkReminders, qui prévient même en retard
        ui.removeCallbacks(clockTick)
        ui.removeCallbacks(progressTick)
        ui.removeCallbacks(reminderTick)
        zapNum = ""
        // un simple pause laisserait la connexion ouverte : sur un abonnement à un seul écran,
        // le créneau resterait occupé après la sortie de l'app, et plus rien ne se lancerait ailleurs
        player.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        ui.removeCallbacksAndMessages(null)
        // effets audio natifs : adossés à la session du player, à rendre avant lui. Sans cela ils
        // s'accumulent à chaque recréation de l'activité et le renfort de volume finit par lâcher.
        try { loud?.release() } catch (e: Exception) { trace("loudness release ko ${e.message}") }
        try { comp?.release() } catch (e: Exception) { trace("voice release ko ${e.message}") }
        loud = null; comp = null
        player.release()
    }

    // ======================= Menus =======================

    /** Recherche vocale (micro de la télécommande ou touche V) ; sans reconnaissance vocale sur l'appareil : champ de texte. */
    private fun voiceSearch() {
        try {
            val i = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
                .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Dis le nom d'une chaîne, d'un film ou d'une série")
            @Suppress("DEPRECATION") startActivityForResult(i, 77)
            trace("voice")
        } catch (e: Exception) {
            toast("Pas de reconnaissance vocale sur cet appareil : tape ta recherche")
            askSearch()
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 77 && resultCode == RESULT_OK) {
            val said = data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
            if (!said.isNullOrEmpty()) { query = said; trace("voiceResult"); runSearch() }
        }
    }

    /** Recherche lancée depuis l'extérieur (assistant vocal : « cherche … dans Soléa »). */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val q = intent.getStringExtra(android.app.SearchManager.QUERY)?.trim()
        if (!q.isNullOrEmpty() && screen != "login" && screen != "loading") { query = q; runSearch() }
    }

    private fun askSearch() {
        if (screen == "login" || screen == "loading") return
        val input = EditText(this).apply {
            setSingleLine()
            hint = "Chaîne, film ou série"
            setText(query)
            setSelectAllOnFocus(true)
        }
        input.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        input.inputType = android.text.InputType.TYPE_CLASS_TEXT
        var lance = false
        val lancer = {
            // deux écouteurs peuvent répondre à la même touche : on ne lance qu'une fois
            if (!lance) {
                lance = true
                query = input.text.toString().trim()
                if (query.isNotEmpty()) runSearch()
            }
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("Rechercher")
            .setView(input)
            .setPositiveButton("Rechercher") { _, _ -> lancer() }
            .setNeutralButton("🎤 Parler") { _, _ -> voiceSearch() }
            .setNegativeButton("Annuler", null)
            .create()
        // Entrée ou OK de la télécommande lance la recherche : une fois le clavier affiché,
        // le bouton était inatteignable à la flèche, on ne pouvait plus valider.
        input.setOnEditorActionListener { _, action, ev ->
            val valide = action == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH ||
                action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                action == android.view.inputmethod.EditorInfo.IME_ACTION_GO ||
                (ev != null && ev.action == KeyEvent.ACTION_DOWN &&
                    (ev.keyCode == KeyEvent.KEYCODE_ENTER || ev.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER))
            if (valide) { lancer(); dlg.dismiss() }
            valide
        }
        input.setOnKeyListener { _, code, ev ->
            val valide = ev.action == KeyEvent.ACTION_DOWN &&
                (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER ||
                    code == KeyEvent.KEYCODE_DPAD_CENTER)
            if (valide) { lancer(); dlg.dismiss() }
            valide
        }
        dlg.setOnShowListener {
            input.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
        dlg.show()
    }

    private fun runSearch() {
        val q = query
        val x = xt
        if (x == null) {
            searchResults = (live + movies + series).filter { it.name.contains(q, ignoreCase = true) }
            openBrowse(SEARCH)
            return
        }
        // gros catalogue : chaque liste est lue en même temps, et les résultats s'affichent dès qu'ils arrivent
        val gen = ++loadGen
        // nouvelle requête : ni la liste ni l'onglet ne doivent encore parler de l'ancienne
        searchResults = emptyList()
        if (mode == SEARCH && screen == "browse") {
            cats = listOf("🔍 « $q »")
            curCat = cats[0]
            catsView.adapter = CatAdapter()
            selectCat(curCat, false)
        }
        // la recherche n'a pas besoin des catégories : les ignorer ferait manquer films ou séries
        // quand le serveur a mal répondu une fois à la connexion
        val kinds = listOf(LIVE to "les chaînes", MOVIE to "les films", SERIES to "les séries")
        if (kinds.isEmpty()) { showStatus("Aucun résultat pour « $q »."); return }
        val parts = arrayOfNulls<List<Item>>(kinds.size)   // gardé dans l'ordre chaînes, films, séries
        var waiting = kinds.size
        showStatus("Recherche de « $q »…", 0)
        kinds.forEachIndexed { i, (k, label) ->
            thread {
                val found = try { x.search(k, q) } catch (e: Exception) { emptyList() }
                runOnUiThread {
                    if (gen != loadGen) return@runOnUiThread
                    parts[i] = found
                    waiting--
                    val all = parts.filterNotNull().flatten()
                    searchResults = all
                    trace("search $label n=${found.size}")
                    if (mode == SEARCH && screen == "browse") selectCat(curCat, false)
                    else if (all.isNotEmpty()) openBrowse(SEARCH)
                    if (waiting > 0) {
                        showStatus("Recherche de « $q » : encore ${waiting} liste(s)…", 0)
                    } else {
                        status.visibility = View.GONE
                        if (all.isEmpty()) showStatus("Aucun résultat pour « $q ».")
                    }
                }
            }
        }
    }

    // ======================= Écrans en grille =======================

    private fun showGrid(g: GridState, push: Boolean) {
        if (screen == "grid" && push) grid?.let { gridHistory += it }
        if (screen != "grid") gridHistory.clear()
        grid = g
        gridRows = g.builder()
        crumb("grid", g.title)
        screens["grid"]!!.findViewById<TextView>(R.id.g_intro).apply {
            text = g.intro
            visibility = if (g.intro.isEmpty()) View.GONE else View.VISIBLE
        }
        gridView.layoutManager = GridLayoutManager(this, g.columns)
        gridView.adapter = RowAdapter()
        lastFocus.remove("grid")
        trace("grid=${g.title}")
        if (screen == "grid") gridView.post { gridView.getChildAt(0)?.requestFocus() } else show("grid")
    }

    /** Favoris, rangés par type : chaînes, films, séries. */
    private fun favScreen() = openGrid("Favoris", "Tes chaînes, films et séries mis de côté", 3) {
        val n = { k: Int -> favList(k).size }
        listOf(
            Row(R.drawable.ic_tv, "TV en direct",
                if (n(LIVE) > 0) "${n(LIVE)} chaîne${if (n(LIVE) > 1) "s" else ""}" else "Aucune chaîne") {
                if (n(LIVE) == 0) toast("Aucune chaîne en favori") else openBrowse(LIVE, FAV)
            },
            Row(R.drawable.ic_film, "Films",
                if (n(MOVIE) > 0) "${n(MOVIE)} film${if (n(MOVIE) > 1) "s" else ""}" else "Aucun film") {
                if (n(MOVIE) == 0) toast("Aucun film en favori") else openBrowse(MOVIE, FAV)
            },
            Row(R.drawable.ic_series, "Séries",
                if (n(SERIES) > 0) "${n(SERIES)} série${if (n(SERIES) > 1) "s" else ""}" else "Aucune série") {
                if (n(SERIES) == 0) toast("Aucune série en favori") else openBrowse(SERIES, FAV)
            }
        )
    }

    private fun openGrid(title: String, intro: String = "", columns: Int = 3, builder: () -> List<Row>) =
        showGrid(GridState(title, intro, columns, builder), true)

    private fun refreshGrid() {
        val g = grid ?: return
        gridRows = g.builder()
        gridView.adapter?.notifyDataSetChanged()
    }

    private fun sleepLabel() =
        if (sleepUntil > System.currentTimeMillis()) "Arrêt à ${hhmm.format(Date(sleepUntil))}" else "Désactivé"

    private fun settingsScreen() {
        if (profiles.isEmpty()) return
        openGrid("Réglages") {
            val resume = prefs.getBoolean("resume", true)
            val auto = prefs.getBoolean("autostart", false)
            val ts = prefs.getBoolean("forceTs", false)
            val autoQ = autoQuality()
            val uaS = prefs.getBoolean("uaSolea", false)
            val rapAuto = prefs.getBoolean("reminderAuto", true)
            val voix = prefs.getBoolean("voiceMode", true)
            val byName = prefs.getString("sort", "num") == "name"
            listOf(
                Row(R.drawable.ic_list, "Mes playlists", "${profiles.size} enregistrée(s) · ${profiles[active].name}") { playlistsScreen() },
                Row(R.drawable.ic_user, "Mon compte", if (expiry.isNotEmpty()) "Actif jusqu'au $expiry" else "Infos de la playlist") { accountScreen() },
                Row(R.drawable.ic_globe, "Pays affichés", countriesLabel().replaceFirstChar { it.uppercase() }) { countriesMenu() },
                Row(R.drawable.ic_sort, "Tri des listes", if (byName) "De A à Z" else "Ordre du fournisseur") {
                    prefs.edit().putString("sort", if (byName) "num" else "name").apply(); refreshGrid()
                },
                Row(R.drawable.ic_guide, "Guide TV en grille", "Toutes les chaînes heure par heure") { epgScreen() },
                Row(R.drawable.ic_lock, "Contrôle parental", "${locked.size} catégorie(s) verrouillée(s)") { parentalScreen() },
                Row(R.drawable.ic_play, "Reprise de lecture", "Reprendre films et épisodes là où tu t'es arrêté", resume) {
                    prefs.edit().putBoolean("resume", !resume).apply(); refreshGrid()
                },
                Row(R.drawable.ic_live, "Chaîne au démarrage", "Relancer la dernière chaîne à l'ouverture", auto) {
                    prefs.edit().putBoolean("autostart", !auto).apply(); refreshGrid()
                },
                Row(R.drawable.ic_moon, "Minuteur de veille", sleepLabel()) { sleepMenu() },
                Row(R.drawable.ic_film, "Format des flux", if (ts) "MPEG-TS" else "HLS (recommandé)") {
                    prefs.edit().putBoolean("forceTs", !ts).apply(); use(active)
                },
                Row(R.drawable.ic_live, "Format d'image", aspectLabel()) {
                    setAspect(when (prefs.getString("aspect", "fit")) { "fit" -> "zoom"; "zoom" -> "fill"; else -> "fit" })
                    refreshGrid()
                },
                Row(R.drawable.ic_guide, "Sous-titres",
                    "${subSizeLabel()} · ${subColorLabel()} · ${subBgLabel()}") { subtitlesScreen() },
                Row(R.drawable.ic_play, "Qualité automatique",
                    if (autoQ) "Passe en HD si la 4K ne suit pas" else "Toujours la qualité demandée", autoQ) {
                    prefs.edit().putBoolean("autoQuality", !autoQ).apply(); refreshGrid()
                },
                Row(R.drawable.ic_live, "Renfort de volume", gainLabel()) {
                    prefs.edit().putString("boost", when (prefs.getString("boost", "1")) {
                        "0" -> "1"; "1" -> "2"; "2" -> "3"; else -> "0"
                    }).apply()
                    applyAudioFx(); refreshGrid()
                },
                Row(R.drawable.ic_play, "Voix plus claires",
                    if (voix) "Dialogues remontés, musique freinée" else "Son d'origine", voix) {
                    prefs.edit().putBoolean("voiceMode", !voix).apply(); applyAudioFx(); refreshGrid()
                },
                Row(R.drawable.ic_guide, "Rappels du guide",
                    if (rapAuto) "Prévenir et basculer sur la chaîne" else "Prévenir seulement", rapAuto) {
                    prefs.edit().putBoolean("reminderAuto", !rapAuto).apply(); refreshGrid()
                },
                Row(R.drawable.ic_globe, "Signature de l'application",
                    if (uaS) "Soléa" else "VLC (par défaut)", uaS) {
                    prefs.edit().putBoolean("uaSolea", !uaS).apply()
                    uaSwappedFor = null
                    // sans cette ligne la bascule ne changeait rien du tout : le lecteur gardait
                    // la signature choisie au démarrage, et on restait en 403 sans comprendre
                    httpFactory.setUserAgent(streamUa())
                    toast("Signature : " + (if (!uaS) "Soléa" else "VLC") + " — elle s'applique à la prochaine lecture")
                    refreshGrid()
                },
                Row(R.drawable.ic_guide, "Lien du guide TV (XMLTV)", profiles[active].epg.ifEmpty { "Automatique" }) {
                    askText("Lien du guide TV (XMLTV, .xml ou .xml.gz)", profiles[active].epg, "Automatique" to "") {
                        profiles[active] = profiles[active].copy(epg = it)
                        use(active)
                    }
                },
                Row(R.drawable.ic_refresh, "Actualiser la playlist", "Recharger chaînes, films, séries et guide") { use(active) },
                Row(R.drawable.ic_play, "Lecteur vidéo", playerLabel()) {
                    val next = when (prefs.getString("player", "internal")) { "internal" -> "vlc"; "vlc" -> "mx"; else -> "internal" }
                    prefs.edit().putString("player", next).apply(); refreshGrid()
                },
                Row(R.drawable.ic_check, "Vérifier ma playlist", "Teste vraiment ton fournisseur : chaînes, films, séries") { diagnosticScreen() },
                Row(R.drawable.ic_download, "Mises à jour", "Version ${appVersion()} · vérifier maintenant") { checkUpdate(true) },
                Row(R.drawable.ic_info, "À propos", "Soléa ${appVersion()}") {
                    AlertDialog.Builder(this).setTitle("Soléa ${appVersion()}")
                        .setMessage("Lecteur IPTV fait pour Ethan.\nLit les comptes Xtream Codes et les playlists M3U.\nAucun contenu n'est fourni par l'application.")
                        .setPositiveButton("OK", null).show()
                }
            )
        }
    }

    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (e: Exception) {
        ""
    }

    /**
     * Apparence des sous-titres. Elle n'était réglable que depuis le menu ☰ d'un flux qui propose
     * des pistes : impossible à préparer tranquillement, et introuvable pour qui ne tombe jamais
     * sur un tel flux. Le choix de la piste, lui, dépend du flux et reste dans le menu ☰.
     */
    private fun subtitlesScreen() = openGrid(
        "Sous-titres",
        "L'apparence s'applique à tous les flux. Le choix de la piste, lui, reste dans le menu ☰ pendant la lecture.", 3
    ) {
        listOf(
            Row(R.drawable.ic_info, "Taille", subSizeLabel()) {
                setSub("subSize", when (prefs.getString("subSize", "n")) {
                    "s" -> "n"; "n" -> "l"; "l" -> "xl"; else -> "s"
                })
                refreshGrid()
            },
            Row(R.drawable.ic_info, "Couleur", subColorLabel()) {
                setSub("subColor", if (prefs.getString("subColor", "w") == "y") "w" else "y")
                refreshGrid()
            },
            Row(R.drawable.ic_info, "Fond", subBgLabel()) {
                setSub("subBg", when (prefs.getString("subBg", "shadow")) {
                    "shadow" -> "box"; "box" -> "none"; else -> "shadow"
                })
                refreshGrid()
            }
        )
    }

    private fun playlistsScreen() {
        if (screen == "loading" || profiles.isEmpty()) return
        openGrid("Mes playlists") {
            profiles.mapIndexed { i, p ->
                Row(R.drawable.ic_list, p.name,
                    (if (p.xtream) "Xtream Codes" else "Lien M3U") + if (i == active) " · utilisée en ce moment" else " · appuie pour l'utiliser ou la modifier",
                    if (i == active) true else null) { profileActions(i) }
            } + Row(R.drawable.ic_plus, "Ajouter une playlist", "Compte Xtream Codes ou lien M3U") { editProfile(null) }
        }
    }

    // ======================= Vérifier ma playlist =======================

    private val diag = ArrayList<Row>()

    private fun diagAdd(icon: Int, title: String, sub: String) = runOnUiThread {
        diag.removeAll { it.title.startsWith("Vérification en cours") }
        diag += Row(icon, title, sub)
        if (screen == "grid") refreshGrid()
    }

    /** Vrai si l'adresse répond et envoie des données (lecture des premiers octets seulement). */
    private fun probe(url: String): Boolean = try {
        Net.open(url).use { it.read(ByteArray(512)) > 0 }
    } catch (e: Exception) {
        false
    }

    /** Test réel, avec TA connexion et TON fournisseur : compte, catégories, contenus, et quelques flux essayés pour de vrai. */
    private fun diagnosticScreen() {
        diag.clear()
        diag += Row(R.drawable.ic_refresh, "Vérification en cours…", "Ne ferme pas cet écran")
        openGrid("Vérifier ma playlist", "Test réel de ta connexion et de ton fournisseur") { diag.toList() }
        val x = xt
        thread {
            try {
                diagAdd(R.drawable.ic_user, "Compte", if (expiry.isNotEmpty()) "Connexion OK · actif jusqu'au $expiry" else "Connexion OK")
                val names = mapOf(LIVE to "Chaînes", MOVIE to "Films", SERIES to "Séries")
                for (k in listOf(LIVE, MOVIE, SERIES)) {
                    val cats = catList[k].orEmpty()
                    if (cats.isEmpty()) { diagAdd(R.drawable.ic_info, names[k]!!, "Aucune catégorie chez ce fournisseur"); continue }
                    var shown = ""
                    var items: List<Item> = emptyList()
                    for (c in cats.filter { countryOk(it.name) }.take(4)) {
                        items = if (x != null) x.streams(k, c.id) else (mList(k).filter { it.group == c.name })
                        if (items.isNotEmpty()) { shown = c.name; break }
                    }
                    diagAdd(if (items.isNotEmpty()) R.drawable.ic_live else R.drawable.ic_info, names[k]!!,
                        "${cats.size} catégories" + if (items.isNotEmpty()) " · « $shown » : ${items.size} éléments, premier : ${items.first().name}" else " · aucune vide trouvée")
                    // quelques flux essayés pour de vrai (chaînes et films ; une chaîne à la fois pour respecter la limite d'écrans)
                    if (k != SERIES && items.isNotEmpty()) {
                        val sample = (0 until minOf(5, items.size)).map { items[it * items.size / minOf(5, items.size)] }
                        var ok = 0
                        val bad = ArrayList<String>()
                        for (smp in sample) if (probe(smp.url)) ok++ else bad += smp.name
                        diagAdd(if (ok == sample.size) R.drawable.ic_play else R.drawable.ic_info, "Lecture : ${names[k]!!.lowercase()}",
                            "$ok sur ${sample.size} répondent" + if (bad.isNotEmpty()) " · muets : ${bad.take(3).joinToString(", ")}" else "")
                    }
                }
                val adult = catList.values.flatten().any { Names.ADULT.containsMatchIn(it.name) }
                diagAdd(R.drawable.ic_lock, "Contenu adulte", if (adult) "⚠ une catégorie adulte est visible" else "Aucun : tout est masqué")
                diagAdd(R.drawable.ic_info, "Terminé", "Si une ligne affiche « muets », ce flux ne répond pas chez ton fournisseur")
            } catch (e: Exception) {
                diagAdd(R.drawable.ic_info, "Vérification interrompue", e.message ?: "erreur réseau")
            }
        }
    }

    private fun accountScreen() {
        val p = profiles.getOrNull(active) ?: return
        openGrid("Mon compte", p.name) {
            val info = accountInfo.lines().filter { it.contains(" : ") }.map { l ->
                Row(R.drawable.ic_info, l.substringBefore(" : "), l.substringAfter(" : "))
            }.ifEmpty { listOf(Row(R.drawable.ic_info, "Playlist M3U", p.url)) }
            val counts = if (xt == null) listOf(Row(R.drawable.ic_live, "Contenu", "${live.size} chaînes · ${movies.size} films · ${series.size} séries")) else emptyList()
            info + counts + listOf(
                Row(R.drawable.ic_refresh, "Actualiser", "Recharger le compte") { use(active) },
                Row(R.drawable.ic_list, "Changer de playlist", "${profiles.size} enregistrée(s)") { playlistsScreen() },
                Row(R.drawable.ic_logout, "Modifier les identifiants", "URL, utilisateur, mot de passe") { editProfile(active) }
            )
        }
    }

    private fun parentalScreen() = requirePin {
        openGrid("Contrôle parental", "Les catégories verrouillées demandent ton code avant de s'ouvrir. Appuie sur une catégorie pour la verrouiller ou la déverrouiller.") {
            val names = catList.values.flatten().map { it.name }.distinct().filter { countryOk(it) || it in locked }
            listOf(Row(R.drawable.ic_lock, "Changer le code", "Choisir un nouveau code à 4 chiffres") {
                // le code n'est plus effacé d'avance : annuler ici laissait l'app sans aucun code,
                // donc sans contrôle parental du tout, et les catégories verrouillées s'ouvraient
                // au premier code venu. Le nouveau code n'est écrit qu'une fois tapé en entier.
                requirePin(nouveau = true) { toast("Nouveau code enregistré") }
            }) + names.map { n ->
                Row(if (n in locked) R.drawable.ic_lock else R.drawable.ic_live, n, if (n in locked) "Verrouillée" else "Accessible", n in locked) {
                    if (!locked.remove(n)) locked += n
                    prefs.edit().putStringSet("locked", HashSet(locked)).apply()
                    unlocked.clear()
                    refreshGrid()
                }
            }
        }
    }

    // ======================= Guide TV en grille =======================

    private var epgSpan = 3 * 3_600_000L

    /** Guide des chaînes de la catégorie en cours (ou de la première), sur 3 heures. */
    private fun epgScreen() {
        val cat = if (mode == LIVE && curCat !in listOf(FAV, RECENT) && shown.isNotEmpty()) curCat
            else catList[LIVE].orEmpty().map { it.name }.firstOrNull { countryOk(it) && it !in locked } ?: return toast("Aucune chaîne")
        itemsFor(LIVE, cat) { list ->
            epgChannels = list.filter(::visible).take(200)
            val hasReplay = epgChannels.any { it.archive > 0 }
            epgSpan = if (hasReplay) 4 * 3_600_000L else 3 * 3_600_000L
            epgStart = System.currentTimeMillis() / 1_800_000L * 1_800_000L - if (hasReplay) 2 * 3_600_000L else 0L
            crumb("epg", "Guide TV")
            val r = screens["epg"]!!
            r.findViewById<TextView>(R.id.epg_cat).text = cat
            val times = r.findViewById<FrameLayout>(R.id.epg_times)
            times.removeAllViews()
            val w = epgWidth()
            val slots = (epgSpan / 1_800_000L).toInt()
            for (i in 0 until slots) {
                times.addView(TextView(this).apply {
                    text = hhmm.format(Date(epgStart + i * 1_800_000L))
                    setTextColor(col(R.color.mute)); textSize = 12f
                    typeface = androidx.core.content.res.ResourcesCompat.getFont(this@MainActivity, R.font.instrument_regular)
                }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = (w.toFloat() * i / slots).toInt()
                })
            }
            epgRows.adapter = EpgAdapter()
            lastFocus.remove("epg")
            trace("epg rows=${epgChannels.size}")
            show("epg")
        }
    }

    /** Replay d'un programme passé (chaînes qui le proposent). */
    private fun playReplay(c: Item, p: Prog) {
        val x = xt ?: return
        val rp = Item(MOVIE, "replay${c.id}-${p.start}", "${c.name} · ${p.title} (replay)", c.logo, c.group,
            x.replayUrl(c.id, p.start, p.stop))
        // Un flux timeshift n'annonce aucune durée au lecteur : la barre d'avancement restait
        // à zéro pendant trois quarts d'heure. La durée, on la connaît pourtant : c'est celle
        // du programme. On l'enregistre avant de lancer, updateOsd ira la chercher.
        rememberDur(rp.url, ((p.stop - p.start) / 1000L).coerceIn(0L, 86_400L).toInt(), "")
        trace("replay ${c.name} ${hhmm.format(Date(p.start))}")
        play(rp, 0L)
        goFull()
    }

    /** Largeur en pixels de la zone des programmes. */
    private fun epgWidth(): Int = resources.displayMetrics.widthPixels - dp(80f + 200f).toInt()

    inner class EpgAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        init { setHasStableIds(true) }
        override fun getItemId(position: Int) = epgChannels[position].favKey.hashCode().toLong()
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder = VH(inflate(parent, R.layout.item_epg_row))
        override fun getItemCount() = epgChannels.size
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            val c = epgChannels[position]
            val v = h.itemView
            v.findViewById<TextView>(R.id.r_name).text = c.name
            val init = v.findViewById<TextView>(R.id.r_init)
            init.text = initials(c.name); init.background = fallback(c.name); init.visibility = View.VISIBLE
            v.findViewById<ImageView>(R.id.r_logo).load(c.logo.ifEmpty { null }) {
                listener(onSuccess = { _, _ -> init.visibility = View.INVISIBLE })
            }
            fetchEpg(c)
            val box = v.findViewById<FrameLayout>(R.id.r_progs)
            box.removeAllViews()
            val w = epgWidth()
            val end = epgStart + epgSpan
            val now = System.currentTimeMillis()
            val progs = epgOf(c).filter { it.stop > epgStart && it.start < end }
                .ifEmpty { listOf(Prog(epgStart, end, if (epgPending(c)) "Chargement du programme…" else c.name, "")) }
            for (p in progs) {
                val l = ((maxOf(p.start, epgStart) - epgStart) * w / epgSpan).toInt()
                val r = ((minOf(p.stop, end) - epgStart) * w / epgSpan).toInt()
                if (r - l < dp(8f)) continue
                val isNow = p.start <= now && now < p.stop
                val replay = c.archive > 0 && p.stop <= now && now - p.start < c.archive * 86_400_000L && xt != null
                val cell = TextView(this@MainActivity).apply {
                    text = (if (replay) "⟲ " else if (p.start > now && hasReminder(c, p)) "🔔 " else "") +
                        "${p.title}\n${hhmm.format(Date(p.start))} – ${hhmm.format(Date(p.stop))}"
                    maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(col(R.color.ink)); textSize = 12f
                    typeface = androidx.core.content.res.ResourcesCompat.getFont(this@MainActivity, R.font.instrument_semibold)
                    setPadding(dp(10f).toInt(), 0, dp(6f).toInt(), 0)
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setBackgroundResource(if (isNow) R.drawable.epg_now else R.drawable.epg_prog)
                    isFocusable = true; isClickable = true
                    setOnClickListener {
                        when {
                            replay -> playReplay(c, p)
                            isNow -> { play(c); goFull() }
                            p.stop <= now -> toast("Pas de replay pour ce programme")
                            else -> toggleReminder(c, p)
                        }
                    }
                }
                box.addView(cell, FrameLayout.LayoutParams(r - l - dp(4f).toInt(), FrameLayout.LayoutParams.MATCH_PARENT).apply { leftMargin = l })
            }
            if (now in epgStart until end) {
                val x = ((now - epgStart) * w / epgSpan).toInt()
                box.addView(View(this@MainActivity).apply { setBackgroundColor(col(R.color.rose)) },
                    FrameLayout.LayoutParams(dp(2f).toInt(), FrameLayout.LayoutParams.MATCH_PARENT).apply { leftMargin = x })
            }
        }
    }

    // ======================= Panneau d'options de lecture =======================

    private fun sideOpen() = screens["player"]!!.findViewById<View>(R.id.p_side).visibility == View.VISIBLE

    private fun closeSide() {
        screens["player"]!!.findViewById<View>(R.id.p_side).visibility = View.GONE
        trace("side=closed")
    }

    private fun openSide(focusKey: String? = null) {
        val c = current ?: return
        val side = screens["player"]!!.findViewById<View>(R.id.p_side)
        val list = screens["player"]!!.findViewById<android.widget.LinearLayout>(R.id.p_side_list)
        list.removeAllViews()
        var toFocus: View? = null
        var first: View? = null

        fun section(title: String, chips: List<Triple<String, Boolean, () -> Unit>>) {
            if (chips.isEmpty()) return
            list.addView(TextView(this).apply {
                text = title
                setTextColor(col(R.color.mute)); textSize = 13f
                typeface = androidx.core.content.res.ResourcesCompat.getFont(this@MainActivity, R.font.instrument_regular)
                setPadding(0, dp(14f).toInt(), 0, dp(6f).toInt())
            })
            val row = android.widget.LinearLayout(this)
            val scroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
            chips.forEach { (label, selected, act) ->
                val chip = layoutInflater.inflate(R.layout.item_season, row, false) as TextView
                chip.text = label
                chip.isSelected = selected
                chip.setTextColor(if (selected) col(R.color.bg) else col(R.color.ink))
                chip.setOnFocusChangeListener { _, f ->
                    chip.setTextColor(if (f) col(R.color.onsun) else if (selected) col(R.color.bg) else col(R.color.ink))
                }
                chip.setOnClickListener { act(); openSide("$title|$label") }
                row.addView(chip)
                if (first == null) first = chip
                if (focusKey == "$title|$label" || (focusKey == null && selected && toFocus == null)) toFocus = chip
            }
            list.addView(scroll)
        }

        val groups = player.currentTracks.groups
        fun tracks(type: Int): List<Triple<String, Boolean, () -> Unit>> {
            val out = ArrayList<Triple<String, Boolean, () -> Unit>>()
            for (g in groups) {
                if (g.type != type) continue
                for (i in 0 until g.length) {
                    if (!g.isTrackSupported(i)) continue
                    val f = g.getTrackFormat(i)
                    val lang = f.language?.takeIf { it != "und" }?.let { Locale.forLanguageTag(it).displayLanguage }
                    val label = if (type == C.TRACK_TYPE_VIDEO) (if (f.height > 0) "${f.height}p" else "Piste ${i + 1}")
                        else f.label ?: lang?.replaceFirstChar { it.uppercase() } ?: "Piste ${i + 1}"
                    val grp = g.mediaTrackGroup
                    out += Triple(label, g.isTrackSelected(i)) {
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(type, false)
                            .setOverrideForType(TrackSelectionOverride(grp, i)).build()
                    }
                }
            }
            return out
        }
        val params = player.trackSelectionParameters
        section("Langue audio", tracks(C.TRACK_TYPE_AUDIO))
        val subs = tracks(C.TRACK_TYPE_TEXT)
        section("Sous-titres", listOf(Triple("Désactivés", subs.none { it.second }, {
            player.trackSelectionParameters = params.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        })) + subs)
        // apparence des sous-titres : seulement quand il y en a, pour ne pas allonger le menu
        if (subs.isNotEmpty()) {
            val ssz = prefs.getString("subSize", "n")
            section("Taille des sous-titres", listOf(
                Triple("Petite", ssz == "s", { setSub("subSize", "s") }),
                Triple("Normale", ssz == "n", { setSub("subSize", "n") }),
                Triple("Grande", ssz == "l", { setSub("subSize", "l") }),
                Triple("Très grande", ssz == "xl", { setSub("subSize", "xl") })
            ))
            val scl = prefs.getString("subColor", "w")
            section("Couleur des sous-titres", listOf(
                Triple("Blanc", scl == "w", { setSub("subColor", "w") }),
                Triple("Jaune", scl == "y", { setSub("subColor", "y") })
            ))
            val sbg = prefs.getString("subBg", "shadow")
            section("Fond des sous-titres", listOf(
                Triple("Contour", sbg == "shadow", { setSub("subBg", "shadow") }),
                Triple("Bandeau noir", sbg == "box", { setSub("subBg", "box") }),
                Triple("Aucun", sbg == "none", { setSub("subBg", "none") })
            ))
        }
        val vids = tracks(C.TRACK_TYPE_VIDEO)
        val auto = params.overrides.values.none { it.type == C.TRACK_TYPE_VIDEO }
        if (vids.size > 1) section("Qualité vidéo", listOf(Triple("Auto", auto, {
            player.trackSelectionParameters = params.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).build()
        })) + vids.map { Triple(it.first, !auto && it.second, it.third) })
        val asp = prefs.getString("aspect", "fit")
        section("Format d'image", listOf(
            Triple("Original", asp == "fit", { setAspect("fit") }),
            Triple("Plein écran", asp == "zoom", { setAspect("zoom") }),
            Triple("Étiré à l'écran", asp == "fill", { setAspect("fill") })
        ))
        val mins = listOf(0, 15, 30, 60, 90, 120)
        val left = if (sleepUntil > System.currentTimeMillis()) ((sleepUntil - System.currentTimeMillis()) / 60_000 + 1).toInt() else 0
        section("Minuteur de veille", mins.map { m ->
            Triple(if (m == 0) "Désactivé" else if (m < 60) "$m min" else "${m / 60} h${if (m % 60 > 0) " 30" else ""}",
                if (m == 0) left == 0 else left in (m - 14)..m && left > 0, { setSleep(m) })
        })
        // un replay ne se met pas de côté : il n'existe que quelques jours chez le fournisseur
        if (!c.id.startsWith("replay"))
            section("Favoris", listOf(Triple(if (c.favKey in favs) "★ Dans mes favoris" else "☆ Ajouter aux favoris", c.favKey in favs, { toggleFav(c) })))

        side.visibility = View.VISIBLE
        ui.removeCallbacks(hideOsd)
        trace("side=open")
        (toFocus ?: first)?.let { v -> v.post { v.requestFocus() } }
    }

    private fun setSleep(m: Int) {
        ui.removeCallbacks(sleepRun)
        if (m > 0) {
            sleepUntil = System.currentTimeMillis() + m * 60_000L
            ui.postDelayed(sleepRun, m * 60_000L)
            toast("La lecture s'arrêtera à ${hhmm.format(Date(sleepUntil))}")
        } else {
            sleepUntil = 0L
            toast("Minuteur désactivé")
        }
    }

    private fun sleepMenu() {
        val labels = arrayOf("Désactivé", "15 min", "30 min", "1 h", "1 h 30", "2 h")
        val mins = intArrayOf(0, 15, 30, 60, 90, 120)
        AlertDialog.Builder(this).setTitle("Minuteur de veille").setItems(labels) { _, w ->
            setSleep(mins[w])
            if (screen == "grid") refreshGrid()
        }.show()
    }


    private fun profileActions(i: Int) {
        AlertDialog.Builder(this).setTitle(profiles[i].name)
            .setItems(arrayOf("Utiliser", "Modifier", "Supprimer")) { _, w ->
                when (w) {
                    0 -> use(i)
                    1 -> editProfile(i)
                    2 -> AlertDialog.Builder(this)
                        .setMessage("Supprimer « ${profiles[i].name} » ?")
                        .setPositiveButton("Supprimer") { _, _ ->
                            val wasActive = i == active
                            profiles.removeAt(i)
                            if (i < active) active--
                            if (active >= profiles.size) active = 0
                            saveProfiles()
                            when {
                                profiles.isEmpty() -> { stopPlayback(); current = null; stack.clear(); editProfile(null) }
                                wasActive -> use(active)
                                screen == "grid" -> refreshGrid()
                            }
                        }
                        .setNegativeButton("Annuler", null)
                        .show()
                }
            }.show()
    }

    private fun askText(title: String, value: String, neutral: Pair<String, String>, onOk: (String) -> Unit) {
        val input = EditText(this).apply { setText(value); setSingleLine(); setSelectAllOnFocus(true) }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("Valider") { _, _ -> onOk(input.text.toString().trim()) }
            .setNeutralButton(neutral.first) { _, _ -> onOk(neutral.second) }
            .setNegativeButton("Annuler", null)
            .show()
    }

    /** Code parental avec pavé numérique (télécommande) ; les touches chiffres marchent aussi. */
    /**
     * Entrée unique pour toute lecture que l'utilisateur déclenche d'un clic : rien de verrouillé
     * ne part sans le code. On ne retire pas la chaîne de la liste, sinon les numéros se décalent.
     */
    private fun playGuarded(item: Item, start: Long = -1L) {
        if (visible(item)) { play(item, start); goFull(); return }
        trace("parental refus ${item.favKey}")
        // le code n'ouvre que la catégorie demandée, pas tout le reste du catalogue
        requirePin { unlocked += item.group; play(item, start); goFull() }
    }

    private fun requirePin(nouveau: Boolean = false, onOk: () -> Unit) {
        trace("pinDialog")
        val pin = prefs.getString("pin", "") ?: ""
        // `nouveau` : on change un code existant. Tant qu'il n'est pas remplacé, l'ancien reste valable.
        val creating = nouveau || pin.isEmpty()
        val v = layoutInflater.inflate(R.layout.dialog_pin, null)
        val msg = v.findViewById<TextView>(R.id.pin_msg)
        val dots = v.findViewById<TextView>(R.id.pin_dots)
        val pad = v.findViewById<android.widget.GridLayout>(R.id.pin_pad)
        msg.text = if (creating) "Choisis un code à 4 chiffres" else "Entre ton code"
        val dialog = AlertDialog.Builder(this).setView(v).create()
        var typed = ""
        fun render() {
            dots.text = (0 until 4).joinToString("   ") { if (it < typed.length) "●" else "○" }
        }
        fun press(key: String) {
            if (key == "⌫") typed = typed.dropLast(1) else if (typed.length < 4) typed += key
            render()
            if (typed.length == 4) {
                when {
                    creating -> { prefs.edit().putString("pin", typed).apply(); trace("pinOk"); dialog.dismiss(); onOk() }
                    typed == pin -> { trace("pinOk"); dialog.dismiss(); onOk() }
                    else -> { typed = ""; render(); msg.text = "Code incorrect, réessaie" }
                }
            }
        }
        render()
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "✕", "0", "⌫")
        var firstKey: View? = null
        for (k in keys) {
            val b = layoutInflater.inflate(R.layout.item_season, pad, false) as TextView
            b.text = k
            b.gravity = android.view.Gravity.CENTER
            b.textSize = 20f
            b.setOnFocusChangeListener { _, f -> b.setTextColor(if (f) col(R.color.onsun) else col(R.color.ink)) }
            b.setOnClickListener { if (k == "✕") dialog.dismiss() else press(k) }
            pad.addView(b, android.widget.GridLayout.LayoutParams().apply {
                width = dp(68f).toInt(); height = dp(52f).toInt()
                setMargins(dp(5f).toInt(), dp(5f).toInt(), dp(5f).toInt(), dp(5f).toInt())
            })
            if (firstKey == null) firstKey = b
        }
        dialog.setOnKeyListener { _, code, e ->
            if (e.action == KeyEvent.ACTION_DOWN && code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
                press((code - KeyEvent.KEYCODE_0).toString()); true
            } else if (e.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_DEL) {
                press("⌫"); true
            } else false
        }
        dialog.show()
        firstKey?.post { firstKey?.requestFocus() }
    }

    // ======================= Petits outils d'interface =======================

    private fun dp(v: Float) = v * resources.displayMetrics.density

    private fun col(id: Int) = ContextCompat.getColor(this, id)

    private fun fallback(seed: String): GradientDrawable {
        val i = (seed.hashCode() and 0x7fffffff) % PALETTE.size
        return GradientDrawable().apply { setColor(PALETTE[i]); cornerRadius = dp(10f) }
    }

    private fun initials(name: String) =
        name.split(' ', '-', '_').filter { it.isNotEmpty() && it[0].isLetterOrDigit() }.take(3)
            .joinToString("") { it.take(1).uppercase() }.ifEmpty { "TV" }

    private fun zoom(v: View, scale: Float, also: ((Boolean) -> Unit)? = null) {
        v.setOnFocusChangeListener { view, f ->
            view.animate().scaleX(if (f) scale else 1f).scaleY(if (f) scale else 1f).setDuration(80).start()
            also?.invoke(f)
        }
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    private fun showStatus(text: String, autoHideMs: Long = 4_000) {
        status.text = text
        status.visibility = View.VISIBLE
        ui.removeCallbacks(hideStatus)
        if (autoHideMs > 0) ui.postDelayed(hideStatus, autoHideMs)
    }

    // ======================= Adaptateurs de listes =======================

    private class VH(v: View) : RecyclerView.ViewHolder(v)

    private fun inflate(parent: ViewGroup, layout: Int): View =
        LayoutInflater.from(parent.context).inflate(layout, parent, false)

    inner class RowAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        init { setHasStableIds(true) }
        override fun getItemId(position: Int) = (gridRows[position].title + "#" + position).hashCode().toLong()
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder = VH(inflate(parent, R.layout.item_setting))
        override fun getItemCount() = gridRows.size
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            val r = gridRows[position]
            val v = h.itemView
            v.findViewById<ImageView>(R.id.s_icon).setImageResource(r.icon)
            v.findViewById<TextView>(R.id.s_title).text = r.title
            v.findViewById<TextView>(R.id.s_sub).apply {
                text = r.sub
                visibility = if (r.sub.isEmpty()) View.GONE else View.VISIBLE
            }
            v.findViewById<View>(R.id.s_switch).apply {
                visibility = if (r.on == null) View.GONE else View.VISIBLE
                if (r.on != null) setBackgroundResource(if (r.on) R.drawable.switch_on else R.drawable.switch_off)
            }
            zoom(v, 1.03f)
            v.setOnClickListener { r.action?.invoke() }
        }
    }

    inner class CatAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        init { setHasStableIds(true) }
        override fun getItemId(position: Int) = cats[position].hashCode().toLong()
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder = VH(inflate(parent, R.layout.item_cat))
        override fun getItemCount() = cats.size
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            val c = cats[position]
            val v = h.itemView
            val isLocked = c in locked && c !in unlocked
            v.findViewById<TextView>(R.id.cat_name).text = if (isLocked) "🔒 $c" else c
            v.findViewById<TextView>(R.id.cat_count).text = when {
                mode == SEARCH -> searchResults.size.toString()
                c == FAV -> favList(mode).size.toString()
                c == CONT -> inProgress().size.toString()
                c == RECENT || isLocked -> ""
                xt == null && c == ALL -> mList(mode).count(::visible).toString()
                xt == null -> mList(mode).count { it.group == c }.toString()
                else -> cache["$mode:${catId(mode, c)}"]?.size?.toString() ?: ""
            }
            v.isSelected = c == curCat
            v.setOnFocusChangeListener { _, f -> if (f) trace("catFocus=$c") }
            v.setOnClickListener {
                if (isLocked) requirePin {
                    unlocked += c
                    notifyDataSetChanged()
                    selectCat(c, true)
                } else selectCat(c, true)
            }
        }
    }

    inner class ChannelAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        init { setHasStableIds(true) }
        override fun getItemId(position: Int) = shown[position].favKey.hashCode().toLong()
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder = VH(inflate(parent, R.layout.item_channel))
        override fun getItemCount() = shown.size
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            val c = shown[position]
            val v = h.itemView
            v.findViewById<TextView>(R.id.ch_num).text = numOf(c).takeIf { it > 0 }?.toString() ?: "–"
            v.findViewById<TextView>(R.id.ch_name).text = c.name
            v.findViewById<TextView>(R.id.ch_now).text =
                nowNext(c).first?.let { "${hhmm.format(Date(it.start))}  ${it.title}" } ?: c.group
            v.findViewById<View>(R.id.ch_star).visibility = if (c.favKey in favs) View.VISIBLE else View.GONE
            val init = v.findViewById<TextView>(R.id.ch_init)
            init.text = initials(c.name)
            init.background = fallback(c.name)
            init.visibility = View.VISIBLE
            v.findViewById<ImageView>(R.id.ch_logo).load(c.logo.ifEmpty { null }) {
                listener(onSuccess = { _, _ -> init.visibility = View.INVISIBLE })
            }
            v.isSelected = c == current
            zoom(v, 1.02f) { f -> if (f) showEpg(c) }
            leftToCats(v, 0)
            v.setOnClickListener {
                if (current == c) goFull() else {
                    val old = shown.indexOf(current)
                    play(c)
                    if (old >= 0) notifyItemChanged(old)
                    notifyItemChanged(h.bindingAdapterPosition)
                    showEpg(c)
                }
            }
            v.setOnLongClickListener {
                toggleFav(c)
                notifyItemChanged(h.bindingAdapterPosition)
                true
            }
        }
    }

    inner class PosterAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        init { setHasStableIds(true) }
        override fun getItemId(position: Int) = shown[position].favKey.hashCode().toLong()
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder = VH(inflate(parent, R.layout.item_poster))
        override fun getItemCount() = shown.size
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            val it = shown[position]
            val v = h.itemView
            val frame = v.findViewById<View>(R.id.p_frame)
            frame.background = fallback(it.name)
            frame.clipToOutline = true
            val title = v.findViewById<TextView>(R.id.p_title)
            title.text = it.name
            title.visibility = View.VISIBLE
            val img = v.findViewById<ImageView>(R.id.p_img)
            img.scaleType = if (it.kind == LIVE) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            img.load(it.logo.ifEmpty { null }) {
                crossfade(true)
                listener(onSuccess = { _, _ -> if (it.kind != LIVE) title.visibility = View.GONE })
            }
            v.findViewById<TextView>(R.id.p_rate).apply {
                text = "★ ${it.rating}"
                visibility = if (it.rating.isNotEmpty()) View.VISIBLE else View.GONE
            }
            v.findViewById<TextView>(R.id.p_name).text = (if (it.favKey in favs) "★ " else "") + it.name
            val reprise = if (it.kind == SERIES) seriesResumeLabel(it) else ""
            v.findViewById<TextView>(R.id.p_sub).text = when {
                it.kind == LIVE -> "Chaîne · ${it.group}"
                reprise.isNotEmpty() -> "Reprendre $reprise"
                else -> listOf(it.year, it.group).filter { s -> s.isNotEmpty() }.joinToString(" · ")
            }
            // la barre jaune s'affiche partout, films comme séries, quel que soit l'écran
            val p = if (it.kind == SERIES) seriesProgress(it) else progressOf(it.url)
            v.findViewById<ProgressBar>(R.id.p_prog).apply {
                progress = (p * 100).toInt()
                visibility = if (it.kind != LIVE && p > 0.01f) View.VISIBLE else View.GONE
            }
            zoom(v, 1.07f)
            leftToCats(v, position % 5)
            v.setOnClickListener { _ ->
                // un épisode ou un replay n'a pas de fiche : l'ouvrir donnait un écran vide
                if (it.kind == LIVE || it.id.startsWith("ep") || it.id.startsWith("replay")) {
                    play(it); goFull()
                } else openDetail(it)
            }
            v.setOnLongClickListener { _ ->
                toggleFav(it)
                notifyItemChanged(h.bindingAdapterPosition)
                true
            }
        }
    }

    inner class SeasonAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private val keys = seasons.keys.toList()
        init { setHasStableIds(true) }
        override fun getItemId(position: Int) = keys[position].toLong()
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder = VH(inflate(parent, R.layout.item_season))
        override fun getItemCount() = keys.size
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            val s = keys[position]
            val tv = h.itemView as TextView
            tv.text = "Saison $s"
            tv.isSelected = s == curSeason
            tv.setTextColor(if (s == curSeason) col(R.color.bg) else col(R.color.ink))
            tv.setOnFocusChangeListener { _, f ->
                tv.setTextColor(if (f) col(R.color.onsun) else if (s == curSeason) col(R.color.bg) else col(R.color.ink))
            }
            tv.setOnClickListener {
                val old = keys.indexOf(curSeason)
                curSeason = s
                if (old >= 0) notifyItemChanged(old)
                notifyItemChanged(position)
                epsView.adapter = EpisodeAdapter()
                refreshDetailButtons()
            }
        }
    }

    inner class EpisodeAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private val eps = seasons[curSeason].orEmpty()
        init { setHasStableIds(true) }
        override fun getItemId(position: Int) = eps[position].id.hashCode().toLong()
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder = VH(inflate(parent, R.layout.item_episode))
        override fun getItemCount() = eps.size
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            val e = eps[position]
            val s = detail ?: return
            val v = h.itemView
            val frame = v.findViewById<View>(R.id.ep_frame)
            frame.background = fallback(s.name + e.num)
            frame.clipToOutline = true
            v.findViewById<ImageView>(R.id.ep_img).load(e.image.ifEmpty { null }) { crossfade(true) }
            v.findViewById<TextView>(R.id.ep_num).text = "S${e.season} · E${e.num}"
            v.findViewById<TextView>(R.id.ep_title).text = e.title.ifEmpty { "Épisode ${e.num}" }
            // certains panels ne donnent que l'entier : mieux vaut « 42 min » qu'une case vide
            v.findViewById<TextView>(R.id.ep_dur).text =
                e.duration.ifEmpty { if (e.durationSecs >= 60) "${e.durationSecs / 60} min" else "" }
            val p = progressOf(e.url)
            v.findViewById<ProgressBar>(R.id.ep_prog).apply {
                progress = (p * 100).toInt()
                visibility = if (p > 0.01f) View.VISIBLE else View.GONE
            }
            zoom(v, 1.07f)
            v.setOnClickListener { play(epItem(s, e)); goFull() }
        }
    }
}

/**
 * Décodeurs : FFmpeg d'abord pour le son (AC3, E-AC3, DTS, TrueHD, MP2…), la puce de l'appareil ensuite.
 * Sur les boîtiers bas de gamme, la puce annonce savoir lire l'AC3 puis ne sort aucun son : image sans son.
 * FFmpeg décode en logiciel et sort du PCM, que toutes les télés acceptent.
 */
@androidx.media3.common.util.UnstableApi
class SoleaRenderers(ctx: android.content.Context) : androidx.media3.exoplayer.DefaultRenderersFactory(ctx) {
    override fun buildAudioRenderers(
        context: android.content.Context, extensionRendererMode: Int,
        mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector, enableDecoderFallback: Boolean,
        audioSink: androidx.media3.exoplayer.audio.AudioSink, eventHandler: android.os.Handler,
        eventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener,
        out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>
    ) {
        super.buildAudioRenderers(context, EXTENSION_RENDERER_MODE_OFF, mediaCodecSelector, enableDecoderFallback,
            audioSink, eventHandler, eventListener, out)
        out.add(0, io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
    }
}
