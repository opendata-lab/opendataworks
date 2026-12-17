import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *
with sync_playwright() as p:
    b = p.chromium.launch()
    ctx, page = login(b, "alice")
    seen = capture(page, r"/datasources|/members")
    # re-save sales_doris so the read-only account is isolated again
    page.goto(BASE + "/settings?tab=datasource"); page.wait_for_load_state("networkidle"); time.sleep(1.5)
    page.locator("tr", has_text="sales_doris").get_by_role("button", name="编辑").click(); time.sleep(1)
    page.locator(".el-dialog:visible").get_by_role("button", name="验证并保存").click()
    for _ in range(30):
        if seen: break
        page.wait_for_timeout(1000)
    print("RESAVE ->", seen[-1][1]["data"] if seen else None)
    page.goto(BASE + "/settings?tab=members"); page.wait_for_load_state("networkidle"); time.sleep(1.5)
    shot(page, "13-members-before")
    print(page.locator(".settings-content").inner_text()[:500])
