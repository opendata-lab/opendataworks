import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *
from s4_add_doris import open_dialog, fill_slots
with sync_playwright() as p:
    b = p.chromium.launch()
    ctx, page = login(b, "alice")
    seen = capture(page, r"/datasources")
    d = open_dialog(page)
    d.locator(".el-form-item", has_text="数据源名称").locator("input").fill("sales_doris_bad")
    fill_slots(d, {"管理员": ("odw_acc_sp_sales_admin", "SalesAdm_2026"), "开发": ("odw_acc_sp_sales_rw", "SalesRw_2026"), "只读": ("odw_acc_sp_sales_ro", "WRONG_pw")})
    d.get_by_role("button", name="验证并保存").click(); page.wait_for_timeout(1000); [page.wait_for_timeout(1000) for _ in range(30) if not seen]; time.sleep(1)
    print("WRONG PASSWORD ->", seen[-1] if seen else None, toasts(page)); shot(page, "09-wrong-password")
