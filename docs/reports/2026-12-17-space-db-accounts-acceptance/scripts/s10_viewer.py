import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from studio import *
with sync_playwright() as p:
    b = p.chromium.launch()
    ctx, page = login(b, "carol")
    page.goto(BASE + "/datastudio"); page.wait_for_load_state("networkidle"); time.sleep(2)
    switch_space(page, "销售分析")
    print("URL:", page.url)
    print("TREE:", tree_dbs(page)[:12])
    shot(page, "16-carol-sales-catalog")
    r = run_sql(page, "SELECT o.id, r.name, o.amount FROM odw_acc_sp_sales.orders o JOIN odw_acc_sp_dim.region r ON r.id = o.region_id ORDER BY o.id")
    print("SELECT JOIN ->", [ (s, (j or {}).get("code"), str((j or {}).get("data"))[:160]) for s, j in r])
    shot(page, "17-carol-select-join")
    r = run_sql(page, "INSERT INTO odw_acc_sp_sales.orders VALUES (9,1,1.00,'2026-12-17')")
    print("INSERT ->", [ (s, (j or {}).get("code"), (j or {}).get("message"), str((j or {}).get("data"))[:200]) for s, j in r])
    shot(page, "18-carol-insert-denied")
