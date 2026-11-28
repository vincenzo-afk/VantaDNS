"""Merge VantaDNS blocklists into one compact, deduplicated domain list for the APK."""
import gzip, re, sys, pathlib
root = pathlib.Path(__file__).resolve().parents[2]
bl = root / "config" / "blocklists"
sources = ["hagezi-pro-plus.txt", "stevenblack-domains.txt", "adguard-dns-filter.txt",
           "mobile-app-ads.txt", "youtube-ad-blocklist.txt", "spotify-ad-blocklist.txt", "custom-blocklist.txt"]
dom = re.compile(r"^[a-z0-9_-]+(\.[a-z0-9_-]+)+$")
def parse(line):
    line = line.strip().lower()
    if not line or line[0] in "#!" or line.startswith("@@") or "$" in line: return None
    if line.startswith(("0.0.0.0 ", "127.0.0.1 ")): line = line.split()[1]
    if line.startswith("||"): line = line[2:].rstrip("^|")
    if line.startswith("*."): line = line[2:]
    line = line.split("#")[0].strip()
    return line if dom.match(line) and line not in ("0.0.0.0", "localhost") else None
domains = set()
for s in sources:
    for l in (bl / s).read_text(encoding="utf-8", errors="ignore").splitlines():
        d = parse(l)
        if d: domains.add(d)
allow = set()
for f in (root / "allowlists").glob("*.txt"):
    for l in f.read_text(encoding="utf-8", errors="ignore").splitlines():
        d = parse(l.replace("@@", ""))
        if d: allow.add(d)
# Suffix matching makes subdomains of an already-blocked parent redundant.
def covered(d):
    p = d.split(".")
    return any(".".join(p[i:]) in domains for i in range(1, len(p) - 1))
final = sorted(d for d in domains if d not in allow and not covered(d))
out = root / "android" / "assets"; out.mkdir(exist_ok=True)
with gzip.open(out / "blocklist.gz", "wt", compresslevel=9) as f: f.write("\n".join(final))
(out / "allowlist.txt").write_text("\n".join(sorted(allow)))
print(len(domains), "->", len(final), "blocked;", len(allow), "allowed")
