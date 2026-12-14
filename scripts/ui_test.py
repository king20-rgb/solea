"""Teste Soléa comme un vrai utilisateur de box : uniquement à la télécommande (flèches, OK, retour, menu).
Chaque étape est vérifiée dans le journal de l'app, avec captures, temps, fluidité, mémoire et plantages.
Les captures et le rapport sont publiés au fur et à mesure sur la branche « captures »."""
import os, re, subprocess, sys, time

PKG = "com.ethan.iptv"
os.makedirs("shots", exist_ok=True)
report = []
problems = []
TOKEN, REPO = os.environ.get("GH_TOKEN", ""), os.environ.get("GITHUB_REPOSITORY", "")

def git(*a):
    subprocess.run(["git", "-C", "shots", *a], capture_output=True)

git("init", "-q"); git("checkout", "-q", "-b", "captures")

def publish():
    if not TOKEN:
        return
    open("shots/rapport.txt", "w").write("\n".join(report) + "\n\nPROBLÈMES : " + (" | ".join(problems) or "aucun") + "\n")
    git("add", "-A")
    git("-c", "user.name=Soléa CI", "-c", "user.email=ci@solea.local", "commit", "-qm", f"progression {len(report)}")
    git("push", "-qf", f"https://x-access-token:{TOKEN}@github.com/{REPO}.git", "captures")

def log(msg):
    report.append(msg)
    print(msg, flush=True)

def problem(msg):
    problems.append(msg)
    log("   ⚠ " + msg)

