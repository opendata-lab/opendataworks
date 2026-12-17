import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *
with sync_playwright() as p:
    b = p.chromium.launch()
    ctx, page = login(b, "admin")
    page.goto(BASE + "/settings?tab=spaces"); page.wait_for_load_state("networkidle"); time.sleep(1)
    shot(page, "02-admin-spaces")
    page.get_by_role("button", name=re.compile("新建空间")).click(); time.sleep(1)
    shot(page, "03-new-space-dialog")
    print(page.locator(".el-dialog").inner_text()[:800])
