import json, re, sys, unicodedata, collections
sys.path.insert(0, __import__('os').path.dirname(__file__))
from rubrics_def import *

PREFIX = re.compile(r"^\s*[\[(]?([A-Za-z0-9+&][A-Za-z0-9+&-]{0,8})[\])]?\s*[:|]\s*")
def norm(s):
    for a, b in SUPER: s = s.replace(a, b)
    s = unicodedata.normalize("NFD", s); s = re.sub(r"\p{M}+" if False else "[̀-ͯ]+", "", s)
    s = s.upper(); s = re.sub(r"[^A-Z0-9+&' ]", " ", s)
    return re.sub(r"\s+", " ", s).strip()
def is_sep(raw): return bool(re.match(r"^\s*([#=*~_\-]{3,}|#)", raw))
def event_state(raw):
    u = raw.upper()
    if "NO EVENT" in u: return "none"
    m = re.match(r"\s*(LIVE|NEXT|UPCOMING|SOON|END|ENDED|REPLAY)\s*\|", u)
    if m: return {"LIVE": "live", "NEXT": "next", "UPCOMING": "next", "SOON": "next"}.get(m.group(1), "none")
    return "plain"
def body(raw):
    parts = [p.strip() for p in raw.split("|")]
    # nom de chaîne : dernier segment ayant un préfixe « XX: »
    for p in reversed(parts):
        if PREFIX.search(p): return PREFIX.sub("", p, count=1)
    return PREFIX.sub("", raw, count=1)
def qrank(n):
    w = set(n.split())
    if "SD" in w: return 6
    if "HEVC" in w or "H265" in w: return 5
    if "RAW" in w or "VIP" in w: return 4
    if "4K" in w or "UHD" in w or "8K" in w: return 3
    if "FHD" in w: return 1
    if "HD" in w: return 0
    return 2
def key(n):
    n = re.sub(r"\([^)]*\)", " ", n)
    for q in Q_WORDS: n = re.sub(r"\b%s\b" % q, " ", n)
    n = re.sub(r"\s+", " ", n).strip()
    for rx, rep in ALIASES: n = re.sub(rx, rep, n)
    n = re.sub(r"\bBEIN SPORTS?\b", "BEIN", n)
    n = re.sub(r"\bEURO SPORT\b", "EUROSPORT", n)
    for q in Q_WORDS: n = re.sub(r"\b%s\b" % q, " ", n)
    return re.sub(r"[ ']", "", n)
def clean(n):
    n = re.sub(r"\([^)]*\)", " ", n)
    for q in Q_WORDS: n = re.sub(r"\b%s\b" % q, " ", n)
    return re.sub(r"^FRI ", "", re.sub(r"\s+", " ", n).strip())
def classify(n, srcnorm):
    for r, rx in RULES:
        if re.search(rx, n): return r, True
    for rx, r in FALLBACK:
        if re.search(rx, srcnorm): return r, False
    return "Autres chaînes", False

def run(cats, live):
    src = {c['category_id']: norm(re.sub(r"^\s*FR\s*\|", "", c['category_name'])) for c in cats
           if re.match(r"^\s*FR\s*\|", c['category_name'])}
    srcs = {i: n for i, n in src.items() if re.search(SOURCES, n)}
    out = collections.defaultdict(dict)
    cands = collections.defaultdict(list)
    dropped = collections.Counter()
    for x in live:
        cid = x['category_id']
        if cid not in srcs: continue
        raw = x['name']
        if is_sep(raw): dropped['séparateur'] += 1; continue
        if re.search(ADULT, norm(raw)) if False else False: continue
        sn = srcs[cid]
        if re.search(EVENT_SOURCES, sn):
            st = event_state(raw)
            if not (st in ("live", "next") or (st == "plain" and re.search(PLAIN_EVENTS, norm(raw)))): dropped['événement vide/terminé/périmé'] += 1; continue
            out[EVENTS][(raw, cid)] = (st, raw); continue
        n0 = norm(body(raw))
        n = clean(n0)
        r, matched = classify(n, sn)
        k = key(n0)
        cands[k].append((qrank(n0), r, matched, raw))
    for k, lst in cands.items():
        lst.sort(key=lambda t: t[0])
        best = lst[0]
        rub = next((t[1] for t in lst if t[2]), best[1])
        out[rub][k] = (best[0], best[3])
        dropped['doublon qualité'] += len(lst) - 1
    return out, dropped

if __name__ == "__main__":
    cats = json.load(open("/tmp/audit/cats.json")); live = json.load(open("/tmp/audit/live.json"))
    out, dropped = run(cats, live)
    print(dict(dropped))
    for r in [EVENTS] + RUBRICS + ["Autres chaînes"]:
        items = out.get(r, {})
        print(f"\n=== {r} ({len(items)})")
        print(" | ".join(v[1][:60] if r == EVENTS else k for k, v in list(items.items())[:400]) if r != EVENTS else " | ".join(v[1][:70] for v in list(items.values())[:40]))
