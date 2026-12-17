import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *

ORDER = {"管理员": 0, "开发": 1, "只读": 2}
def fill_slots(d, slots):
    for label, (u, pw) in slots.items():
        i = ORDER[label]
        d.get_by_placeholder("用户名", exact=True).nth(i).fill(u)
        d.locator("input[placeholder='密码'], input[placeholder='留空沿用原密码']").nth(i).fill(pw)

def open_dialog(page):
    page.goto(BASE + "/settings?tab=datasource"); page.wait_for_load_state("networkidle"); time.sleep(1.5)
    page.get_by_role("button", name=re.compile("新增数据源")).click(); time.sleep(1)
    d = page.locator(".el-dialog:visible")
    d.locator(".el-form-item", has_text="数据源名称").locator("input").fill("sales_doris")
    d.locator(".el-form-item", has_text="计算源").locator(".el-select").click(); time.sleep(0.5)
    page.locator(".el-select-dropdown__item:visible", has_text="主 Doris").first.click(); time.sleep(0.3)
    return d

def messages(page):
    time.sleep(4)
    return [m for m in page.locator(".el-message, .el-notification, .el-alert").all_inner_texts() if m.strip()]

if __name__ == "__main__":
  with sync_playwright() as p:
      b = p.chromium.launch()
      ctx, page = login(b, "alice")
      d = open_dialog(page)
      fill_slots(d, {"管理员": ("odw_acc_sp_sales_admin", "SalesAdm_2026"), "开发": ("odw_acc_sp_sales_rw", "SalesRw_2026"), "只读": ("odw_acc_sp_sales_ro", "WRONG_pw")})
      d.get_by_role("button", name="验证并保存").click()
      print("WRONG PASSWORD ->", messages(page)); shot(page, "09-wrong-password")
      page.keyboard.press("Escape"); time.sleep(0.5)
      d = open_dialog(page)
      fill_slots(d, {"管理员": ("odw_acc_sp_sales_admin", "SalesAdm_2026"), "开发": ("odw_acc_sp_sales_rw", "SalesRw_2026"), "只读": ("odw_acc_sp_sales_ro", "SalesRo_2026")})
      d.get_by_role("button", name="验证并保存").click()
      print("CORRECT ->", messages(page)); time.sleep(1)
      page.goto(BASE + "/settings?tab=datasource"); page.wait_for_load_state("networkidle"); time.sleep(1.5)
      shot(page, "10-sales-doris-saved")
      print(page.locator(".settings-content").inner_text()[:700])
