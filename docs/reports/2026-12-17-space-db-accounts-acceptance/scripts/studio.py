import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *

def switch_space(page, name):
    page.locator("[data-testid=space-switcher]").click(); time.sleep(0.5)
    page.locator(".el-select-dropdown__item:visible", has_text=name).first.click()
    page.wait_for_load_state("networkidle"); time.sleep(2.5)

def tree_dbs(page):
    return [t.strip() for t in page.locator(".el-tree-node__content").all_inner_texts()]

def run_sql(page, sql):
    seen = capture(page, r"/v1/(data-query|query)")
    if page.locator(".cm-content").count() == 0:
        page.get_by_role("button", name=re.compile("新建 SQL 查询")).click(); time.sleep(1.5)
    ed = page.locator(".cm-content").first
    ed.click(); page.keyboard.press("Meta+A"); page.keyboard.press("Backspace")
    page.keyboard.insert_text(sql)
    conn = page.locator(".el-select", has_text="选择连接")
    if conn.count():
        conn.first.click(); time.sleep(0.6)
        page.locator(".el-select-dropdown__item:visible").first.click(); time.sleep(0.6)
    page.get_by_role("button", name=re.compile("^\\s*执行\\s*$")).first.click()
    for _ in range(30):
        if seen: break
        page.wait_for_timeout(1000)
    time.sleep(2)
    # confirm dialogs for writes
    dlg = page.locator(".el-message-box:visible, .el-dialog:visible")
    if dlg.count() and dlg.locator("input").count():
        inp = dlg.locator("input").first
        inp.fill(inp.get_attribute("placeholder") or ""); time.sleep(0.3)
    if dlg.count():
        btn = dlg.get_by_role("button", name=re.compile("确认|执行|继续"))
        if btn.count():
            btn.first.click()
            for _ in range(20):
                page.wait_for_timeout(1000)
                if len(seen) > 1: break
            time.sleep(1.5)
    return seen
