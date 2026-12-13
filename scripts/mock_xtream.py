"""Faux serveur Xtream Codes pour tester Soléa de bout en bout (données et vidéos de démo)."""
import json, os, subprocess, sys, time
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

LIVE_CATS = ["Généralistes", "Info", "Sport", "Cinéma", "Jeunesse", "Adultes +18"]
CHANNELS = ["Azur 1", "Horizon", "Canal Sud", "Info 24", "Le Fil", "Stade+", "Arena Sport",
            "Ciné Club", "Ciné Polar", "Kidzou", "Toon Park", "Nuit Rose"]
CH_CAT = [1, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6]
VOD_CATS = ["Nouveautés", "Action", "Comédie", "Drame"]
MOVIES = ["Mistral", "Le Dernier Port", "Sous le Soleil Noir", "La Corniche", "Vent du Large",
          "Calanque 13", "Nuit Bleue", "Les Pêcheurs", "Opération Sirocco", "Belle Mer"]
SER_CATS = ["Policier", "Comédie"]
SERIES = ["Port d'attache", "Brigade Sud", "La Plaine", "Massilia Club"]

def api(q):
    a = q.get("action", [""])[0]
    if q.get("username", [""])[0] != "test" or q.get("password", [""])[0] != "test":
        return {"user_info": {"auth": 0}}
    if a == "":
        return {"user_info": {"auth": 1, "status": "Active", "exp_date": str(int(time.time()) + 200 * 86400),
                              "max_connections": "2", "allowed_output_formats": ["m3u8", "ts"]},
                "server_info": {"url": "10.0.2.2", "port": "8000"}}
    if a == "get_live_categories":
        return [{"category_id": str(i + 1), "category_name": n} for i, n in enumerate(LIVE_CATS)]
    if a == "get_live_streams":
        return [{"num": i + 1, "name": n, "stream_id": 100 + i, "stream_icon": "", "epg_channel_id": f"c{i}",
                 "category_id": str(CH_CAT[i])} for i, n in enumerate(CHANNELS)]
    if a == "get_vod_categories":
        return [{"category_id": str(i + 1), "category_name": n} for i, n in enumerate(VOD_CATS)]
    if a == "get_vod_streams":
        return [{"name": n, "stream_id": 200 + i, "stream_icon": "", "category_id": str(i % 4 + 1),
                 "container_extension": "mp4", "rating": str(6 + i % 4) + ".5", "year": str(2018 + i % 7)}
                for i, n in enumerate(MOVIES)]
    if a == "get_vod_info":
        return {"info": {"plot": "Film de démonstration : une histoire de mer et de secrets à Marseille.",
                         "duration": "01:52:00", "genre": "Drame, Aventure"}}
    if a == "get_series_categories":
        return [{"category_id": str(i + 1), "category_name": n} for i, n in enumerate(SER_CATS)]
    if a == "get_series":
        return [{"name": n, "series_id": 300 + i, "cover": "", "category_id": str(i % 2 + 1),
                 "rating": "8.1", "releaseDate": "2021-05-01"} for i, n in enumerate(SERIES)]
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
            return self.send(json.dumps(api(parse_qs(u.query))).encode(), "application/json")
        if p.endswith("xmltv.php"):
            return self.send(xmltv(), "application/xml")
        name = p.rsplit("/", 1)[-1]
        if name.startswith("seg") and name.endswith(".ts"):
            return self.file(f"{ROOT}/hls/{name}", "video/mp2t")
        if p.startswith("/live/") and name.endswith(".m3u8"):
            return self.file(f"{ROOT}/hls/live.m3u8", "application/vnd.apple.mpegurl")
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