def adb(*a, binary=False, timeout=60):
    try:
        r = subprocess.run(["adb", *a], capture_output=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        return b"" if binary else ""
    return r.stdout if binary else r.stdout.decode("utf-8", "replace")

def alive():
    return adb("shell", "pidof", PKG).strip() != ""

def fail(msg):
    log("   ❌ ARRÊT : " + msg)
    problems.append(msg)
    publish()
    sys.exit(1)

n = [0]
def shot(name, wait=1.5):
    time.sleep(wait)
    n[0] += 1
    open(f"shots/{n[0]:02d}_{name}.png", "wb").write(adb("exec-out", "screencap", "-p", binary=True))
    ok = alive()
    log(f"{n[0]:02d} {name} : {'ok' if ok else 'APP FERMÉE !'}")
    publish()
    if not ok:
        log(adb("logcat", "-d", "-b", "crash")[-3000:])
        fail("l'app s'est fermée")

def key(*codes, pause=0.7):
    for c in codes:
        adb("shell", "input", "keyevent", c)
        time.sleep(pause)

def keys(code, times, pause=0.25):
    for _ in range(times):
        adb("shell", "input", "keyevent", code)
        time.sleep(pause)

def logs():
    return [l for l in adb("logcat", "-d", "-s", "SoleaTest:I").splitlines() if "SoleaTest" in l]

def mark():
    return len(logs())

def wait_log(pattern, since, timeout=30):
    t0 = time.time()
    while time.time() - t0 < timeout:
        for l in logs()[since:]:
            if re.search(pattern, l):
                return l.split("SoleaTest:", 1)[-1].strip(), time.time() - t0
        time.sleep(0.4)
    return None, None

def expect(pattern, since, what, timeout=30, fatal=False):
    line, dt = wait_log(pattern, since, timeout)
    if line is None:
        (fail if fatal else problem)(f"{what} : rien après {timeout} s")
        tail = [l.split("SoleaTest:", 1)[-1].strip() for l in logs()[-6:]]
        log("   ↳ dernières traces : " + " ‖ ".join(tail))
        crash = adb("logcat", "-d", "-b", "crash").strip()
        if crash: log("   ↳ PLANTAGE : " + crash[-1500:])
        return None
    log(f"   ✓ {what} en {dt:.1f} s  ({line})")
    return line

def picture(what):
    """Vérifie que l'image vidéo est vraiment visible : pas écran vert/noir uni (bug de décodeur)."""
    raw = adb("exec-out", "screencap", binary=True)
    w, h = int.from_bytes(raw[0:4], "little"), int.from_bytes(raw[4:8], "little")
    px = raw[len(raw) - w * h * 4:]
    green = dark = 0; colors = set(); total = 0
    for y in range(h // 6, h * 5 // 6, h // 40):
        for x in range(w // 6, w * 5 // 6, w // 60):
            i = (y * w + x) * 4
            r, g, b = px[i], px[i + 1], px[i + 2]
            total += 1
            if g > 90 and r < 50 and b < 50: green += 1
            if r < 20 and g < 20 and b < 20: dark += 1
            colors.add((r // 32, g // 32, b // 32))
    ok = green < total * 0.5 and dark < total * 0.9 and len(colors) >= 8
    msg = f"{what} : image vidéo visible (vert {green * 100 // total} %, noir {dark * 100 // total} %, {len(colors)} teintes)"
    if ok: log("   ✓ " + msg)
    else: problem(msg.replace("image vidéo visible", "IMAGE ABSENTE OU UNIE"))

def ime_shown():
    return "mInputShown=true" in adb("shell", "dumpsys", "input_method")

def hide_ime():
    if ime_shown():
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(0.8)

def write(text):
    adb("shell", "input", "text", text.replace(" ", "%s"))
    time.sleep(0.6)
    hide_ime()

def menu_pick(index):
    """Choisit la ligne n° index dans une liste de dialogue (1er appui = 1re ligne)."""
    keys("KEYCODE_DPAD_DOWN", index + 1, 0.35)
    key("KEYCODE_DPAD_CENTER")

def dialog_ok():
    """Valide un dialogue avec champ : descend aux boutons, va à droite (bouton principal), OK."""
    key("KEYCODE_DPAD_DOWN")
    keys("KEYCODE_DPAD_RIGHT", 3, 0.3)
    key("KEYCODE_DPAD_CENTER")

def go_home():
    """Fait « retour » jusqu'à l'accueil (sans jamais quitter l'appli)."""
    for _ in range(6):
        scr = [l for l in logs() if "screen=" in l or "grid=" in l]
        if scr and "screen=home" in scr[-1]:
            return
        key("KEYCODE_BACK", pause=1.2)

def home_reset():
    """Revient sur la tuile « TV en direct » de l'accueil."""
    keys("KEYCODE_DPAD_UP", 2); keys("KEYCODE_DPAD_LEFT", 3)

# ---------- préparation : écran TV 1080p, densité TV ----------
adb("shell", "wm", "size", "1920x1080")
adb("shell", "wm", "density", "320")
log("   écran : " + adb("shell", "wm", "size").strip().replace("\n", " · ") + " · " + adb("shell", "wm", "density").strip().replace("\n", " · "))
print(adb("install", "-r", "Solea.apk", timeout=180))
adb("logcat", "-c")
adb("shell", "am", "start", "-W", "-n", f"{PKG}/.MainActivity")
expect(r"screen=login", 0, "écran de connexion affiché", 20, fatal=True)
shot("connexion", 1)

# ---------- connexion (Xtream, faux serveur au catalogue géant) ----------
# navigation dans le formulaire à la télécommande (capture), puis connexion par configuration automatique
keys("KEYCODE_DPAD_DOWN", 4, 0.5)
shot("connexion_focus_bouton", 0.5)
adb("shell", "am", "force-stop", PKG)
m = mark()
adb("shell", "am", "start", "-n", f"{PKG}/.MainActivity", "--es", "solea_url", "http://10.0.2.2:8000",
    "--es", "solea_user", "test", "--es", "solea_pass", "test", "--es", "solea_name", "Test Solea")
shot("chargement", 0.3)
expect(r"screen=home", m, "connexion + accueil", 60, fatal=True)
expect(r"adult=false", 0, "aucune catégorie adulte affichée", 5)
expect(r"rubrics=Généralistes:3,Info:2,Sport:2,Matchs & événements:1,Cinéma & séries:2,Enfants:2$", 0,
       "classement : doublons fusionnés, séparateurs retirés, seuls les matchs en cours gardés", 5)
shot("accueil", 1.5)

# ---------- TV en direct ----------
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"list mode=0 .* n=[1-9]", m, "liste des chaînes chargée", 30, fatal=True)
expect(r"first=Azur 1$", m, "noms nettoyés (« FR| AZUR 1 ᴴᴰ » → « Azur 1 »)", 5)
shot("direct_liste", 2)
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"play kind=0", m, "aperçu lancé", 10)
expect(r"ready", m, "vidéo de l'aperçu prête", 25)
shot("direct_apercu", 2)
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"screen=player", m, "plein écran", 10)
shot("lecteur_direct", 2)
m = mark(); key("KEYCODE_DPAD_DOWN")
expect(r"play kind=0", m, "zapping chaîne suivante", 10)
expect(r"ready", m, "chaîne suivante prête", 25)
shot("lecteur_zapping", 2)
picture("chaîne en plein écran")
m = mark(); key("KEYCODE_MENU")
expect(r"side=open", m, "panneau d'options de lecture", 5)
shot("options_lecture", 1)
key("KEYCODE_BACK")
m = mark(); key("KEYCODE_BACK")
expect(r"screen=browse", m, "retour à la liste", 10)
shot("retour_liste", 1)

# défilement rapide dans 300 catégories puis dans une liste de 100 chaînes : mesure de fluidité
adb("shell", "dumpsys", "gfxinfo", PKG, "reset")
key("KEYCODE_DPAD_LEFT")
keys("KEYCODE_DPAD_DOWN", 40, 0.12)
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"list mode=0 .* n=[1-9]", m, "ouverture d'une catégorie de 100 chaînes", 30)
shot("categorie_lointaine", 1)
key("KEYCODE_DPAD_RIGHT")
keys("KEYCODE_DPAD_DOWN", 40, 0.12)
shot("defilement_chaines", 1)
gfx = adb("shell", "dumpsys", "gfxinfo", PKG)
for pat in [r"Total frames rendered: \d+", r"Janky frames: [^\n]+", r"50th percentile: \S+", r"90th percentile: \S+"]:
    mm = re.search(pat, gfx)
    if mm:
        log("   🎞 " + mm.group(0))

# ◀ depuis le bas de la liste : doit revenir sur la catégorie en cours
m = mark(); key("KEYCODE_DPAD_LEFT")
expect(r"catFocus=.*Pays", m, "◀ ramène à la catégorie en cours", 5)
shot("retour_categories", 0.5)
m = mark(); key("KEYCODE_BACK")
expect(r"screen=home", m, "retour accueil", 10)

# ---------- films ----------
home_reset(); key("KEYCODE_DPAD_RIGHT")
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"list mode=1 cat=FR · Nouveautés n=[1-9] first=Mistral \(2024\)$", m, "films : pays « FR » reconnu, préfixe « FR - » retiré", 30)
shot("films_grille", 2)
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"screen=detail", m, "fiche du film", 10)
shot("fiche_film", 3)
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"ready", m, "film prêt à la lecture", 30)
shot("lecture_film", 6)
picture("film")
key("KEYCODE_DPAD_RIGHT"); shot("film_avance_10s", 1)
m = mark(); key("KEYCODE_BACK")
expect(r"screen=detail", m, "retour fiche", 10)
shot("fiche_film_reprendre", 2)
key("KEYCODE_BACK")
m = mark(); key("KEYCODE_BACK")
expect(r"screen=home", m, "retour accueil", 10)
shot("accueil_apres_film", 2)

