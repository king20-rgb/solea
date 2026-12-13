"""Parcourt tous les écrans de Soléa dans un émulateur Android et prend une capture de chacun."""
import os, re, subprocess, time

PKG = "com.ethan.iptv"
os.makedirs("shots", exist_ok=True)
report = []

def adb(*a, binary=False):
    r = subprocess.run(["adb", *a], capture_output=True)
    return r.stdout if binary else r.stdout.decode("utf-8", "replace")

def alive():
    return adb("shell", "pidof", PKG).strip() != ""

n = [0]
def shot(name, wait=2.0):
    time.sleep(wait)
    n[0] += 1
    f = f"shots/{n[0]:02d}_{name}.png"
    open(f, "wb").write(adb("exec-out", "screencap", "-p", binary=True))
    state = "ok" if alive() else "APP FERMÉE"
    report.append(f"{n[0]:02d} {name} : {state}")
    print(report[-1], flush=True)

def key(*codes):
    for c in codes:
        adb("shell", "input", "keyevent", c)
        time.sleep(0.6)

def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    x = adb("shell", "cat", "/sdcard/ui.xml")
    for m in re.finditer(r'<node [^>]*>', x):
        tag = m.group(0)
        t = re.search(r' text="([^"]*)"', tag)
        d = re.search(r' content-desc="([^"]*)"', tag)
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
        if b:
            yield (t.group(1) if t else ""), (d.group(1) if d else ""), tuple(map(int, b.groups()))

def tap(text, contains=False, desc=False, tries=8):
    for _ in range(tries):
        for t, d, (x1, y1, x2, y2) in nodes():
            v = d if desc else t
            if (text in v) if contains else (v == text):
                adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
                time.sleep(1)
                return True
        time.sleep(2)
    report.append(f"   introuvable : « {text} »")
    print(report[-1], flush=True)
    return False

def type_in(field_hint_or_label, value):
    tap(field_hint_or_label)
    adb("shell", "input", "text", value.replace(" ", "%s"))
    time.sleep(0.5)

# ---------- préparation : écran 1080p comme un Fire TV, sans clavier virtuel ----------
adb("shell", "wm", "size", "1920x1080")
adb("shell", "wm", "density", "320")
for ime in adb("shell", "ime", "list", "-s").split():
    adb("shell", "ime", "disable", ime)
adb("install", "-r", "Solea.apk")
adb("logcat", "-c")
adb("shell", "am", "start", "-n", f"{PKG}/.MainActivity")
shot("connexion", 6)

# ---------- connexion Xtream au faux serveur ----------
nodes_list = list(nodes())
edits = [b for t, d, b in nodes_list]  # pour le journal
tap("Ma TV")                       # champ « nom de la playlist » (indice)
adb("shell", "input", "text", "Test%sSolea")
fields = [(t, b) for t, d, b in nodes()]
# utilisateur, mot de passe, URL : on tape dans les champs vides dans l'ordre
def tap_field_after(label):
    lst = list(nodes())
    for i, (t, d, b) in enumerate(lst):
        if t == label:
            for t2, d2, (x1, y1, x2, y2) in lst[i + 1:]:
                if y1 > b[3] - 2:
                    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
                    time.sleep(0.8)
                    return True
    return False
tap_field_after("Nom d'utilisateur"); adb("shell", "input", "text", "test")
tap_field_after("Mot de passe"); adb("shell", "input", "text", "test")
tap_field_after("URL du serveur"); adb("shell", "input", "text", "http://10.0.2.2:8000")
shot("connexion_remplie", 1)
tap("Se connecter")
shot("chargement", 0.5)
shot("accueil", 8)

# ---------- TV en direct ----------
tap("TV en direct")
shot("direct_liste", 4)
key("KEYCODE_DPAD_CENTER")
shot("direct_apercu", 8)
key("KEYCODE_DPAD_CENTER")
shot("lecteur_direct", 4)
key("KEYCODE_DPAD_DOWN")
shot("lecteur_zapping", 4)
key("KEYCODE_MENU")
shot("options_lecture", 2)
key("KEYCODE_BACK")
key("KEYCODE_BACK")
shot("retour_liste", 2)
tap("Sport", contains=True)
shot("categorie_sport", 2)
tap("Adultes", contains=True)
shot("categorie_verrouillee", 2)
key("KEYCODE_BACK")
key("KEYCODE_BACK")
shot("retour_accueil", 2)

# ---------- films ----------
tap("Films")
shot("films_grille", 5)
key("KEYCODE_DPAD_CENTER")
shot("fiche_film", 5)
tap("Lecture", contains=True)
shot("lecture_film", 12)
key("KEYCODE_DPAD_RIGHT")
shot("film_avance_10s", 1)
key("KEYCODE_BACK")
shot("fiche_film_reprendre", 3)
key("KEYCODE_BACK")
key("KEYCODE_BACK")
shot("accueil_reprendre", 3)

# ---------- séries ----------
tap("Séries")
shot("series_grille", 5)
key("KEYCODE_DPAD_CENTER")
shot("fiche_serie", 6)
tap("Saison 2")
shot("serie_saison2", 3)
key("KEYCODE_BACK")
key("KEYCODE_BACK")

# ---------- recherche, réglages, compte, playlists, contrôle parental ----------
tap("Rechercher")
shot("recherche_dialogue", 2)
adb("shell", "input", "text", "Ci")
tap("RECHERCHER", tries=2) or tap("Rechercher", tries=2)
shot("recherche_resultats", 4)
key("KEYCODE_BACK")
tap("Mon compte")
shot("mon_compte", 2)
key("KEYCODE_BACK")
key("KEYCODE_MENU")
shot("reglages", 2)
tap("Contrôle parental")
shot("code_parental", 2)
adb("shell", "input", "text", "1234")
tap("OK")
shot("categories_verrouillees", 2)
key("KEYCODE_BACK")
key("KEYCODE_MENU")
tap("Mes playlists")
shot("mes_playlists", 2)
tap("Ajouter une playlist", contains=True)
shot("ajout_playlist", 3)
key("KEYCODE_BACK")

crash = adb("logcat", "-d", "-b", "crash")
fatal = adb("logcat", "-d", "*:E")
open("shots/rapport.txt", "w").write("\n".join(report) + "\n\n=== CRASH ===\n" + crash +
                                     "\n=== ERREURS ===\n" + "\n".join(l for l in fatal.splitlines() if PKG in l or "AndroidRuntime" in l)[-20000:])
print("\n".join(report))
print("=== CRASH ===\n" + crash)
