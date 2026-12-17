import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *
from s4_add_doris import fill_slots

def wait(page, seen, n):
    for _ in range(40):
        if len(seen) > n: break
        page.wait_for_timeout(1000)
    time.sleep(1)

with sync_playwright() as p:
    b = p.chromium.launch()
    # 1) LOAD on read-only -> warning, list tag
    ctx, page = login(b, "alice")
    seen = capture(page, r"/datasources")
    page.goto(BASE + "/settings?tab=datasource"); page.wait_for_load_state("networkidle"); time.sleep(1.5)
    page.locator("tr", has_text="sales_doris").get_by_role("button", name="编辑").click(); time.sleep(1)
    d = page.locator(".el-dialog:visible")
    d.get_by_role("button", name="验证并保存").click(); wait(page, seen, 0)
    print("RO WITH LOAD ->", seen[-1] if seen else None, toasts(page))
    page.goto(BASE + "/settings?tab=datasource"); page.wait_for_load_state("networkidle"); time.sleep(1.5)
    shot(page, "11-ro-not-isolated-tag")
    print("LIST:", page.locator("tr", has_text="sales_doris").inner_text().replace("\n", " "))
    ctx.close()
    # 2) same login in all three slots (admin in 财务)
    ctx, page = login(b, "admin")
    seen = capture(page, r"/datasources")
    page.goto(BASE + "/settings?tab=datasource"); page.wait_for_load_state("networkidle"); time.sleep(1.5)
    page.locator("[data-testid=settings-space-select]").click(); time.sleep(0.5)
    page.locator(".el-select-dropdown__item:visible", has_text="财务").first.click(); time.sleep(1.5)
    page.get_by_role("button", name=re.compile("新增数据源")).click(); time.sleep(1)
    d = page.locator(".el-dialog:visible")
    d.locator(".el-form-item", has_text="数据源名称").locator("input").fill("fin_doris")
    d.locator(".el-form-item", has_text="计算源").locator(".el-select").click(); time.sleep(0.5)
    page.locator(".el-select-dropdown__item:visible", has_text="主 Doris").first.click(); time.sleep(0.3)
    fill_slots(d, {k: ("odw_acc_sp_fin_ro", "FinRo_2026") for k in ("管理员", "开发", "只读")})
    d.get_by_role("button", name="验证并保存").click(); wait(page, seen, 0)
    print("SAME LOGIN ->", seen[-1] if seen else None, toasts(page))
    shot(page, "12-same-login-warning")
