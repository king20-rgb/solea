"""Faux serveur Xtream Codes pour tester Soléa de bout en bout (données et vidéos de démo)."""
import json, os, re, subprocess, sys, time
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs

ROOT = os.path.dirname(os.path.abspath(__file__)) + "/../media"

def prepare():
    os.makedirs(ROOT + "/hls", exist_ok=True)
    run = lambda a: subprocess.run(["ffmpeg", "-y", "-loglevel", "error", *a], check=True)
    run(["-f", "lavfi", "-i", "testsrc2=size=1280x720:rate=25", "-f", "lavfi", "-i", "sine=frequency=440",
         "-t", "120", "-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p", "-c:a", "aac",
         "-shortest", "-movflags", "+faststart", ROOT + "/movie.mp4"])
    run(["-f", "lavfi", "-i", "testsrc=size=1280x720:rate=25", "-f", "lavfi", "-i", "sine=frequency=660",
         "-t", "60", "-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest",
         "-f", "hls", "-hls_time", "4", "-hls_list_size", "0", "-hls_segment_filename", ROOT + "/hls/seg%03d.ts",
         ROOT + "/hls/live.m3u8"])

LIVE_CATS = ["FR| GÉNÉRAL HD/4K", "FR| SPORT HD/4K", "FR| CINÉMA HD/4K", "FR| ENFANTS HD/4K", "Adultes +18", "FR| FRANCE VIP RAW", "FR| DISNEY+ PPV"]
CHANNELS = ["FR| AZUR 1 ᴴᴰ", "UK: HORIZON ◉", "Canal Sud", "FR: BFM TV HD", "FR: LCI 4K", "FR: BEIN SPORTS 1 HD",
            "FR: EUROSPORT 1 4K", "FR: CANAL+ CINEMA HD", "FR: CINE+ CLASSIC HD", "FR: GULLI HD", "FR: DISNEY CHANNEL 4K", "Nuit Rose"]
CH_CAT = [1, 1, 1, 1, 1, 2, 2, 3, 3, 4, 4, 5]
# pièges du fournisseur : doublon de qualité, séparateur, matchs en cours / terminés / vides
EXTRA = [(6, "VIP: AZUR 1 ᴿᴬᵂ"), (6, "#### FRANCE VIP RAW ####"), (2, "FR: BEIN SPORTS 1 4K"),
         (7, "Live | Bleus vs Mistral | all | 8K EXCLUSIVE | FR: DISNEY+ PPV 1"),
         (7, "ENDED | Vieux match | all | 8K EXCLUSIVE | FR: DISNEY+ PPV 2"),
         (7, "NO EVENT STREAMING NOW - | 8K EXCLUSIVE | FR: DISNEY+ PPV 3")]
ALLNAMES = CHANNELS + [e[1] for e in EXTRA]
ALLCATS = CH_CAT + [e[0] for e in EXTRA]
VOD_CATS = ["FR - NOUVEAUTÉS ⁴ᴷ", "FR - ACTION", "FR - COMEDIE", "FR - VOSTFR"]
MOVIES = ["FR - Mistral (2024)", "Le Dernier Port", "Sous le Soleil Noir", "La Corniche", "Vent du Large",
          "Calanque 13", "Nuit Bleue", "Les Pêcheurs", "Opération Sirocco", "Belle Mer"]
SER_CATS = ["FRANCE POLICIER", "FRANCE COMEDIE"]
SERIES = ["Port d'attache", "Brigade Sud", "La Plaine", "Massilia Club"]

