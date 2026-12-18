import json, os, subprocess, sys, time, urllib.request
sys.path.insert(0, os.path.dirname(__file__))
from lib import BASE, login, capture, toasts
from studio import switch_space
from playwright.sync_api import sync_playwright

SHOTS = os.path.join(os.path.dirname(__file__), "shots-591")
DOLPHIN_TOKEN = open("/Users/miliguo/project/odw-acc-space/dolphin-token").read().strip()

def dsql(sql):
    r = subprocess.run(
        ["/private/tmp/claude-501/-Users-miliguo-project-opendataworks/9db4bee2-c5aa-447f-928a-7377a8edfc74/scratchpad/dsql", sql],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True
    )
    return r.stdout.strip()

def dolphin_get(path):
    req = urllib.request.Request(
        f"http://127.0.0.1:18312/dolphinscheduler{path}",
        headers={"token": DOLPHIN_TOKEN},
    )
    with urllib.request.urlopen(req, timeout=15) as r:
        return json.loads(r.read())

def run():
    before = dolphin_get("/datasources?pageNo=1&pageSize=50")
    print("BEFORE:", json.dumps(before, ensure_ascii=False))
    id_before = ((before.get("data") or {}).get("totalList") or [{}])[0].get("id")

    print("Rotating Doris password for odw_acc_sp_sales_sched...")
    dsql("SET PASSWORD FOR 'odw_acc_sp_sales_sched'@'%' = PASSWORD('SalesSched_2026_v2');")

    with sync_playwright() as p:
        b = p.chromium.launch()
        ctx_a, page_a = login(b, "alice")
        page_a.goto(BASE + "/datastudio")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.5)
        if "销售分析" not in page_a.locator("[data-testid=space-switcher]").inner_text():
            switch_space(page_a, "销售分析")
        page_a.goto(BASE + "/settings?tab=datasource")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.5)

        sales_row = page_a.locator(".el-table__row", has_text="sales_doris").first
        sales_row.get_by_role("button", name="编辑").click()
        time.sleep(1.2)
        dlg = page_a.locator(".el-dialog:visible")
        dlg.locator("input[aria-label='调度密码']").fill("SalesSched_2026_v2")
        save_resps = capture(page_a, r"/v1/spaces/2/datasources")
        dlg.get_by_role("button", name="验证并保存").click()
        for _ in range(20):
            if save_resps:
                break
            page_a.wait_for_timeout(500)
        time.sleep(1.5)
        print("A5 SAVE:", save_resps, "toasts:", toasts(page_a))
        page_a.screenshot(path=os.path.join(SHOTS, "22-probe-a5-password-rotated.png"), full_page=True)
        ctx_a.close()
        b.close()

    after = dolphin_get("/datasources?pageNo=1&pageSize=50")
    print("AFTER:", json.dumps(after, ensure_ascii=False))
    id_after = ((after.get("data") or {}).get("totalList") or [{}])[0].get("id")
    print(f"ID before={id_before}, after={id_after}, same={id_before == id_after}")

if __name__ == "__main__":
    run()
