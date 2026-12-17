import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from studio import *
with sync_playwright() as p:
    b = p.chromium.launch()
    actx, apage = login(b, "admin")
    seen = capture(apage, r"/members")
    apage.goto(BASE + "/settings?tab=members"); apage.wait_for_load_state("networkidle"); time.sleep(1.5)
    apage.locator("[data-testid=settings-space-select]").click(); time.sleep(0.5)
    apage.locator(".el-select-dropdown__item:visible", has_text="财务").first.click(); time.sleep(1.5)
    apage.locator(".el-table__row", has_text="所有用户").get_by_role("button", name="移除").click(); time.sleep(1)
    shot(apage, "26-remove-confirm")
    print("DIALOG:", apage.locator(".el-message-box:visible, .el-popconfirm:visible, .el-popper:visible").all_inner_texts())
    btns = apage.locator(".el-message-box:visible button, .el-popper:visible button")
    print([t for t in btns.all_inner_texts()])
    for t in ["Yes", "确定", "确认"]:
        m = apage.locator(".el-message-box:visible, .el-popper:visible").get_by_role("button", name=t)
        if m.count(): m.first.click(); break
    time.sleep(2)
    print("RESP:", seen)
    print("carol spaces after:", [s["name"] for s in Api("carol").call("GET", "/v1/spaces")[1]["data"]])