# ---------- gros catalogue, de la taille d'un vrai fournisseur ----------
N_LIVE_CATS, N_LIVE = 300, 30000
N_VOD_CATS, N_VOD = 300, 100000
N_SER_CATS, N_SER = 150, 25000
ALL_LIVE_CATS = LIVE_CATS + [f"{['FR', 'UK', 'US', 'DE', 'IT'][i % 5]}| PAYS {i} ᴴᴰ" for i in range(N_LIVE_CATS - len(LIVE_CATS))]
ALL_VOD_CATS = VOD_CATS + [f"Films {i}" for i in range(N_VOD_CATS - len(VOD_CATS))]
ALL_SER_CATS = SER_CATS + [f"Séries {i}" for i in range(N_SER_CATS - len(SER_CATS))]
LIVE = [{"num": i + 1, "name": ALLNAMES[i] if i < len(ALLNAMES) else f"Chaîne {i}", "stream_id": 100 + i,
         "stream_icon": "", "epg_channel_id": f"c{i}" if i < len(CHANNELS) else "",
         "category_id": str(ALLCATS[i] if i < len(ALLNAMES) else len(LIVE_CATS) + 1 + i % (N_LIVE_CATS - len(LIVE_CATS))),
         "is_adult": "1" if i < len(CHANNELS) and CH_CAT[i] == 5 else "0",
         "tv_archive": 1 if i < len(CHANNELS) else 0, "tv_archive_duration": 3 if i < len(CHANNELS) else 0} for i in range(N_LIVE)]
VOD = [{"name": MOVIES[i] if i < len(MOVIES) else f"Film {i}", "stream_id": 200000 + i, "stream_icon": "",
        "category_id": str(i % 4 + 1 if i < len(MOVIES) else 5 + i % (N_VOD_CATS - 4)), "container_extension": "mkv" if i % 2 else "mp4",
        "rating": str(5 + i % 5) + ".5", "year": str(2000 + i % 26), "is_adult": "0"} for i in range(N_VOD)]
SER = [{"name": SERIES[i] if i < len(SERIES) else f"Série {i}", "series_id": 300000 + i, "cover": "",
        "category_id": str(i % 2 + 1 if i < len(SERIES) else 3 + i % (N_SER_CATS - 2)), "rating": "8.1",
        "releaseDate": "2021-05-01"} for i in range(N_SER)]

def by_cat(lst, q):
    c = q.get("category_id", [None])[0]
    return lst if c is None else [x for x in lst if x["category_id"] == c]

def short_epg(sid, first=-1):
    import base64
    now = int(time.time()) // 1800 * 1800
    b = lambda t: base64.b64encode(t.encode()).decode()
    titles = ["Le Journal", "Grand match", "Film : Les Calanques", "Météo", "Documentaire", "Top 50"]
    return {"epg_listings": [{"title": b(titles[(sid + k) % 6]), "description": b("Programme de démonstration."),
                              "start_timestamp": str(now + k * 1800), "stop_timestamp": str(now + (k + 1) * 1800)}
                             for k in range(first, 6)]}

def api(q):
    a = q.get("action", [""])[0]
    if q.get("username", [""])[0] != "test" or q.get("password", [""])[0] != "test":
        return {"user_info": {"auth": 0}}
    if a == "":
        return {"user_info": {"auth": 1, "status": "Active", "exp_date": str(int(time.time()) + 200 * 86400),
                              "max_connections": "2", "allowed_output_formats": ["m3u8", "ts"]},
                "server_info": {"url": "10.0.2.2", "port": "8000"}}
    if a == "get_live_categories":
        return [{"category_id": str(i + 1), "category_name": n} for i, n in enumerate(ALL_LIVE_CATS)]
    if a == "get_live_streams":
        return by_cat(LIVE, q)
    if a == "get_short_epg":
        return short_epg(int(q.get("stream_id", ["0"])[0]))
    if a == "get_simple_data_table":
        return short_epg(int(q.get("stream_id", ["0"])[0]), first=-8)
    if a == "get_vod_categories":
        return [{"category_id": str(i + 1), "category_name": n} for i, n in enumerate(ALL_VOD_CATS)]
    if a == "get_vod_streams":
        return by_cat(VOD, q)
    if a == "get_vod_info":
        return {"info": {"plot": "Film de démonstration : une histoire de mer et de secrets à Marseille.",
                         "duration": "01:52:00", "genre": "Drame, Aventure"}}
    if a == "get_series_categories":
        return [{"category_id": str(i + 1), "category_name": n} for i, n in enumerate(ALL_SER_CATS)]
    if a == "get_series":
        return by_cat(SER, q)
    if a == "get_series_info":
        eps = {str(s): [{"id": f"{s}{e:02d}", "episode_num": e, "title": f"Épisode {e}", "season": s,
                         "container_extension": "mp4", "info": {"duration": "00:42:00", "movie_image": ""}}
                        for e in range(1, 7)] for s in (1, 2)}
        return {"info": {"plot": "Série de démonstration tournée entre le Vieux-Port et les calanques.",
                         "genre": "Policier"}, "episodes": eps}
    return []

