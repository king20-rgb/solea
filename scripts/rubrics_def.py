# Règles de classement des chaînes françaises. Ce fichier génère Rubrics.kt (python3 scripts/gen_rubrics.py)
# et sert aussi à auditer le classement sur le vrai catalogue (scripts/audit_rubrics.py).
EVENTS = "Matchs & événements"
RUBRICS = ["Généralistes", "Info", "Sport", "Cinéma & séries", "Enfants", "Documentaires", "Musique", "Régionales", "International"]
# Ordre = priorité. Chaque règle : (rubrique, regex sur le nom normalisé : majuscules, sans accents, sans symboles)
RULES = [
    ("Régionales", r"^FRANCE 3 (?!SERIES)[A-Z]|^F3 [A-Z]|^BFM (DICI|GRAND LILLE|GRAND LITTORAL|LYON|MARSEILLE|NICE|NORMANDIE|TOULON|PARIS|ALSACE|AZUR)|^TV ?MONACO|^TAHITI|^WEO|^NOVEGASY|^TV BREIZH LOCAL|^MA CHAINE SPORT"),
    ("Enfants", r"BOOMERANG|CANAL J\b|CARTOON|DISNEY (CHANNEL|CHANNELL|JUNIOR|XD)|DISNEY CHANNEL|DREAM ?WORKS|GULLI|J ONE|J-ONE|MANGAS|NICK(ELODEON)?\b|PIWI|TELETOON|TOONAMI|TIJI|BOING|CANAL\+ (KIDS|FAMILY)|MGG TV|GAME ONE|BEIN KDS|SIMPSONS|CARTOONITO|NAT GEO KIDS"),
    ("Info", r"\bBFM ?(TV|BUSINESS|2|PARIS|GRAND REPORTAGES)\b|^BFM$|\bLCI\b|C ?NEWS|FRANCE ?24|FRANCE ?INFO|EURONEWS|I24|^CNN\b|BBC (WORLD|NEWS)|AL JAZEERA|CNBC|NHK|ARIRANG|TV5 ?MONDE INFO|CRTV NEWS|RECORD NEWS|FIGARO TV|TECH ?& ?ECO|CHAINE METEO|RMC TALK INFO|\bLCP\b|PUBLIC SENAT|RMC ALERTE|^BFM\b"),
    ("Matchs & événements", r"CANAL\+ LIVE \d|\bPPV\b|FFF TV \d"),
    ("Sport", r"SPORT|BEIN (MAX|1|2|3)|EURO ?SPORT|CANAL\+ (FOOT|SPORT|360|F1|FORMULA|LIGUE|PREMIER LEAGUE|TOP 14|CAN\b)|CANAL TOP 14|LIGUE (1|PREMIER)|L'? ?EQUIPE|EQUIDA?\b|EQUIDIA|AB MOTEURS?|GOLF|INFOSPORT|FOOT ?24|\bFOOT\b|MULTI ?SPORTS|OL ?TV|\bNBA\b|FIGHTBOX|AUTO ?MOTO|^F1\b|W SPORT|SUPER (FOOTBALL|LA LIGA|PREMIER)|RMC (AFTER FOOT|WOW)|OLPLAY|^ES1\b|TENNIS|RUGBY"),
    ("Documentaires", r"ANIMAUX|DISCOVERY|HISTOIRE|NAT(IONAL|INAL)? ?GEO|PLANE?TE|PLANET PLUS|SCIENCES? ?(ET|&) ?VIE|USHUAIA|CHASSE|CRIME DISTRICT|MUSEUM|^SEASONS?\b|TREK|\bTLC\b|DOCS?\b|DOCUMENTARY|LOVE NATURE|HOMICIDE|RMC (DECOUVERTE|MYSTERE|MECANIC)|ABXPLORE|ORANGE EXPLORE|VICELAND|^ES1 CHANNEL|AUTOMOTO|GEO NATIONAL|L ?EQUIPE NATURE|^DEMAIN|TOUTE L"),
    ("Musique", r"\bMTV\b|^MCM|NRJ HITS|M6 MUSIC|^TRACE|CSTAR HITS|MELODY|MEZZO|DJAZZ|ONE TV|RFM TV|LFM TV|NRJ ?12 HITS|\bHITS\b|CLUBBING|OLYMPIA TV"),
    ("Cinéma & séries", r"CANAL\+ (CINEMA|SERIES|BOX OFFICE|GRAND ECRAN|DOCS)|CANAL PLAY|A LA CARTE|MY CANAL|CINE ?\+|CINE PREMIER|ORANGE (CINE|CINEMA|CINEMAX|SERIES|CLUB|PREMIUM)|\bOCS\b|TCM|^ACTION( MAX)?$|COMEDIE ?\+?$|POLAR ?\+|PARAMOUNT|WARNER TV|SYFY|13 ?EME RUE|SERIE CLUB|TF1 SERIES|FRANCE ?TV SERIES|BEIN CINEMA|ALTICE STUDIO|MY TF1 MAX|TEVA|NOVELAS|COMEDY CENTRAL|^E( ENTERTAINMENT)?$|CINEMA|SERIES|FILMS?\b"),
    ("International", r"^TV5|^RTS ?\d|^ARTE ALLEMAND|EURO CHANNEL|^CRTV|^TRACE (AFRICA|LATINA|CARIBBEAN)|ASTRO CENTER|^RTBF"),
    ("Généralistes", r"^TF1( \+1)?$|^TF1 \(|^FRANCE ?[2-5]( \+1)?$|^M6( \+1)?$|^M6 \(|^C8|^W9|^TMC( \+1)?$|^TFX|^6 ?TER|^ARTE$|^ARTE |^NRJ ?12$|^C ?STAR$|^CHERIE ?25|^RTL ?9|^PARIS PREMIERE|^BET$|^BREIZH|^TV BREIZH|^CANAL\+( 4K)?$|^CANAL\+ ?(HD)?$|^CANAL\+$|^AB ?3|^SECRET STORY|^T18|^NUMERO ?23|^NT1|^HD1|^GULLI$|^RMC STORY$|^LA CHAINE|^AB1$|^LE FIGARO"),
]
# Rubrique de repli selon la catégorie d'origine du fournisseur (nom normalisé de la catégorie)
FALLBACK = [
    (r"GENERAL", "Généralistes"), (r"SPORT|LIGUE ?1|EQUIPE", "Sport"), (r"CINEMA", "Cinéma & séries"),
    (r"ENFANTS", "Enfants"), (r"DOCUMENTAIRE", "Documentaires"), (r"MUSIQUE", "Musique"),
]
# Catégories françaises du fournisseur que l'on reclasse (nom normalisé de la catégorie, sans le préfixe FR)
SOURCES = r"^(GENERAL HD|SPORT HD|CINEMA HD|ENFANTS HD|DOCUMENTAIRE HD|MUSIQUE HD|FRANCE (VIP|HEVC|SPORT)|EURO ?SPORT|PRIME |L ?EQUIPE|LIGUE ?1\+?|CANAL\+ LIVE|.*\bPPV\b)"
EVENT_SOURCES = r"\bPPV\b|CANAL\+ LIVE"
Q_WORDS = ["UHD", "FHD", "HD", "4K", "8K", "SD", "HEVC", "RAW", "VIP", "H265", "50FPS", "60FPS"]