# ---------- séries ----------
home_reset(); keys("KEYCODE_DPAD_RIGHT", 2)
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"list mode=2 .* n=[1-9]", m, "grille des séries", 30)
shot("series_grille", 2)
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"seasons n=[1-9]", m, "saisons et épisodes de la série", 20)
shot("fiche_serie", 2)
key("KEYCODE_DPAD_DOWN"); key("KEYCODE_DPAD_RIGHT"); key("KEYCODE_DPAD_CENTER")
shot("serie_saison2", 1.5)
key("KEYCODE_DPAD_DOWN"); keys("KEYCODE_DPAD_RIGHT", 2)
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"play kind=1 .*S2 E3", m, "épisode S2 E3 lancé", 10)
expect(r"ready", m, "épisode prêt", 30)
shot("lecture_episode", 4)
picture("épisode de série")
key("KEYCODE_BACK"); key("KEYCODE_BACK")
m = mark(); key("KEYCODE_BACK")
expect(r"screen=home", m, "retour accueil", 10)

# ---------- recherche dans tout le catalogue (155 000 titres) ----------
key("KEYCODE_SEARCH"); shot("recherche_dialogue", 1)
write("Mistral")
m = mark(); dialog_ok()
expect(r"search .*n=[1-9]", m, "recherche dans tout le catalogue", 120)
shot("recherche_resultats", 2)
m = mark(); key("KEYCODE_BACK")
expect(r"screen=home", m, "retour accueil", 10)

# ---------- mon compte (raccourci de l'accueil) ----------
home_reset(); key("KEYCODE_DPAD_DOWN"); keys("KEYCODE_DPAD_RIGHT", 4)
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"grid=Mon compte", m, "écran Mon compte", 10)
shot("mon_compte", 1.5)
m = mark(); key("KEYCODE_BACK")
expect(r"screen=home", m, "retour accueil", 10)

# ---------- guide TV en grille ----------
home_reset(); key("KEYCODE_DPAD_DOWN"); keys("KEYCODE_DPAD_LEFT", 3)
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"epg rows=[1-9]", m, "guide TV en grille", 20)
shot("guide_tv_grille", 4)
key("KEYCODE_DPAD_DOWN"); key("KEYCODE_DPAD_RIGHT")
shot("guide_tv_navigation", 1)
keys("KEYCODE_DPAD_LEFT", 6)                                       # programme passé (⟲ replay)
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"replay ", m, "replay d'un programme passé", 8)
expect(r"ready", m, "replay prêt à la lecture", 30)
shot("replay", 4)
m = mark(); key("KEYCODE_BACK")
expect(r"screen=epg", m, "retour au guide", 10)
m = mark(); key("KEYCODE_BACK")
expect(r"screen=home", m, "retour accueil", 10)