def xmltv():
    now = int(time.time()) // 1800 * 1800
    f = lambda t: time.strftime("%Y%m%d%H%M%S +0000", time.gmtime(t))
    titles = ["Le Journal", "Grand match", "Film : Les Calanques", "Météo", "Documentaire", "Top 50"]
    out = ['<?xml version="1.0" encoding="UTF-8"?><tv>']
    for i in range(len(CHANNELS)):
        out.append(f'<channel id="c{i}"><display-name>{CHANNELS[i]}</display-name></channel>')
        for k in range(-2, 10):
            s = now + k * 1800
            out.append(f'<programme start="{f(s)}" stop="{f(s + 1800)}" channel="c{i}">'
                       f'<title>{titles[(i + k) % 6]}</title><desc>Programme de démonstration.</desc></programme>')
    out.append("</tv>")
    return "\n".join(out).encode()

class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        sys.stderr.write("%s\n" % (self.path,))

    def send(self, body, ctype, code=200, extra=None):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def file(self, path, ctype):
        data = open(path, "rb").read()
        rng = self.headers.get("Range")
        if rng and rng.startswith("bytes="):
            a, _, b = rng[6:].partition("-")
            a = int(a or 0)
            b = int(b) if b else len(data) - 1
            part = data[a:b + 1]
            return self.send(part, ctype, 206, {"Content-Range": f"bytes {a}-{a + len(part) - 1}/{len(data)}",
                                                "Accept-Ranges": "bytes"})
        self.send(data, ctype, 200, {"Accept-Ranges": "bytes"})

    def do_GET(self):
        u = urlparse(self.path)
        p = u.path
        if p.endswith("player_api.php"):
            return self.send(json.dumps(api(parse_qs(u.query)), ensure_ascii=False).encode(), "application/json; charset=utf-8")
        if p.endswith("xmltv.php"):
            return self.send(xmltv(), "application/xml")
        name = p.rsplit("/", 1)[-1]
        if name.startswith("seg") and name.endswith(".ts"):
            return self.file(f"{ROOT}/hls/{name}", "video/mp2t")
        if p.startswith("/live/") and name.endswith(".m3u8"):
            return self.file(f"{ROOT}/hls/live.m3u8", "application/vnd.apple.mpegurl")
        if p.startswith("/timeshift/"):
            # format Xtream : /timeshift/user/pass/durée_min/AAAA-MM-JJ:HH-MM/id.ts
            if re.fullmatch(r"/timeshift/test/test/\d+/\d{4}-\d\d-\d\d:\d\d-\d\d/\d+\.ts", p):
                return self.file(f"{ROOT}/hls/seg000.ts", "video/mp2t")
            return self.send(b"bad timeshift url", "text/plain", 404)
        if p.startswith("/live/") and name.endswith(".ts"):
            return self.file(f"{ROOT}/hls/seg000.ts", "video/mp2t")
        if p.startswith("/movie/") or p.startswith("/series/"):
            return self.file(f"{ROOT}/movie.mp4", "video/mp4")
        self.send(b"not found", "text/plain", 404)

if __name__ == "__main__":
    if sys.argv[1] == "prepare":
        prepare()
    else:
        ThreadingHTTPServer(("0.0.0.0", 8000), H).serve_forever()
