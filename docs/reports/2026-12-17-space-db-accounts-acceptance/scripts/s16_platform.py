import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *
admin = Api("admin")
def show(t, r): print(t, "->", r[0], str(r[1].get("message"))[:120], str(r[1].get("data"))[:200])
show("compute test", admin.call("POST", "/v1/compute-sources/2/test"))
show("compute sync", admin.call("POST", "/v1/compute-sources/2/sync-metadata"))
show("inspection run", admin.call("POST", "/v1/inspection/run", {"createdBy": "admin"}))
with sync_playwright() as p:
    b = p.chromium.launch()
    ctx, page = login(b, "admin")
    page.goto(BASE + "/metadata-sync"); page.wait_for_load_state("networkidle"); time.sleep(2)
    shot(page, "29-admin-collection-page")
    print(page.locator(".metadata-sync").inner_text()[:700].replace("\n", " | "))