# Noms différents d'une même chaîne : regroupés pour ne garder qu'une entrée
ALIASES = [
    (r"\bNAT(IONAL|INAL)? ?GEO(GRAPHIC)?\b", "NATGEO"), (r"\bSCIENCES? ?(ET|&) ?VIE( TV)?\b", "SCIENCEETVIE"),
    (r"\bCHASSE( ET| &)? ?PECHE\b", "CHASSEPECHE"), (r"^USHUAIA( T| TV)?$", "USHUAIA"), (r"^HISTOIRE( TV)?$", "HISTOIRE"),
    (r"^DISCOVERY( CHANNEL| TV)?$", "DISCOVERY"), (r"^SEASONS?$", "SEASONS"), (r"^COMEDIE ?\+?$", "COMEDIE+"),
    (r"DISNEY CHANNELL", "DISNEY CHANNEL"), (r"^BFM$", "BFM TV"), (r"\bMOTEURS?\b", "MOTEURS"), (r"^L ?EQUIPE$", "L EQUIPE"),
    (r"^TOUTE L ?HISTOIRE$", "TOUTE L HISTOIRE"), (r"^PLANETE\+? ?A ?(&|E)? ?E$", "PLANETE+ A&E"), (r"\bPIWI ?\+?$", "PIWI+"),
]

PLAIN_EVENTS = r"CANAL\+ LIVE|FFF TV"

# Exposants utilisés par le fournisseur pour la qualité : lus comme de vrais mots (sinon « RAW » et « HD » seraient confondus)
SUPER = [("ᴴᴰ", " HD "), ("ᴿᴬᵂ", " RAW "), ("ⱽᴵᴾ", " VIP ")]
