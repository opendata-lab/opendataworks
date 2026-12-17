import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *
with sync_playwright() as p:
    b = p.chromium.launch()
    ctx, page = login(b, "alice")
    page.goto(BASE + "/settings?tab=datasource"); page.wait_for_load_state("networkidle"); time.sleep(1.5)
    shot(page, "07-alice-admin-center")
    print("SIDEBAR:", page.locator("aside, .el-aside").first.inner_text()[:300])
    print("MENU:", page.locator(".el-header .menu").inner_text())
    page.get_by_role("button", name=re.compile("新增|添加")).first.click(); time.sleep(1)
    shot(page, "08-alice-add-ds-dialog")
    print(page.locator(".el-dialog:visible").inner_text()[:1500])
