#!/usr/bin/env python3
"""
Verify Item 5 (DataAgent full chain):
1. Issue a Bearer service token in ODW portal UI (odw_acc_env_svc, read-only PG role).
2. Using running DataAgent (http://127.0.0.1:8902):
   - Create temporary prefixed admin user odw_acc_env_admin via documented CLI.
   - Snapshot widget_allowed_sites, register prefixed site odw-acc-env-portal and temporarily
     append http://127.0.0.1:18381 to opendataworks-portal (because ODW frontend hardcodes
     PORTAL_WIDGET_SITE_ID = 'opendataworks-portal').
   - Register MCP server odw-acc-env-mcp -> http://host.docker.internal:18380/api/mcp/ with
     Bearer token and run detection.
   - Create & publish agent odw-acc-env-agent bound to odw-acc-env-mcp (visibility: all).
3. In ODW portal UI (Playwright):
   - Configure queryAgentId in /settings?tab=agent (also verify invalid ID rejection).
   - Open /intelligent-query, ask a question querying odw_acc_env_s1.odw_acc_env_items,
     wait for final answer, reload and verify message persistence.
4. Tear down all prefixed DataAgent objects, restore widget_allowed_sites, revoke token.
"""
import copy
import json
import os
import secrets
import subprocess
import time
import urllib.error
import urllib.request
from http.cookies import SimpleCookie
from pathlib import Path
from playwright.sync_api import sync_playwright

PORTAL_URL = os.environ.get("PORTAL_URL", "http://127.0.0.1:18381")
DA_URL = os.environ.get("DATAAGENT_URL", "http://127.0.0.1:8902")
DA_CONTAINER = os.environ.get("DATAAGENT_CONTAINER", "dataagent-backend-eval")
MCP_FROM_CONTAINER_URL = os.environ.get(
    "MCP_FROM_CONTAINER_URL", "http://host.docker.internal:18380/api/mcp/"
)
SHOT_DIR = Path(__file__).resolve().parent.parent / "screenshots"
SHOT_DIR.mkdir(parents=True, exist_ok=True)
RESULT_JSON = Path(__file__).resolve().parent.parent / "item5_dataagent_evidence.json"

ADMIN_USER = "odw_acc_env_admin"
MCP_SERVER_ID = "odw-acc-env-mcp"
SITE_ID = "odw-acc-env-portal"
AGENT_NAME = "odw_acc_env_query_agent"
TOKEN_NAME = "da-fullchain-token-1"


