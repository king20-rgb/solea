package com.ethan.iptv

import java.text.Normalizer

/**
 * Classement des chaînes françaises par rubrique (Généralistes, Info, Sport…), une seule fois par chaîne.
 * FICHIER GÉNÉRÉ par scripts/gen_rubrics.py à partir de scripts/rubrics_def.py : ne pas modifier à la main.
 */
object Rubrics {
    const val EVENTS = "Matchs & événements"
    const val OTHER = "Autres chaînes"
    val ORDER = listOf("Généralistes", "Info", "Sport", "Matchs & événements", "Cinéma & séries", "Enfants", "Documentaires", "Musique", "Régionales", "International", "Autres chaînes")

    private val RULES = listOf(
        "Régionales" to Regex("^FRANCE 3 (?!SERIES)[A-Z]|^F3 [A-Z]|^BFM (DICI|GRAND LILLE|GRAND LITTORAL|LYON|MARSEILLE|NICE|NORMANDIE|TOULON|PARIS|ALSACE|AZUR)|^TV ?MONACO|^TAHITI|^WEO|^NOVEGASY|^TV BREIZH LOCAL|^MA CHAINE SPORT"),
        "Enfants" to Regex("BOOMERANG|CANAL J\\b|CARTOON|DISNEY (CHANNEL|CHANNELL|JUNIOR|XD)|DISNEY CHANNEL|DREAM ?WORKS|GULLI|J ONE|J-ONE|MANGAS|NICK(ELODEON)?\\b|PIWI|TELETOON|TOONAMI|TIJI|BOING|CANAL\\+ (KIDS|FAMILY)|MGG TV|GAME ONE|BEIN KDS|SIMPSONS|CARTOONITO|NAT GEO KIDS"),
        "Info" to Regex("\\bBFM ?(TV|BUSINESS|2|PARIS|GRAND REPORTAGES)\\b|^BFM\$|\\bLCI\\b|C ?NEWS|FRANCE ?24|FRANCE ?INFO|EURONEWS|I24|^CNN\\b|BBC (WORLD|NEWS)|AL JAZEERA|CNBC|NHK|ARIRANG|TV5 ?MONDE INFO|CRTV NEWS|RECORD NEWS|FIGARO TV|TECH ?& ?ECO|CHAINE METEO|RMC TALK INFO|\\bLCP\\b|PUBLIC SENAT|RMC ALERTE|^BFM\\b"),
        "Matchs & événements" to Regex("CANAL\\+ LIVE \\d|\\bPPV\\b|FFF TV \\d"),
        "Sport" to Regex("SPORT|BEIN (MAX|1|2|3)|EURO ?SPORT|CANAL\\+ (FOOT|SPORT|360|F1|FORMULA|LIGUE|PREMIER LEAGUE|TOP 14|CAN\\b)|CANAL TOP 14|LIGUE (1|PREMIER)|L'? ?EQUIPE|EQUIDA?\\b|EQUIDIA|AB MOTEURS?|GOLF|INFOSPORT|FOOT ?24|\\bFOOT\\b|MULTI ?SPORTS|OL ?TV|\\bNBA\\b|FIGHTBOX|AUTO ?MOTO|^F1\\b|W SPORT|SUPER (FOOTBALL|LA LIGA|PREMIER)|RMC (AFTER FOOT|WOW)|OLPLAY|^ES1\\b|TENNIS|RUGBY"),
        "Documentaires" to Regex("ANIMAUX|DISCOVERY|HISTOIRE|NAT(IONAL|INAL)? ?GEO|PLANE?TE|PLANET PLUS|SCIENCES? ?(ET|&) ?VIE|USHUAIA|CHASSE|CRIME DISTRICT|MUSEUM|^SEASONS?\\b|TREK|\\bTLC\\b|DOCS?\\b|DOCUMENTARY|LOVE NATURE|HOMICIDE|RMC (DECOUVERTE|MYSTERE|MECANIC)|ABXPLORE|ORANGE EXPLORE|VICELAND|^ES1 CHANNEL|AUTOMOTO|GEO NATIONAL|L ?EQUIPE NATURE|^DEMAIN|TOUTE L"),
        "Musique" to Regex("\\bMTV\\b|^MCM|NRJ HITS|M6 MUSIC|^TRACE|CSTAR HITS|MELODY|MEZZO|DJAZZ|ONE TV|RFM TV|LFM TV|NRJ ?12 HITS|\\bHITS\\b|CLUBBING|OLYMPIA TV"),
        "Cinéma & séries" to Regex("CANAL\\+ (CINEMA|SERIES|BOX OFFICE|GRAND ECRAN|DOCS)|CANAL PLAY|A LA CARTE|MY CANAL|CINE ?\\+|CINE PREMIER|ORANGE (CINE|CINEMA|CINEMAX|SERIES|CLUB|PREMIUM)|\\bOCS\\b|TCM|^ACTION( MAX)?\$|COMEDIE ?\\+?\$|POLAR ?\\+|PARAMOUNT|WARNER TV|SYFY|13 ?EME RUE|SERIE CLUB|TF1 SERIES|FRANCE ?TV SERIES|BEIN CINEMA|ALTICE STUDIO|MY TF1 MAX|TEVA|NOVELAS|COMEDY CENTRAL|^E( ENTERTAINMENT)?\$|CINEMA|SERIES|FILMS?\\b"),
        "International" to Regex("^TV5|^RTS ?\\d|^ARTE ALLEMAND|EURO CHANNEL|^CRTV|^TRACE (AFRICA|LATINA|CARIBBEAN)|ASTRO CENTER|^RTBF"),
        "Généralistes" to Regex("^TF1( \\+1)?\$|^TF1 \\(|^FRANCE ?[2-5]( \\+1)?\$|^M6( \\+1)?\$|^M6 \\(|^C8|^W9|^TMC( \\+1)?\$|^TFX|^6 ?TER|^ARTE\$|^ARTE |^NRJ ?12\$|^C ?STAR\$|^CHERIE ?25|^RTL ?9|^PARIS PREMIERE|^BET\$|^BREIZH|^TV BREIZH|^CANAL\\+( 4K)?\$|^CANAL\\+ ?(HD)?\$|^CANAL\\+\$|^AB ?3|^SECRET STORY|^T18|^NUMERO ?23|^NT1|^HD1|^GULLI\$|^RMC STORY\$|^LA CHAINE|^AB1\$|^LE FIGARO")
    )
    private val FALLBACK = listOf(
        Regex("GENERAL") to "Généralistes",
        Regex("SPORT|LIGUE ?1|EQUIPE") to "Sport",
        Regex("CINEMA") to "Cinéma & séries",
        Regex("ENFANTS") to "Enfants",
        Regex("DOCUMENTAIRE") to "Documentaires",
        Regex("MUSIQUE") to "Musique"
    )
    private val ALIASES = listOf(
        Regex("\\bNAT(IONAL|INAL)? ?GEO(GRAPHIC)?\\b") to "NATGEO",
        Regex("\\bSCIENCES? ?(ET|&) ?VIE( TV)?\\b") to "SCIENCEETVIE",
        Regex("\\bCHASSE( ET| &)? ?PECHE\\b") to "CHASSEPECHE",
        Regex("^USHUAIA( T| TV)?\$") to "USHUAIA",
        Regex("^HISTOIRE( TV)?\$") to "HISTOIRE",
        Regex("^DISCOVERY( CHANNEL| TV)?\$") to "DISCOVERY",
        Regex("^SEASONS?\$") to "SEASONS",
        Regex("^COMEDIE ?\\+?\$") to "COMEDIE+",
        Regex("DISNEY CHANNELL") to "DISNEY CHANNEL",
        Regex("^BFM\$") to "BFM TV",
        Regex("\\bMOTEURS?\\b") to "MOTEURS",
        Regex("^L ?EQUIPE\$") to "L EQUIPE",
        Regex("^TOUTE L ?HISTOIRE\$") to "TOUTE L HISTOIRE",
        Regex("^PLANETE\\+? ?A ?(&|E)? ?E\$") to "PLANETE+ A&E",
        Regex("\\bPIWI ?\\+?\$") to "PIWI+"
    )
    private val QWORDS = listOf("UHD", "FHD", "HD", "4K", "8K", "SD", "HEVC", "RAW", "VIP", "H265", "50FPS", "60FPS").map { Regex("\\b" + it + "\\b") }
    private val SOURCES = Regex("^(GENERAL HD|SPORT HD|CINEMA HD|ENFANTS HD|DOCUMENTAIRE HD|MUSIQUE HD|FRANCE (VIP|HEVC|SPORT)|EURO ?SPORT|PRIME |L ?EQUIPE|LIGUE ?1\\+?|CANAL\\+ LIVE|.*\\bPPV\\b)")
    private val EVENT_SOURCES = Regex("\\bPPV\\b|CANAL\\+ LIVE")
    private val PLAIN_EVENTS = Regex("CANAL\\+ LIVE|FFF TV")
    private val PREFIX = Regex("^\\s*[\\[(]?([A-Za-z0-9+&][A-Za-z0-9+&-]{0,8})[\\])]?\\s*[:|]\\s*")
    private val MARKS = Regex("\\p{M}+")
    private val NONALNUM = Regex("[^A-Z0-9+&' ]")
    private val SPACES = Regex("\\s+")
    private val PARENS = Regex("\\([^)]*\\)")
    private val BEIN = Regex("\\bBEIN SPORTS?\\b")
    private val EURO = Regex("\\bEURO SPORT\\b")
    private val SEP = Regex("^\\s*([#=*~_\\-]{3,}|#)")
    private val STATE = Regex("^\\s*(LIVE|NEXT|UPCOMING|SOON|END|ENDED|REPLAY)\\s*\\|")
    private val FRPREFIX = Regex("^\\s*FR\\s*\\|")
    private val QSUFFIX = Regex("(\\s+(UHD|FHD|HD|4K|8K|SD|HEVC|RAW|VIP|H265))+\\s*$", RegexOption.IGNORE_CASE)
    /** La même mention de qualité, où qu'elle soit dans le nom (« M6 HD France »). */
    private val QANY = Regex("\\s*\\b(UHD|FHD|HD|4K|8K|SD|HEVC|RAW|VIP|H265)\\b\\s*", RegexOption.IGNORE_CASE)

