import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *
ROLE = {"DEVELOPER": "开发", "VIEWER": "只读"}
with sync_playwright() as p:
    b = p.chromium.launch()
    ctx, page = login(b, "alice")
    seen = capture(page, r"/members")
    page.goto(BASE + "/settings?tab=members"); page.wait_for_load_state("networkidle"); time.sleep(1.5)
    selects = page.locator(".settings-content .el-select")
    for user, role in [("bob", "DEVELOPER"), ("carol", "VIEWER")]:
        selects.nth(1).click(); time.sleep(0.5)
        page.locator(".el-select-dropdown__item:visible", has_text=user).first.click(); time.sleep(0.3)
        selects.nth(2).click(); time.sleep(0.5)
        page.locator(".el-select-dropdown__item:visible", has_text=ROLE[role]).first.click(); time.sleep(0.3)
        page.get_by_role("button", name="添加").click(); time.sleep(2)
        print(user, seen[-1] if seen else None)
    # try to give 所有用户 developer: should not be possible
    selects.nth(1).click(); time.sleep(0.5)
    page.locator(".el-select-dropdown__item:visible", has_text="所有用户").first.click(); time.sleep(0.5)
    print("ALL role select disabled:", page.locator(".settings-content").inner_text()[:200].replace("\n", " "))
    page.keyboard.press("Escape")
    page.goto(BASE + "/settings?tab=members"); page.wait_for_load_state("networkidle"); time.sleep(1.5)
    shot(page, "14-members-after")
    print(page.locator(".settings-content").inner_text()[:700].replace("\n\t\n", " | "))
