import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from studio import *
from s4_add_doris import fill_slots
SQLS = {
  "INSERT": "INSERT INTO odw_acc_sp_sales.orders (id, region_id, amount, dt) VALUES (20,1,1.00,'2026-12-17')",
  "ALTER": "ALTER TABLE odw_acc_sp_sales.orders ADD COLUMN note2 VARCHAR(20)",
  "FIN": "SELECT * FROM odw_acc_sp_fin.ledger",
}
def outcome(r):
    try:
        rs = r[-1][1]["data"]["resultSets"][0]
        return rs["status"] + " " + (rs.get("message") or rs.get("errorMessage") or "")[:110]
    except Exception:
        return str(r[-1])[:160] if r else "no response"
def studio_check(b, user, keys, tag):
    ctx, page = login(b, user)
    page.goto(BASE + "/datastudio"); page.wait_for_load_state("networkidle"); time.sleep(2)
    if "默认空间" not in page.locator("[data-testid=space-switcher]").inner_text():
        switch_space(page, "默认空间")
    dbs = [t.split("\n")[0] for t in tree_dbs(page)]
    print(f"[{tag}] {user} catalog:", [d for d in dbs if d.startswith("odw_acc_sp") or d in ("tech", "public")])
    for k in keys:
        print(f"[{tag}] {user} {k} ->", outcome(run_sql(page, SQLS[k])))
    shot(page, f"40-{tag}-{user}")
    ctx.close()

admin = Api("admin")
with sync_playwright() as p:
    b = p.chromium.launch()
    studio_check(b, "carol", ["INSERT"], "before")
    for uid, role in [(2, "ADMIN"), (3, "DEVELOPER")]:
        print("promote", uid, role, admin.call("PUT", f"/v1/spaces/1/members/USER/{uid}", {"role": role})[0])
    ctx, page = login(b, "admin")
    seen = capture(page, r"/datasources")
    page.goto(BASE + "/settings?tab=datasource"); page.wait_for_load_state("networkidle"); time.sleep(1.5)
    page.locator("[data-testid=settings-space-select]").click(); time.sleep(0.5)
    page.locator(".el-select-dropdown__item:visible", has_text="默认空间").first.click(); time.sleep(1.5)
    shot(page, "41-default-before-replace")
    print("default list before:", page.locator(".el-table__row").first.inner_text().replace("\n", " "))
    page.locator(".el-table__row", has_text="主 Doris").get_by_role("button", name="编辑").click(); time.sleep(1)
    d = page.locator(".el-dialog:visible")
    fill_slots(d, {"管理员": ("odw_acc_sp_sales_admin", "SalesAdm_2026"), "开发": ("odw_acc_sp_sales_rw", "SalesRw_2026"), "只读": ("odw_acc_sp_sales_ro", "SalesRo_2026")})
    d.get_by_role("button", name="验证并保存").click()
    for _ in range(40):
        if seen: break
        page.wait_for_timeout(1000)
    print("replace ->", seen[-1] if seen else None)
    page.goto(BASE + "/settings?tab=datasource"); page.wait_for_load_state("networkidle"); time.sleep(1.5)
    page.locator("[data-testid=settings-space-select]").click(); time.sleep(0.5)
    page.locator(".el-select-dropdown__item:visible", has_text="默认空间").first.click(); time.sleep(1.5)
    shot(page, "42-default-after-replace")
    print("default list after:", page.locator(".el-table__row").first.inner_text().replace("\n", " "))
    ctx.close()
    studio_check(b, "carol", ["INSERT", "FIN"], "after")
    studio_check(b, "bob", ["INSERT", "ALTER"], "after")
    studio_check(b, "alice", ["ALTER"], "after")
