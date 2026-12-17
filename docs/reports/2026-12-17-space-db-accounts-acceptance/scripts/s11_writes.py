import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from studio import *
def summary(r):
    out = []
    for s, j in r:
        j = j or {}
        d = j.get("data") or {}
        rs = d.get("resultSets") if isinstance(d, dict) else None
        out.append((s, j.get("code"), j.get("message"), [(x.get("status"), (x.get("message") or x.get("errorMessage") or "")[:160]) for x in rs] if rs else str(d)[:120]))
    return out
CASES = [
  ("carol", "INSERT INTO odw_acc_sp_sales.orders VALUES (9,1,1.00,'2026-12-17')", "19-carol-insert"),
  ("carol", "SELECT * FROM odw_acc_sp_fin.ledger", "20-carol-fin-denied"),
  ("bob", "INSERT INTO odw_acc_sp_sales.orders VALUES (10,2,5.00,'2026-12-17')", "21-bob-insert"),
  ("bob", "ALTER TABLE odw_acc_sp_sales.orders ADD COLUMN note VARCHAR(20)", "22-bob-alter-denied"),
  ("alice", "ALTER TABLE odw_acc_sp_sales.orders ADD COLUMN note VARCHAR(20)", "23-alice-alter"),
]
with sync_playwright() as p:
    b = p.chromium.launch()
    for user, sql, name in CASES:
        ctx, page = login(b, user)
        page.goto(BASE + "/datastudio"); page.wait_for_load_state("networkidle"); time.sleep(2)
        if "销售分析" not in page.locator("[data-testid=space-switcher]").inner_text():
            switch_space(page, "销售分析")
        r = run_sql(page, sql)
        shot(page, name)
        print(user, "|", sql[:50], "->", summary(r)[-1] if r else None)
        ctx.close()
