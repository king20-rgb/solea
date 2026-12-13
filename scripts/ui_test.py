"""Parcourt tous les écrans de Soléa dans un émulateur Android : captures, vitesse, fluidité, mémoire, plantages."""
import os, re, subprocess, time

PKG = "com.ethan.iptv"
os.makedirs("shots", exist_ok=True)
report = []

def log(msg):
    report.append(msg)
    print(msg, flush=True)

def adb(*a, binary=False, timeout=60):
    try:
        r = subprocess.run(["adb", *a], capture_output=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        return b"" if binary else ""
    return r.stdout if binary else r.stdout.decode("utf-8", "replace")

def alive():
    return adb("shell", "pidof", PKG).strip() != ""

n = [0]
def shot(name, wait=2.0):
    time.sleep(wait)
    n[0] += 1
    open(f"shots/{n[0]:02d}_{name}.png", "wb").write(adb("exec-out", "screencap", "-p", binary=True))
    log(f"{n[0]:02d} {name} : {'ok' if alive() else 'APP FERMÉE !'}")

def key(*codes, pause=0.7):
    for c in codes:
        adb("shell", "input", "keyevent", c)
        time.sleep(pause)

def dump():
    adb("shell", "rm", "-f", "/data/local/tmp/ui.xml")
    adb("shell", "uiautomator", "dump", "/data/local/tmp/ui.xml", timeout=30)
    return adb("shell", "cat", "/data/local/tmp/ui.xml")

def nodes(x=None):
    x = x if x is not None else dump()
    out = []
    for m in re.finditer(r"<node [^>]*>", x):
        tag = m.group(0)
        t = re.search(r' text="([^"]*)"', tag)
        h = re.search(r' hint="([^"]*)"', tag)
        d = re.search(r' content-desc="([^"]*)"', tag)
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
        if b:
            out.append(((t.group(1) if t else ""), (d.group(1) if d else ""), (h.group(1) if h else ""),
                        tuple(map(int, b.groups()))))
    return out

def center(b):
    return str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2)

def find(text, contains=False, desc=False):
    for t, d, h, b in nodes():
        v = d if desc else t
        if (text in v) if contains else (v == text):
            return b
    return None

def tap(text, contains=False, desc=False, tries=6):
    for _ in range(tries):
        b = find(text, contains, desc)
        if b:
            adb("shell", "input", "tap", *center(b))
            time.sleep(1)
            return True
        time.sleep(1.5)
    log(f"   ⚠ introuvable : « {text} »")
    return False

def wait_for(text, contains=True, timeout=60):
    t0 = time.time()
    while time.time() - t0 < timeout:
        if find(text, contains):
            return time.time() - t0
        time.sleep(0.5)
    return None

def tap_field_after(label):
    lst = nodes()
    for i, (t, d, h, b) in enumerate(lst):
        if t == label:
            for t2, d2, h2, b2 in lst[i + 1:]:
                if b2[1] >= b[3] - 2 and (b2[2] - b2[0]) > 200:
                    adb("shell", "input", "tap", *center(b2))
                    time.sleep(0.8)
                    return True
    log(f"   ⚠ champ introuvable après « {label} »")
    return False

def ime_shown():
    return "mInputShown=true" in adb("shell", "dumpsys", "input_method")

def hide_ime():
    if ime_shown():
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(0.8)

def write(text, hide=True):
    adb("shell", "input", "text", text.replace(" ", "%s"))
    time.sleep(0.5)
    if hide:
        hide_ime()

# ---------- préparation : écran 1080p comme un Fire TV, sans clavier virtuel ----------
adb("shell", "wm", "size", "1920x1080")
adb("shell", "wm", "density", "320")
for ime in adb("shell", "ime", "list", "-s").split():
    adb("shell", "ime", "disable", ime)
print(adb("install", "-r", "Solea.apk", timeout=180))
adb("logcat", "-c")
t0 = time.time()
adb("shell", "am", "start", "-W", "-n", f"{PKG}/.MainActivity")
shot("connexion", 3)
log(f"   démarrage de l'app : {time.time() - t0:.1f} s")
probe = dump()
log(f"   éléments lisibles à l'écran : {len(nodes(probe))}")
if len(nodes(probe)) < 3:
    print(probe[:2000])

# ---------- connexion Xtream au faux serveur (catalogue géant) ----------
tap_field_after("Nom de la playlist"); write("Test Solea")
tap_field_after("Nom d'utilisateur"); write("test")
tap_field_after("Mot de passe"); write("test")
tap_field_after("URL du serveur"); write("http://10.0.2.2:8000")
shot("connexion_remplie", 1)
t0 = time.time()
tap("Se connecter")
shot("chargement", 0.3)
d = wait_for("TV en direct", timeout=60)
log(f"   ⏱ connexion + catégories : {d + 1.3:.1f} s" if d is not None else "   ⚠ accueil jamais affiché")
shot("accueil", 1)

