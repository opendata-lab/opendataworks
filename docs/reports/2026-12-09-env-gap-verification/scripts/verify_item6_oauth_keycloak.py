#!/usr/bin/env python3
"""
Verify Item 6 (OAuth with Keycloak in Compose):
- Confirms /api/auth/options exposes Keycloak from mounted /app/config/application.yml
- Unauthenticated visit to /workflows redirects to /login?redirect=/workflows with Keycloak button
- Clicks "通过 Keycloak 登录", logs in on Keycloak as odw_acc_env_kc_alice, returns to /workflows
- Verifies /api/auth/me (username, nickname, role=user, authSource=keycloak)
- Verifies OAuth user menu hides "修改密码" and POST /api/auth/password rejects with third-party message
- Verifies local admin password login still works in a separate browser context
"""
import json
import os
from pathlib import Path
from playwright.sync_api import sync_playwright

PORTAL_URL = os.environ.get("PORTAL_URL", "http://127.0.0.1:18381")
SHOT_DIR = Path(__file__).resolve().parent.parent / "screenshots"
SHOT_DIR.mkdir(parents=True, exist_ok=True)
RESULT_JSON = Path(__file__).resolve().parent.parent / "item6_oauth_evidence.json"


def main():
    evidence = {"page_errors": [], "console_errors": []}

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

        # 1. Check /api/auth/options
        resp = context.request.get(f"{PORTAL_URL}/api/auth/options")
        evidence["auth_options"] = resp.json()
        assert resp.status == 200
        oauth_list = (evidence["auth_options"].get("data") or {}).get("oauth") or []
        assert any(o.get("id") == "keycloak" for o in oauth_list), f"Keycloak missing in options: {evidence['auth_options']}"

        # 2. Visit /workflows unauthenticated -> redirect to /login?redirect=/workflows
        page.goto(f"{PORTAL_URL}/workflows", wait_until="networkidle")
        page.wait_for_selector("button:has-text('通过 Keycloak 登录')", timeout=15000)
        evidence["login_redirect_url"] = page.url
        page.screenshot(path=str(SHOT_DIR / "item6_01_login_with_keycloak.png"), full_page=True)

        # 3. Click "通过 Keycloak 登录" -> land on Keycloak login form
        page.locator("button:has-text('通过 Keycloak 登录')").click()
        page.wait_for_url(lambda u: "127.0.0.1:18180" in u, timeout=15000)
        page.wait_for_selector("#username", timeout=15000)
        evidence["keycloak_auth_url"] = page.url
        page.screenshot(path=str(SHOT_DIR / "item6_02_keycloak_login_page.png"), full_page=True)

        # 4. Sign in as odw_acc_env_kc_alice on Keycloak -> return to portal /workflows
        page.locator("#username").fill("odw_acc_env_kc_alice")
        page.locator("#password").fill("AlicePass!123")
        page.locator("#kc-login").click()
        page.wait_for_url(lambda u: u.startswith(f"{PORTAL_URL}/workflows"), timeout=20000)
        page.wait_for_load_state("networkidle")
        page.wait_for_timeout(800)
        evidence["post_login_url"] = page.url
        page.screenshot(path=str(SHOT_DIR / "item6_03_oauth_logged_in_workflows.png"), full_page=True)

        # 5. Check /api/auth/me with the browser session cookie
        me_resp = context.request.get(f"{PORTAL_URL}/api/auth/me")
        evidence["auth_me_status"] = me_resp.status
        evidence["auth_me"] = me_resp.json()
        me_data = evidence["auth_me"].get("data") or {}
        assert me_resp.status == 200
        assert me_data.get("authSource") == "keycloak", f"Unexpected authSource: {me_data}"
        assert me_data.get("username") == "odw_acc_env_kc_alice", f"Unexpected username: {me_data}"
        assert me_data.get("role") == "user", f"Unexpected role: {me_data}"

        # 6. Verify user dropdown hides "修改密码" for OAuth user
        page.locator(".user-dropdown, header .el-dropdown").last.click()
        page.wait_for_timeout(400)
        menu_text = page.locator(".el-dropdown-menu:visible").last.inner_text()
        evidence["user_menu_text"] = menu_text
        evidence["change_password_hidden"] = "修改密码" not in menu_text
        page.screenshot(path=str(SHOT_DIR / "item6_04_oauth_user_menu.png"), full_page=True)

        # 7. Verify POST /api/auth/password returns third-party account rejection
        pw_resp = context.request.post(
            f"{PORTAL_URL}/api/auth/password",
            data={"oldPassword": "AlicePass!123", "newPassword": "NewPassword!456"},
        )
        evidence["oauth_change_password_response"] = {
            "status": pw_resp.status,
            "body": pw_resp.json(),
        }

        # 8. Verify local admin login still works in a fresh context
        ctx2 = browser.new_context(viewport={"width": 1440, "height": 960})
        page2 = ctx2.new_page()
        page2.goto(f"{PORTAL_URL}/login", wait_until="networkidle")
        page2.locator('input[type="text"]').first.fill("admin")
        page2.locator('input[type="password"]').first.fill("admin123")
        page2.locator("button.login-button").click()
        page2.wait_for_url(lambda u: "/login" not in u, timeout=15000)
        me2 = ctx2.request.get(f"{PORTAL_URL}/api/auth/me").json()
        evidence["local_admin_still_works"] = (me2.get("data") or {}).get("username") == "admin"
        ctx2.close()

        browser.close()

    RESULT_JSON.write_text(json.dumps(evidence, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({
        "auth_options_oauth": (evidence["auth_options"].get("data") or {}).get("oauth"),
        "post_login_url": evidence["post_login_url"],
        "auth_me": evidence["auth_me"].get("data"),
        "change_password_hidden": evidence["change_password_hidden"],
        "oauth_change_password_msg": (evidence["oauth_change_password_response"]["body"] or {}).get("message"),
        "local_admin_still_works": evidence["local_admin_still_works"],
        "page_errors": evidence["page_errors"],
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