    fun norm(s0: String): String {
        var s = s0
        s = s.replace("ᴴᴰ", " HD ")
        s = s.replace("ᴿᴬᵂ", " RAW ")
        s = s.replace("ⱽᴵᴾ", " VIP ")
        val t = MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").uppercase()
        return SPACES.replace(NONALNUM.replace(t, " "), " ").trim()
    }

    /** Lignes « #### TITRE #### » : séparateurs du fournisseur, pas des chaînes. */
    fun isSep(raw: String) = SEP.containsMatchIn(raw)

    /** « live » / « next » pour un match annoncé, « none » si vide ou terminé, « plain » sinon. */
    fun eventState(raw: String): String {
        val u = raw.uppercase()
        if (u.contains("NO EVENT")) return "none"
        val m = STATE.find(u) ?: return "plain"
        return when (m.groupValues[1]) { "LIVE" -> "live"; "NEXT", "UPCOMING", "SOON" -> "next"; else -> "none" }
    }

    private fun body(raw: String): String {
        val parts = raw.split('|').map { it.trim() }
        for (p in parts.asReversed()) if (PREFIX.containsMatchIn(p)) return PREFIX.replaceFirst(p, "")
        return PREFIX.replaceFirst(raw, "")
    }

    private fun clean(n: String): String {
        var s = PARENS.replace(n, " ")
        for (q in QWORDS) s = q.replace(s, " ")
        return SPACES.replace(s, " ").trim().removePrefix("FRI ")
    }

