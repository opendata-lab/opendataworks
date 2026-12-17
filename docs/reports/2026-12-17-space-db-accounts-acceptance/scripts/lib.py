import json, os, re, time, urllib.request, http.cookiejar
from playwright.sync_api import sync_playwright, expect
BASE = "http://127.0.0.1:18381"
API = "http://127.0.0.1:18382/api"
SHOTS = os.path.join(os.path.dirname(__file__), "shots")
PW = {"admin": "admin123", "alice": "Acc_alice_2026", "bob": "Acc_bob_2026", "carol": "Acc_carol_2026"}

def shot(page, name):
    page.screenshot(path=os.path.join(SHOTS, name + ".png"), full_page=True)

def login(browser, user):
    ctx = browser.new_context(viewport={"width": 1440, "height": 900}, locale="zh-CN")
    page = ctx.new_page()
    page.goto(BASE + "/login")
    page.wait_for_load_state("networkidle")
    page.get_by_placeholder(re.compile("用户名|账号")).first.fill(user)
    page.get_by_placeholder(re.compile("密码")).first.fill(PW[user])
    page.get_by_role("button", name=re.compile("登\\s*录")).click()
    page.wait_for_url(re.compile(r"^(?!.*/login).*$"), timeout=20000)
    page.wait_for_load_state("networkidle")
    return ctx, page

class Api:
    def __init__(self, user):
        self.jar = http.cookiejar.CookieJar()
        self.op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))
        self.call("POST", "/auth/login", {"username": user, "password": PW[user]})
    def call(self, method, path, body=None, headers=None):
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(API + path, data=data, method=method, headers={"Content-Type": "application/json", **(headers or {})})
        try:
            with self.op.open(req) as r:
                return r.status, json.loads(r.read() or b"{}")
        except urllib.error.HTTPError as e:
            raw = e.read()
            try: return e.code, json.loads(raw)
            except Exception: return e.code, {"raw": raw.decode(errors="ignore")}

def capture(page, pattern):
    """Collect JSON bodies of responses whose URL matches pattern."""
    seen = []
    def on(resp):
        if re.search(pattern, resp.url) and resp.request.method in ("POST", "PUT", "DELETE"):
            try: seen.append((resp.status, resp.json()))
            except Exception: seen.append((resp.status, None))
    page.on("response", on)
    return seen

def toasts(page):
    return [t for t in page.locator(".el-message__content").all_inner_texts() if t.strip()]