# ---------- continuer à regarder ----------
home_reset(); key("KEYCODE_DPAD_RIGHT")
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"list mode=1 cat=▶ Continuer n=[1-9]", m, "« Continuer à regarder » (film commencé)", 20)
shot("continuer_a_regarder", 2)
m = mark(); key("KEYCODE_BACK")
expect(r"screen=home", m, "retour accueil", 10)

# ---------- réglages en cartes ----------
m = mark(); key("KEYCODE_MENU")
expect(r"grid=Réglages", m, "écran Réglages", 10)
shot("reglages", 1.5)
key("KEYCODE_DPAD_DOWN"); keys("KEYCODE_DPAD_RIGHT", 2)          # 6e carte : contrôle parental
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"pinDialog", m, "code parental demandé", 5)
shot("code_parental", 1.5)
m = mark()
for k in ("KEYCODE_1", "KEYCODE_2", "KEYCODE_3", "KEYCODE_4"):
    key(k, pause=0.4)
expect(r"pinOk", m, "code parental accepté (pavé numérique)", 5)
expect(r"grid=Contrôle parental", m, "écran Contrôle parental", 10)
shot("controle_parental", 1.5)
m = mark(); key("KEYCODE_BACK")
expect(r"grid=Réglages", m, "retour aux réglages", 10)
keys("KEYCODE_DPAD_RIGHT", 2)                                     # 3e carte : pays affichés
key("KEYCODE_DPAD_CENTER")
shot("pays_affiches", 1.5)
key("KEYCODE_BACK")
keys("KEYCODE_DPAD_LEFT", 2)                                      # 1re carte : mes playlists
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"grid=Mes playlists", m, "écran Mes playlists", 10)
shot("mes_playlists", 1.5)
key("KEYCODE_DPAD_RIGHT")
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"screen=login", m, "écran d'ajout de playlist", 10)
shot("ajout_playlist", 1.5)
key("KEYCODE_BACK")

# ---------- mises à jour depuis l'app ----------
go_home(); home_reset()
m = mark(); key("KEYCODE_MENU")
expect(r"grid=Réglages", m, "écran Réglages", 10)
keys("KEYCODE_DPAD_DOWN", 4); keys("KEYCODE_DPAD_RIGHT", 2)       # 15e carte : mises à jour
shot("reglages_bas", 1)
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"update latest=\d+ mine=\d+|updateFailed", m, "vérification des mises à jour (GitHub)", 20)
shot("mise_a_jour", 2)
key("KEYCODE_BACK")

# ---------- souris : « Soléa » ramène à l'accueil ----------
go_home()
m = mark(); key("KEYCODE_MENU")
expect(r"grid=Réglages", m, "réglages ouverts", 10)
m = mark(); adb("shell", "input", "tap", "300", "90")
expect(r"screen=home", m, "clic sur « Soléa » : retour accueil", 8)

# ---------- vérifier ma playlist ----------
go_home(); home_reset()
m = mark(); key("KEYCODE_MENU")
expect(r"grid=Réglages", m, "réglages ouverts", 10)
keys("KEYCODE_DPAD_DOWN", 4); key("KEYCODE_DPAD_RIGHT")         # carte « Vérifier ma playlist »
m = mark(); key("KEYCODE_DPAD_CENTER")
expect(r"grid=Vérifier ma playlist", m, "écran de vérification de la playlist", 10)
time.sleep(25)
shot("verifier_playlist", 2)
go_home()

# ---------- raccourcis clavier (ordinateur) ----------
go_home()
m = mark(); key("KEYCODE_S")
expect(r"grid=Réglages", m, "touche S : réglages", 8)
m = mark(); key("KEYCODE_ESCAPE")
expect(r"screen=home", m, "touche Échap : retour", 8)
m = mark(); key("KEYCODE_G")
expect(r"epg rows=[1-9]", m, "touche G : guide TV", 15)
m = mark(); key("KEYCODE_ESCAPE")
expect(r"screen=home", m, "touche Échap : retour", 8)

# ---------- bilan ----------
mem = adb("shell", "dumpsys", "meminfo", PKG)
mm = re.search(r"TOTAL PSS:\s+(\d+)", mem) or re.search(r"TOTAL\s+(\d+)", mem)
if mm:
    log(f"   💾 mémoire utilisée : {int(mm.group(1)) // 1024} Mo")
crash = adb("logcat", "-d", "-b", "crash")
log("   💥 plantages : " + ("AUCUN" if not crash.strip() else "\n" + crash[-4000:]))
errs = [l for l in logs() if "playerError" in l or "loginFailed" in l]
if errs:
    problem("erreurs de lecture/connexion : " + " ; ".join(e.split("SoleaTest:", 1)[-1] for e in errs[-5:]))
log("BILAN : " + ("✅ tout est passé" if not problems else f"⚠ {len(problems)} problème(s)"))
publish()