    private fun qrank(n: String): Int {
        val w = n.split(' ').toSet()
        return when {
            "SD" in w -> 6
            "HEVC" in w || "H265" in w -> 5
            "RAW" in w || "VIP" in w -> 4
            "4K" in w || "UHD" in w || "8K" in w -> 3
            "FHD" in w -> 1
            "HD" in w -> 0
            else -> 2
        }
    }

    /**
     * Libelle de qualite ramene a sa forme canonique, pour ne dedoublonner que ce qui est
     * vraiment la meme chose : 4K et UHD nomment le meme format, H265 est le nom technique de
     * HEVC. 8K n'est pas de l'UHD, et surtout RAW et VIP ne sont pas des qualites : ce sont deux
     * serveurs differents chez les fournisseurs, et quand l'un tombe l'autre est le plan B
     * manuel. Les fondre par rang faisait disparaitre « TF1 8K », « M6 VIP » et « TF1 H265 ».
     */
    private fun qcanon(n: String): String = when (val q = qlabel(n)) {
        "4K" -> "UHD"
        "H265" -> "HEVC"
        else -> q
    }

    /** Mention de qualite d'un nom normalise (« M6 UHD » -> « UHD ») ; vide s'il n'y en a pas. */
    private fun qlabel(n: String): String {
        val w = n.split(' ').toSet()
        for (q in listOf("8K", "4K", "UHD", "FHD", "HD", "SD", "HEVC", "H265", "RAW", "VIP")) if (q in w) return q
        return ""
    }

    private fun key(n0: String): String {
        var n = clean(n0)
        for ((rx, rep) in ALIASES) n = rx.replace(n, rep)
        n = BEIN.replace(n, "BEIN")
        n = EURO.replace(n, "EUROSPORT")
        return n.replace(" ", "").replace("'", "")
    }

    private fun classify(n: String, src: String): Pair<String, Boolean> {
        for ((r, rx) in RULES) if (rx.containsMatchIn(n)) return r to true
        for ((rx, r) in FALLBACK) if (rx.containsMatchIn(src)) return r to false
        return OTHER to false
    }

    /** Catégorie du fournisseur à reclasser ? (ex. « FR| GÉNÉRAL HD/4K »). */
    fun isSource(rawCat: String): Boolean = sourceNorm(rawCat)?.let { SOURCES.containsMatchIn(it) } ?: false

    fun sourceNorm(rawCat: String): String? =
        if (FRPREFIX.containsMatchIn(rawCat)) norm(FRPREFIX.replaceFirst(rawCat, "")) else null

