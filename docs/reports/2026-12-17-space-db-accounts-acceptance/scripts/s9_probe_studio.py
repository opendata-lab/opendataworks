import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *
with sync_playwright() as p:
    b = p.chromium.launch()
    ctx, page = login(b, "carol")
    print("LANDING:", page.url)
    page.goto(BASE + "/datastudio"); page.wait_for_load_state("networkidle"); time.sleep(3)
    print("URL:", page.url)
    shot(page, "15-carol-studio")
    print(page.inner_text("body")[:1200])
