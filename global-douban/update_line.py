import hashlib
import json
from pathlib import Path

repo = Path(__file__).resolve().parent.parent
line_path = repo / "yy.json"
jar_path = repo / "global-douban.jar"
provider_path = Path(__file__).resolve().parent / "provider-sites.json"
data = json.loads(line_path.read_bytes())
provider_sites = json.loads(provider_path.read_bytes())
digest = hashlib.md5(jar_path.read_bytes()).hexdigest()
priority = {site.get("key"): order for order, site in enumerate(data["sites"])}
providers = []
for site in provider_sites:
    if site.get("searchable", 1) == 0:
        continue
    row = {key: site[key] for key in ("key", "name", "api", "ext", "jar", "searchable") if key in site}
    row["priority"] = priority.get(site.get("key"), 999)
    providers.append(row)
global_site = next(site for site in data["sites"] if site.get("key") == "GlobalDouban")
global_site["api"] = "csp_GlobalDouban"
global_site["jar"] = (
    "https://raw.githubusercontent.com/gh438316756/yunying-lines6601345717/selected/"
    f"global-douban.jar;md5;{digest}"
)
global_site["ext"] = {"defaultSpider": data["spider"], "providers": providers}
global_site["timeout"] = 35
line_path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(f"providers={len(providers)} md5={digest} line_bytes={line_path.stat().st_size}")