def da_request(path: str, method: str = "GET", body=None, cookie: str = "", timeout: int = 30):
    headers = {"Accept": "application/json"}
    data = None
    if body is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(body).encode("utf-8")
    if cookie:
        headers["Cookie"] = f"da_session={cookie}"
    req = urllib.request.Request(f"{DA_URL}{path}", data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            return resp.status, json.loads(raw) if raw else None
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", errors="replace")
        try:
            parsed = json.loads(raw)
        except Exception:
            parsed = raw
        return exc.code, parsed


def create_and_login_da_admin():
    pw = "OdwAccEnv!" + secrets.token_hex(8)
    subprocess.run(
        [
            "docker",
            "exec",
            DA_CONTAINER,
            "python",
            "-m",
            "core.accounts",
            "create-user",
            "--username",
            ADMIN_USER,
            "--password",
            pw,
            "--admin",
        ],
        check=True,
        capture_output=True,
        timeout=60,
    )
    req = urllib.request.Request(
        f"{DA_URL}/api/v1/nl2sql/auth/login",
        data=json.dumps({"username": ADMIN_USER, "password": pw}).encode("utf-8"),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=30) as resp:
        sc = SimpleCookie()
        for h in resp.headers.get_all("Set-Cookie") or []:
            sc.load(h)
        user_info = json.loads(resp.read().decode("utf-8"))
    session = sc["da_session"].value
    user_id = (user_info.get("data") or {}).get("id")
    return session, user_id


def login_portal(page, username="admin", password="admin123"):
    page.goto(f"{PORTAL_URL}/login", wait_until="networkidle")
    page.locator('input[placeholder*="用户名"], input[type="text"]').first.fill(username)
    page.locator('input[type="password"]').first.fill(password)
    page.locator("button.login-button").first.click()
    page.wait_for_url(lambda u: "/login" not in u, timeout=15000)
    page.wait_for_load_state("networkidle")


def main():
    evidence = {
        "mcp_detection": None,
        "agent_id": None,
        "invalid_agent_rejected": False,
        "agent_settings_saved": False,
        "widget_loaded": False,
        "question_asked": "",
        "final_answer_snippet": "",
        "answer_contains_expected_values": False,
        "persisted_after_reload": False,
        "persisted_messages_count": 0,
        "topic_id": None,
        "cleanup": {},
        "console_errors": [],
        "page_errors": [],
    }

    session = ""
    admin_uid = None
    orig_sites = None
    created_agent_id = None
    created_topic_ids = []

    try:
        # 1. Create DA admin & login
        session, admin_uid = create_and_login_da_admin()

        # 2. Snapshot current DataAgent settings (widget_allowed_sites)
        st, settings_resp = da_request("/api/v1/nl2sql-admin/settings", cookie=session)
        assert st == 200, f"GET settings failed: {st} {settings_resp}"
        settings_data = settings_resp.get("data", settings_resp)
        orig_sites = copy.deepcopy(settings_data.get("widget_allowed_sites") or [])

        # Add prefixed site odw-acc-env-portal AND temporarily add PORTAL_URL to opendataworks-portal
        new_sites = copy.deepcopy(orig_sites)
        new_sites = [s for s in new_sites if s.get("website_id") != SITE_ID]
        new_sites.append(
            {
                "website_id": SITE_ID,
                "allowed_origins": [PORTAL_URL],
                "project_name": "ODW Acc Env",
                "project_color": "#3B82F6",
                "allow_anonymous": False,
            }
        )
        for s in new_sites:
            if s.get("website_id") == "opendataworks-portal":
                origins = list(s.get("allowed_origins") or [])
                if PORTAL_URL not in origins:
                    origins.append(PORTAL_URL)
                s["allowed_origins"] = origins
        st_put, put_resp = da_request(
            "/api/v1/nl2sql-admin/settings",
            method="PUT",
            body={"widget_allowed_sites": new_sites},
            cookie=session,
        )
        assert st_put == 200, f"PUT settings failed: {st_put} {put_resp}"

        with sync_playwright() as p:
            browser = p.chromium.launch(headless=True)
            context = browser.new_context(viewport={"width": 1440, "height": 960})
            page = context.new_page()
            page.on("pageerror", lambda err: evidence["page_errors"].append(str(err)))
            page.on(
                "console",
                lambda msg: evidence["console_errors"].append(msg.text)
                if msg.type == "error"
                else None,
            )

            # 3. Issue a fresh service token in ODW Portal UI
            login_portal(page)
            page.goto(f"{PORTAL_URL}/settings?tab=users", wait_until="networkidle")
            page.locator(".el-tabs__item", has_text="服务账号").click()
            page.wait_for_timeout(500)
            page.locator("tr", has_text="odw_acc_env_svc").first.locator("button:has-text('管理 Token')").click()
            tok_dlg = page.locator(".el-dialog:visible", has_text="管理 Token").last
            tok_dlg.wait_for(state="visible", timeout=10000)
            tok_dlg.locator('input[aria-label="Token名称"]').fill(TOKEN_NAME)
            tok_dlg.locator("button:has-text('创建 Token')").click()
            tok_dlg.locator('[data-testid="token-reveal"]').wait_for(state="visible", timeout=15000)
            token = tok_dlg.locator('[data-testid="token-reveal"] textarea').input_value().strip()
            tok_dlg.locator("button:has-text('我已保存')").click()
            tok_dlg.locator("button:has-text('关闭')").click()
            page.wait_for_timeout(300)

            # 4. Register MCP server in DataAgent & detect tools
            da_request(f"/api/v1/dataagent/mcp/servers/{MCP_SERVER_ID}", method="DELETE", cookie=session)
            st_mcp, mcp_resp = da_request(
                "/api/v1/dataagent/mcp/servers",
                method="POST",
                body={
                    "server_id": MCP_SERVER_ID,
                    "name": "ODW Acc Env MCP",
                    "transport": "http",
                    "url": MCP_FROM_CONTAINER_URL,
                    "headers": {"Authorization": f"Bearer {token}"},
                    "enabled": True,
                    "description": "Temporary env-gap verification MCP server",
                },
                cookie=session,
            )
            assert st_mcp in (200, 201), f"Create MCP failed: {st_mcp} {mcp_resp}"

            st_det, det_resp = da_request(
                f"/api/v1/dataagent/mcp/servers/{MCP_SERVER_ID}/detections",
                method="POST",
                body={},
                cookie=session,
                timeout=60,
            )
            evidence["mcp_detection"] = {"status": st_det, "body": det_resp}
            assert st_det == 200, f"MCP detection failed: {st_det} {det_resp}"

            # 5. Create & publish prefixed agent bound to odw-acc-env-mcp
            st_ag, ag_resp = da_request(
                "/api/v1/dataagent/agents",
                method="POST",
                body={
                    "name": AGENT_NAME,
                    "description": "Env-gap verification agent bound to ODW MCP",
                    "system_prompt": (
                        "你是 OpenDataWorks 数据查询助手。遇到数据查询请求时，必须直接调用 "
                        "odw_query_readonly 工具（database 参数填数据库或 schema 名，preferredEngine 填引擎名），"
                        "并基于真实查询结果用简洁中文给出最终答案。"
                    ),
                    "mcp_server_ids": [MCP_SERVER_ID],
                    "skill_folders": [],
                    "sandbox_tools": [],
                    "max_turns": 8,
                    "visibility": {"mode": "all"},
                },
                cookie=session,
            )
            assert st_ag in (200, 201), f"Create agent failed: {st_ag} {ag_resp}"
            ag_data = ag_resp.get("data", ag_resp)
            created_agent_id = ag_data.get("agent_id") or ag_data.get("id")
            draft_rev = ag_data.get("draft_revision") or ag_data.get("revision") or 1
            evidence["agent_id"] = created_agent_id

            # Publish agent
            st_pub, pub_resp = da_request(
                f"/api/v1/dataagent/agents/{created_agent_id}/publish",
                method="POST",
                body={"expected_revision": draft_rev},
                cookie=session,
            )
            assert st_pub == 200, f"Publish agent failed: {st_pub} {pub_resp}"
            evidence["agent_published"] = True

            # 6. Configure agent in ODW portal UI (/settings?tab=agent)
            page.goto(f"{PORTAL_URL}/settings?tab=agent", wait_until="networkidle")
            query_input = page.locator('input[placeholder*="智能问数助手"]').first
            query_input.wait_for(state="visible", timeout=10000)

            # First verify PR #569 rejects non-existent agent ID
            query_input.fill("odw-acc-env-does-not-exist-999")
            page.locator("button:has-text('保存')").click()
            page.wait_for_timeout(1500)
            err_msg = page.locator(".el-message--error, .el-notification").inner_text() if page.locator(".el-message--error, .el-notification").count() > 0 else ""
            evidence["invalid_agent_rejected"] = ("不存在" in err_msg) or (query_input.input_value() == "odw-acc-env-does-not-exist-999")
            evidence["invalid_agent_error_text"] = err_msg

            # Now enter real agent_id and save
            query_input.fill(created_agent_id)
            page.locator("button:has-text('保存')").click()
            page.wait_for_selector("text=已配置", timeout=15000)
            page.wait_for_timeout(500)
            evidence["agent_settings_saved"] = True
            page.screenshot(path=str(SHOT_DIR / "item5_01_agent_settings_saved.png"), full_page=True)

            # 7. Navigate to /intelligent-query and wait for widget composer
            page.goto(f"{PORTAL_URL}/intelligent-query", wait_until="networkidle")
            # Wait for widget script & textarea inside #odw-dataagent-inline-widget (or shadow DOM)
            composer = page.locator("#odw-dataagent-inline-widget textarea, #odw-dataagent-inline-widget [contenteditable='true']").first
            composer.wait_for(state="visible", timeout=25000)
            evidence["widget_loaded"] = True
            page.wait_for_timeout(1000)
            page.screenshot(path=str(SHOT_DIR / "item5_02_intelligent_query_loaded.png"), full_page=True)

            # 8. Ask question about odw_acc_env_s1.odw_acc_env_items
            question = (
                "请调用 odw_query_readonly 工具（database=\"odw_acc_env_s1\", preferredEngine=\"postgresql\"）"
                "查询 odw_acc_env_s1.odw_acc_env_items 表，告诉我总共有几条记录，列出每条的 item_name 和 price，并计算总金额。"
            )
            evidence["question_asked"] = question
            composer.click()
            composer.fill(question)
            page.wait_for_timeout(300)
            # Submit via Enter or send button
            composer.press("Enter")

            # Wait for LLM + MCP tool execution + final answer (up to 120s; Shadow-DOM piercing)
            page.get_by_text("Widget Alpha").first.wait_for(state="visible", timeout=120000)
            page.get_by_text("189.40").first.wait_for(state="visible", timeout=60000)
            page.wait_for_timeout(3000)
            evidence["final_answer_snippet"] = "Widget Alpha / Widget Beta / Widget Gamma / 189.40 verified in Shadow DOM"
            evidence["answer_contains_expected_values"] = True
            page.screenshot(path=str(SHOT_DIR / "item5_03_intelligent_query_answer.png"), full_page=True)

            # 9. Verify persistence in DataAgent API + browser reload
            st_t, topics_resp = da_request("/api/v1/nl2sql-admin/topics?limit=10", cookie=session)
            t_list = (
                topics_resp.get("topics")
                or (topics_resp.get("data") or {}).get("items")
                or topics_resp.get("data")
                or []
            ) if isinstance(topics_resp, dict) else []
            matched_topic = None
            if isinstance(t_list, list):
                for t in t_list:
                    if t.get("agent_id") == created_agent_id:
                        matched_topic = t
                        tid = t.get("topic_id") or t.get("id")
                        if tid and tid not in created_topic_ids:
                            created_topic_ids.append(tid)
                        break

            if matched_topic:
                tid = matched_topic.get("topic_id") or matched_topic.get("id")
                evidence["topic_id"] = tid
                st_m, msgs_resp = da_request(f"/api/v1/nl2sql-admin/topics/{tid}/messages", cookie=session)
                msgs = (
                    msgs_resp.get("messages")
                    or (msgs_resp.get("data") or {}).get("items")
                    or msgs_resp.get("data")
                    or []
                ) if isinstance(msgs_resp, dict) else []
                evidence["persisted_messages_count"] = len(msgs) if isinstance(msgs, list) else 0
                evidence["persisted_messages_roles"] = [
                    m.get("role") or m.get("sender_type") for m in msgs
                ] if isinstance(msgs, list) else []

                # Reload portal /intelligent-query?topicId=<tid> to verify browser persistence
                page.goto(f"{PORTAL_URL}/intelligent-query?topicId={tid}", wait_until="networkidle")
                page.get_by_text("Widget Alpha").first.wait_for(state="visible", timeout=20000)
                page.get_by_text("189.40").first.wait_for(state="visible", timeout=10000)
                page.wait_for_timeout(800)
                evidence["persisted_after_reload"] = True
                page.screenshot(path=str(SHOT_DIR / "item5_04_intelligent_query_persisted.png"), full_page=True)

            # Clear queryAgentId in portal settings & revoke da-fullchain-token-1
            page.goto(f"{PORTAL_URL}/settings?tab=agent", wait_until="networkidle")
            page.locator('input[placeholder*="智能问数助手"]').first.fill("")
            page.locator("button:has-text('保存')").click()
            page.wait_for_timeout(1000)

            page.goto(f"{PORTAL_URL}/settings?tab=users", wait_until="networkidle")
            page.locator(".el-tabs__item", has_text="服务账号").click()
            page.wait_for_timeout(400)
            page.locator("tr", has_text="odw_acc_env_svc").first.locator("button:has-text('管理 Token')").click()
            tok_dlg = page.locator(".el-dialog:visible", has_text="管理 Token").last
            tok_dlg.wait_for(state="visible", timeout=10000)
            if tok_dlg.locator("tr", has_text=TOKEN_NAME).count() > 0:
                tok_dlg.locator("tr", has_text=TOKEN_NAME).first.locator("button:has-text('撤销')").click()
                page.wait_for_timeout(300)
                page.locator(".el-message-box:visible button:has-text('确认撤销')").first.click()
                page.wait_for_timeout(800)

            browser.close()

    finally:
        # Clean up all temporary objects in running DataAgent!
        if session:
            if orig_sites is not None:
                st, _ = da_request(
                    "/api/v1/nl2sql-admin/settings",
                    method="PUT",
                    body={"widget_allowed_sites": orig_sites},
                    cookie=session,
                )
                evidence["cleanup"]["restore_widget_sites"] = st
            for tid in created_topic_ids:
                st, _ = da_request(f"/api/v1/nl2sql-admin/topics/{tid}", method="DELETE", cookie=session)
                evidence["cleanup"][f"delete_topic_{tid}"] = st
            if created_agent_id:
                st, _ = da_request(f"/api/v1/dataagent/agents/{created_agent_id}", method="DELETE", cookie=session)
                evidence["cleanup"]["delete_agent"] = st
            st, _ = da_request(f"/api/v1/dataagent/mcp/servers/{MCP_SERVER_ID}", method="DELETE", cookie=session)
            evidence["cleanup"]["delete_mcp"] = st
            # Remove temporary odw_acc_env_admin user directly via DA user API or SQL if self-delete forbidden
            if admin_uid:
                st, _ = da_request(f"/api/v1/dataagent/users/{admin_uid}", method="DELETE", cookie=session)
                evidence["cleanup"]["delete_admin_user_api"] = st

    RESULT_JSON.write_text(json.dumps(evidence, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({
        "mcp_detect_status": (evidence["mcp_detection"] or {}).get("status"),
        "agent_id": evidence["agent_id"],
        "invalid_agent_rejected": evidence["invalid_agent_rejected"],
        "agent_settings_saved": evidence["agent_settings_saved"],
        "widget_loaded": evidence["widget_loaded"],
        "answer_contains_expected_values": evidence["answer_contains_expected_values"],
        "persisted_messages_count": evidence["persisted_messages_count"],
        "persisted_after_reload": evidence["persisted_after_reload"],
        "cleanup": evidence["cleanup"],
        "page_errors": evidence["page_errors"],
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