    class Cand(val rank: Int, val rubric: String, val matched: Boolean, val item: Item)

    /**
     * Reclasse les chaînes lues (nom brut, chaîne propre, catégorie d'origine normalisée) :
     * une seule entrée par chaîne (meilleure qualité), rangée dans sa rubrique ; matchs en direct ou à venir seulement.
     */
    class Builder {
        private val cands = LinkedHashMap<String, MutableList<Cand>>()
        private val events = ArrayList<Pair<String, Item>>()

        fun add(raw: String, item: Item, srcNorm: String) {
            if (isSep(raw)) return
            if (EVENT_SOURCES.containsMatchIn(srcNorm)) {
                val st = eventState(raw)
                if (st == "live" || st == "next" || (st == "plain" && PLAIN_EVENTS.containsMatchIn(norm(raw)))) events += st to item
                return
            }
            val n0 = norm(body(raw))
            val (r, matched) = classify(clean(n0), srcNorm)
            cands.getOrPut(key(n0)) { ArrayList() } += Cand(qrank(n0), r, matched, item)
        }

        fun result(): Map<String, List<Item>> {
            val out = LinkedHashMap<String, MutableList<Item>>()
            for (lst in cands.values) {
                val sorted = lst.sortedBy { it.rank }
                val best = sorted[0]
                val rub = sorted.firstOrNull { it.matched }?.rubric ?: best.rubric
                // le guide des programmes n'est parfois rempli que sur une autre version (HEVC, 4K…) de la même chaîne
                // toutes les variantes qui ont un guide, dans l'ordre de qualité : l'app essaie chacune jusqu'à trouver des programmes
                val withGuide = sorted.map { it.item }.filter { it.tvgId.isNotEmpty() }
                val donor = withGuide.firstOrNull()
                val sids = withGuide.map { it.id }.distinct().take(8).joinToString(",")
                // une entree par qualite proposee (M6, M6 HD, M6 UHD, M6 4K) : on choisit la version qu'on veut,
                // la meilleure en premier. Toutes partagent le meme guide des programmes.
                var base = QSUFFIX.replace(best.item.name, "").ifBlank { best.item.name }.trim()
                // QSUFFIX n'enleve la mention de qualite qu'en fin de nom, alors que qlabel la
                // cherche partout : « M6 HD France » produisait l'entree « M6 HD France HD ».
                // On retire donc aussi celle du milieu avant de recoller le libelle.
                if (qlabel(norm(base)).isNotEmpty())
                    base = SPACES.replace(QANY.replace(base, " "), " ").trim().ifBlank { best.item.name }
                val labBase = qlabel(norm(base))
                val seen = HashSet<String>()
                val canons = HashSet<String>()
                for (c in sorted) {
                    val n = norm(c.item.name)
                    // deux flux de meme qualite : on n'en garde qu'un, meme quand ils s'annoncent
                    // autrement (« M6 4K » et « M6 UHD » sont tous deux de l'UHD). Dedouble sur le
                    // libelle canonique et non sur le rang : le rang mettait RAW avec VIP et 8K
                    // avec 4K, ce qui supprimait des flux qui n'etaient pas des doublons.
                    if (!canons.add(qcanon(n))) continue
                    val lab = qlabel(n)
                    val nm = if (lab.isEmpty() || lab == labBase) base else "$base $lab"
                    if (!seen.add(nm)) continue
                    out.getOrPut(rub) { ArrayList() } += c.item.copy(name = nm, group = "FR · $rub",
                        tvgId = c.item.tvgId.ifEmpty { donor?.tvgId ?: "" }, epgSid = sids)
                }
            }
            // Les matchs passent en tête de leur rubrique, SANS effacer ce que classify y avait rangé :
            // une affectation écrasait ici toutes les chaînes classées « Matchs & événements »
            // (CANAL+ LIVE, PPV, FFF TV…), qui disparaissaient alors de toute l'app.
            if (events.isNotEmpty()) {
                // distinctBy : les panels listent le meme flux sous plusieurs categories et add()
                // est appele une fois par categorie, donc le meme match arrivait ici deux fois.
                val ev = events.sortedBy { if (it.first == "live") 0 else if (it.first == "next") 1 else 2 }
                    .map { it.second.copy(group = "FR · $EVENTS") }
                    .distinctBy { it.favKey }
                val liste = out.getOrPut(EVENTS) { ArrayList() }
                // et une chaine que classify avait deja rangee ici apparaissait une seconde fois
                // quand les matchs la remettaient en tete : on ne garde que l'entree de tete.
                val cles = ev.map { it.favKey }.toHashSet()
                liste.removeAll { it.favKey in cles }
                liste.addAll(0, ev)
            }
            return out
        }
    }
}
