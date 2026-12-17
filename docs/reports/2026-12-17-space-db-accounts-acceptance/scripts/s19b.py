import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *
with sync_playwright() as p:
    b = p.chromium.launch()
    ctx, page = login(b, "admin")
    page.goto(BASE + "/settings?tab=datasource"); page.wait_for_load_state("networkidle"); time.sleep(1.5)
    page.locator("[data-testid=settings-space-select]").click(); time.sleep(0.5)
    page.locator(".el-select-dropdown__item:visible", has_text="默认空间").first.click(); time.sleep(1.5)
    page.locator(".el-table__row", has_text="主 Doris").get_by_role("button", name="编辑").click(); time.sleep(1.5)
    d = page.locator(".el-dialog:visible")
    print([i.get_attribute("placeholder") for i in d.locator("input").all()])
    shot(page, "43-edit-imported")