# ---------- TV en direct ----------
t0 = time.time()
tap("TV en direct")
d = wait_for("Azur 1", timeout=30)
log(f"   ⏱ ouverture TV en direct : {time.time() - t0:.1f} s" if d is not None else "   ⚠ chaînes jamais affichées")
shot("direct_liste", 2)
key("KEYCODE_DPAD_CENTER")
shot("direct_apercu", 6)
key("KEYCODE_DPAD_CENTER")
shot("lecteur_direct", 4)
key("KEYCODE_DPAD_DOWN")
shot("lecteur_zapping", 4)
key("KEYCODE_MENU")
shot("options_lecture", 2)
key("KEYCODE_BACK")
key("KEYCODE_BACK")
shot("retour_liste", 2)
# défilement rapide de la liste des catégories (300 catégories) pour mesurer la fluidité
adb("shell", "dumpsys", "gfxinfo", PKG, "reset")
key("KEYCODE_DPAD_LEFT")
for _ in range(40):
    adb("shell", "input", "keyevent", "KEYCODE_DPAD_DOWN")
t0 = time.time()
key("KEYCODE_DPAD_CENTER")
d = wait_for("Chaîne", timeout=30)
log(f"   ⏱ ouverture d'une catégorie (100 chaînes) : {time.time() - t0:.1f} s" if d is not None else "   ⚠ catégorie vide")
shot("categorie_lointaine", 1)
key("KEYCODE_DPAD_RIGHT")
for _ in range(30):
    adb("shell", "input", "keyevent", "KEYCODE_DPAD_DOWN")
shot("defilement_chaines", 1)
gfx = adb("shell", "dumpsys", "gfxinfo", PKG)
for pat in [r"Total frames rendered: \d+", r"Janky frames: [^\n]+", r"50th percentile: \S+", r"90th percentile: \S+"]:
    m = re.search(pat, gfx)
    if m:
        log("   🎞 " + m.group(0))
tap("Adultes", contains=True)
shot("categorie_adultes_verrouillee", 2)
key("KEYCODE_BACK")
key("KEYCODE_BACK")
shot("retour_accueil", 2)

# ---------- films ----------
t0 = time.time()
tap("Films")
d = wait_for("Mistral", timeout=30)
log(f"   ⏱ ouverture Films : {time.time() - t0:.1f} s" if d is not None else "   ⚠ films jamais affichés")
shot("films_grille", 2)
key("KEYCODE_DPAD_CENTER")
shot("fiche_film", 4)
tap("Lecture", contains=True)
shot("lecture_film", 10)
key("KEYCODE_DPAD_RIGHT")
shot("film_avance_10s", 1)
key("KEYCODE_BACK")
shot("fiche_film_reprendre", 3)
key("KEYCODE_BACK")
key("KEYCODE_BACK")
shot("accueil_reprendre", 3)

# ---------- séries ----------
tap("Séries")
wait_for("Port", timeout=30)
shot("series_grille", 2)
key("KEYCODE_DPAD_CENTER")
shot("fiche_serie", 5)
tap("Saison 2")
shot("serie_saison2", 3)
tap("Épisode 3", contains=True)
shot("lecture_episode", 8)
key("KEYCODE_BACK")
key("KEYCODE_BACK")
key("KEYCODE_BACK")

# ---------- recherche dans tout le catalogue (155 000 titres) ----------
tap("Rechercher", desc=True)
shot("recherche_dialogue", 1)
write("Mistral")
t0 = time.time()
tap("RECHERCHER", tries=2) or tap("Rechercher", tries=2)
d = wait_for("🔍", timeout=120)
log(f"   ⏱ recherche dans tout le catalogue : {time.time() - t0:.1f} s" if d is not None else "   ⚠ recherche sans résultat")
shot("recherche_resultats", 2)
key("KEYCODE_BACK")

# ---------- compte, réglages, contrôle parental, playlists ----------
tap("Mon compte")
shot("mon_compte", 2)
key("KEYCODE_BACK")
key("KEYCODE_MENU")
shot("reglages", 2)
tap("Contrôle parental")
shot("code_parental", 2)
write("1234")
tap("OK")
shot("categories_verrouillees", 2)
key("KEYCODE_BACK")
key("KEYCODE_MENU")
tap("Mes playlists")
shot("mes_playlists", 2)
tap("Ajouter une playlist", contains=True)
shot("ajout_playlist", 3)
key("KEYCODE_BACK")

# ---------- bilan ----------
mem = adb("shell", "dumpsys", "meminfo", PKG)
m = re.search(r"TOTAL PSS:\s+(\d+)", mem) or re.search(r"TOTAL\s+(\d+)", mem)
if m:
    log(f"   💾 mémoire utilisée : {int(m.group(1)) // 1024} Mo")
crash = adb("logcat", "-d", "-b", "crash")
log("   💥 plantages : " + ("AUCUN" if not crash.strip() else "\n" + crash[-4000:]))
errs = [l for l in adb("logcat", "-d", "*:E").splitlines() if "AndroidRuntime" in l or "com.ethan.iptv" in l]
open("shots/rapport.txt", "w").write("\n".join(report) + "\n\n=== ERREURS ===\n" + "\n".join(errs[-200:]))
print("=== RAPPORT ===\n" + "\n".join(report))
