import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *
with sync_playwright() as p:
    b = p.chromium.launch()
    ctx, page = login(b, "admin")
    shot(page, "00-admin-home")
    print(page.url)
    page.goto(BASE + "/settings?tab=compute"); page.wait_for_load_state("networkidle"); time.sleep(1)
    shot(page, "01-admin-compute")
    print(page.inner_text("body")[:1500])
