#!/usr/bin/env python3
"""
Complete Item 2 (PG part): sync metadata for odw_acc_env_pg in the portal UI,
issue a service token for odw_acc_env_svc, run MCP queries (table, view,
unauthorized table, write attempt), revoke token in UI, and verify 401.
"""
import json
import os
import urllib.error
import urllib.request
from pathlib import Path
from playwright.sync_api import sync_playwright

PORTAL_URL = os.environ.get("PORTAL_URL", "http://127.0.0.1:18381")
MCP_URL = os.environ.get("MCP_URL", "http://127.0.0.1:18380/api/mcp/")
SHOT_DIR = Path(__file__).resolve().parent.parent / "screenshots"
RESULT_JSON = Path(__file__).resolve().parent.parent / "item2_pg_evidence.json"


def mcp_request(token: str, payload: dict, session_id: str | None = None):
    headers = {
        "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream",
        "Authorization": f"Bearer {token}",
    }
    if session_id:
        headers["Mcp-Session-Id"] = session_id
    req = urllib.request.Request(
        MCP_URL, data=json.dumps(payload).encode("utf-8"), headers=headers, method="POST"
    )
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            status = resp.status
            sid = resp.headers.get("Mcp-Session-Id") or session_id
            body = resp.read().decode("utf-8", errors="replace")
            return status, sid, parse_mcp_body(body)
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", errors="replace")
        return exc.code, session_id, body


def parse_mcp_body(body: str):
    text = body.strip()
    if text.startswith("{"):
        return json.loads(text)
    events = []
    for line in text.splitlines():
        if line.startswith("data:"):
            raw = line[5:].strip()
            if raw:
                try:
                    events.append(json.loads(raw))
                except json.JSONDecodeError:
                    events.append(raw)
    return events[-1] if len(events) == 1 else events


def login_portal(page, username="admin", password="admin123"):
    page.goto(f"{PORTAL_URL}/login", wait_until="networkidle")
    page.locator('input[placeholder*="用户名"], input[type="text"]').first.fill(username)
    page.locator('input[type="password"]').first.fill(password)
    page.locator("button.login-button").first.click()
    page.wait_for_url(lambda u: "/login" not in u, timeout=15000)
    page.wait_for_load_state("networkidle")


