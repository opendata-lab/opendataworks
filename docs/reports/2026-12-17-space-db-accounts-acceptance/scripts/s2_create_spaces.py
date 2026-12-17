import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *

def pick(page, dialog, label, text):
    dialog.locator(".el-form-item", has_text=label).locator(".el-select").click()
    time.sleep(0.5)
    page.locator(".el-select-dropdown__item:visible", has_text=text).first.click()
    time.sleep(0.3)

with sync_playwright() as p:
    b = p.chromium.launch()
    ctx, page = login(b, "admin")
    for name, admin_user, n in [("销售分析", "alice", "04"), ("财务", None, "05")]:
        page.goto(BASE + "/settings?tab=spaces"); page.wait_for_load_state("networkidle"); time.sleep(1)
        page.get_by_role("button", name=re.compile("新建空间")).click(); time.sleep(1)
        d = page.locator(".el-dialog:visible")
        d.locator(".el-form-item", has_text="空间名称").locator("input").fill(name)
        pick(page, d, "调度环境", "acc-dolphin")
        if admin_user:
            pick(page, d, "空间管理员", admin_user)
        page.keyboard.press("Escape") if False else None
        shot(page, n + "-create-" + name)
        d.get_by_role("button", name=re.compile("创建")).click()
        time.sleep(3)
        print(name, page.locator(".el-message").all_inner_texts())
    page.goto(BASE + "/settings?tab=spaces"); page.wait_for_load_state("networkidle"); time.sleep(1)
    shot(page, "06-spaces-list")
    print(page.locator(".settings-content").inner_text()[:600])
