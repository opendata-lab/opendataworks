import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *
with sync_playwright() as p:
    b = p.chromium.launch()
    ctx, page = login(b, "admin")
    page.goto(BASE + "/settings?tab=users"); page.wait_for_load_state("networkidle"); time.sleep(2)
    shot(page, "30-accounts")
    print(page.locator(".settings-content .el-table__body").first.inner_text().replace("\n\t\n", " | ")[:900])
    page.get_by_test_id("manage-spaces-4").click(); time.sleep(1.5)
    shot(page, "31-carol-space-drawer")
    print("DRAWER:", page.locator(".el-drawer:visible").inner_text()[:500].replace("\n", " | "))