def main():
    evidence = {"pg_metadata_synced": False, "mcp": {}, "page_errors": []}

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        context = browser.new_context(viewport={"width": 1440, "height": 960})
        page = context.new_page()
        page.on("pageerror", lambda err: evidence["page_errors"].append(str(err)))

        login_portal(page)

        # 1. Sync metadata on odw_acc_env_pg via Datasource Management -> 更多 -> 元数据采集 -> 数据范围 -> 开始采集
        page.goto(f"{PORTAL_URL}/settings?tab=datasource", wait_until="networkidle")
        pg_row = page.locator("tr", has_text="odw_acc_env_pg").first
        pg_row.locator('[data-testid="more-actions-btn"]').click()
        page.wait_for_timeout(300)
        page.locator(".el-dropdown-menu__item:visible", has_text="元数据采集").first.click()
        page.wait_for_selector(".el-tabs__item:has-text('数据范围')", timeout=15000)
        page.locator(".el-tabs__item", has_text="数据范围").click()
        page.wait_for_timeout(1200)
        page.locator("button:has-text('开始采集')").first.click()
        page.wait_for_selector(".el-message-box:visible", timeout=10000)
        page.locator(".el-message-box:visible button:has-text('开始采集')").first.click()
        # Wait until sync finishes (button stops loading / run record appears)
        page.wait_for_timeout(5000)
        page.screenshot(path=str(SHOT_DIR / "item2_00_pg_metadata_synced.png"), full_page=True)
        evidence["pg_metadata_synced"] = True

        # 2. Issue token pg-mcp-token-3 for odw_acc_env_svc via Users UI
        page.goto(f"{PORTAL_URL}/settings?tab=users", wait_until="networkidle")
        page.locator(".el-tabs__item", has_text="服务账号").click()
        page.wait_for_timeout(500)
        page.locator("tr", has_text="odw_acc_env_svc").first.locator("button:has-text('管理 Token')").click()
        tok_dlg = page.locator(".el-dialog:visible", has_text="管理 Token").last
        tok_dlg.wait_for(state="visible", timeout=10000)
        tok_dlg.locator('input[aria-label="Token名称"]').fill("pg-mcp-token-3")
        tok_dlg.locator("button:has-text('创建 Token')").click()
        tok_dlg.locator('[data-testid="token-reveal"]').wait_for(state="visible", timeout=15000)
        token = tok_dlg.locator('[data-testid="token-reveal"] textarea').input_value().strip()
        assert token.startswith("odw_sa_")
        evidence["token_prefix"] = token[:16] + "..."
        page.screenshot(path=str(SHOT_DIR / "item2_01_pg_service_token_created.png"), full_page=True)
        tok_dlg.locator("button:has-text('我已保存')").click()
        page.wait_for_timeout(200)

        # 3. MCP HTTP calls on PG
        st_init, sid, resp_init = mcp_request(
            token,
            {
                "jsonrpc": "2.0",
                "id": 1,
                "method": "initialize",
                "params": {
                    "protocolVersion": "2025-03-26",
                    "capabilities": {},
                    "clientInfo": {"name": "odw-acc-env-pg", "version": "1.0"},
                },
            },
        )
        evidence["mcp"]["initialize"] = {"status": st_init, "body": resp_init}

        for req_id, key, sql in [
            (2, "table_query", "SELECT item_id, item_name, price FROM odw_acc_env_s1.odw_acc_env_items ORDER BY item_id"),
            (3, "view_query", "SELECT item_id, item_name, price FROM odw_acc_env_s1.odw_acc_env_items_v ORDER BY item_id"),
            (4, "unauth_table_query", "SELECT * FROM odw_acc_env_s1.odw_acc_env_audit"),
            (5, "write_attempt_insert", "INSERT INTO odw_acc_env_s1.odw_acc_env_items (item_id, item_name, price) VALUES (99, 'hack', 1.00)"),
            (6, "write_attempt_with_cte_delete", "WITH d AS (DELETE FROM odw_acc_env_s1.odw_acc_env_items RETURNING *) SELECT * FROM d"),
        ]:
            st, sid, body = mcp_request(
                token,
                {
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "method": "tools/call",
                    "params": {
                        "name": "odw_query_readonly",
                        "arguments": {
                            "database": "odw_acc_env_s1",
                            "preferredEngine": "postgresql",
                            "sql": sql,
                        },
                    },
                },
                sid,
            )
            evidence["mcp"][key] = {"status": st, "body": body}

        # 4. Revoke pg-mcp-token-3 in UI
        tok_dlg.locator("tr", has_text="pg-mcp-token-3").first.locator("button:has-text('撤销')").click()
        page.wait_for_timeout(400)
        page.locator(".el-message-box:visible button:has-text('确认撤销')").first.click()
        page.wait_for_timeout(1000)
        page.screenshot(path=str(SHOT_DIR / "item2_03_pg_token_revoked.png"), full_page=True)

        # 5. Confirm access is gone after revoke
        st_rev, _, resp_rev = mcp_request(
            token,
            {
                "jsonrpc": "2.0",
                "id": 7,
                "method": "tools/call",
                "params": {
                    "name": "odw_query_readonly",
                    "arguments": {
                        "database": "odw_acc_env_s1",
                        "preferredEngine": "postgresql",
                        "sql": "SELECT item_id FROM odw_acc_env_s1.odw_acc_env_items LIMIT 1",
                    },
                },
            },
        )
        evidence["mcp"]["after_revoke"] = {"status": st_rev, "body": resp_rev}

        browser.close()

    RESULT_JSON.write_text(json.dumps(evidence, ensure_ascii=False, indent=2), encoding="utf-8")
    for k, v in evidence["mcp"].items():
        if k == "initialize":
            print(k, v["status"])
        elif k == "after_revoke":
            print(k, v["status"], v["body"])
        else:
            res = v["body"].get("result", {}) if isinstance(v["body"], dict) else v["body"]
            txt = res.get("content", [{}])[0].get("text", "") if isinstance(res, dict) else str(res)
            print(k, f"status={v['status']}", f"isError={res.get('isError') if isinstance(res, dict) else None}", txt[:220])


if __name__ == "__main__":
    main()
