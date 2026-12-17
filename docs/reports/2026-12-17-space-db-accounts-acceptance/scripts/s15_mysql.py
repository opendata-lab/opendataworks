import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *
from s4_add_doris import fill_slots
with sync_playwright() as p:
    b = p.chromium.launch()
    ctx, page = login(b, "alice")
    seen = capture(page, r"/datasources")
    page.goto(BASE + "/settings?tab=datasource"); page.wait_for_load_state("networkidle"); time.sleep(1.5)
    page.get_by_role("button", name=re.compile("新增数据源")).click(); time.sleep(1)
    d = page.locator(".el-dialog:visible")
    d.locator(".el-form-item", has_text="类型").locator(".el-select").first.click(); time.sleep(0.5)
    page.locator(".el-select-dropdown__item:visible", has_text="MySQL").first.click(); time.sleep(0.8)
    shot(page, "27-mysql-dialog")
    print(d.inner_text()[:400].replace("\n", " | "))
    d.locator(".el-form-item", has_text="数据源名称").locator("input").fill("crm_mysql")
    host = d.locator(".el-form-item", has_text=re.compile("主机|地址|Host"))
    host.locator("input").first.fill("host.docker.internal")
    port = d.locator(".el-form-item", has_text="端口").locator("input")
    port.first.fill("3306")
    fill_slots(d, {"管理员": ("acc_sp_crm_admin", "CrmAdm_2026"), "开发": ("acc_sp_crm_rw", "CrmRw_2026"), "只读": ("acc_sp_crm_ro", "CrmRo_2026")})
    d.get_by_role("button", name="验证并保存").click()
    for _ in range(40):
        if seen: break
        page.wait_for_timeout(1000)
    print("SAVE ->", seen[-1] if seen else None)
    time.sleep(8)
    page.goto(BASE + "/metadata-sync"); page.wait_for_load_state("networkidle"); time.sleep(2)
    shot(page, "28-alice-collection-page")
    print("COLLECTION PAGE:", page.locator(".metadata-sync").inner_text()[:900].replace("\n", " | "))
