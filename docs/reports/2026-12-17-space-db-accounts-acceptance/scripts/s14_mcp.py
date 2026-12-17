import json, urllib.request, urllib.error
TOK = open("../mcp-token").read().strip()  # service token created in step K, not committed
URL = "http://127.0.0.1:18382/api/mcp/"
def call(name, args, user=None, agent_name=None):
    body = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": name, "arguments": args}}
    h = {"Authorization": "Bearer " + TOK, "Content-Type": "application/json", "Accept": "application/json, text/event-stream"}
    if user: h["X-Agent-User-Id"] = user
    if agent_name: h["X-Agent-User-Name"] = agent_name
    req = urllib.request.Request(URL, data=json.dumps(body).encode(), headers=h, method="POST")
    try:
        with urllib.request.urlopen(req) as r: raw = r.read().decode(); code = r.status
    except urllib.error.HTTPError as e: raw = e.read().decode(); code = e.code
    if raw.startswith("event:") or "data:" in raw[:20]:
        raw = "".join(l[5:] for l in raw.splitlines() if l.startswith("data:"))
    try:
        j = json.loads(raw); res = j.get("result") or j
        text = res.get("content", [{}])[0].get("text", "") if isinstance(res, dict) and "content" in res else json.dumps(j, ensure_ascii=False)
        return code, (res.get("isError") if isinstance(res, dict) else None), text[:4000]
    except Exception:
        return code, None, raw[:4000]
#print("list_my_spaces carol ->", call("odw_list_my_spaces", {}, "carol"))
#print("query carol 销售分析 ->", call("odw_query_readonly", {"spaceId": 2, "database": "odw_acc_sp_sales", "sql": "SELECT COUNT(*) c FROM orders"}, "carol"))
#print("query carol 财务(non-member) ->", call("odw_query_readonly", {"spaceId": 3, "database": "odw_acc_sp_fin", "sql": "SELECT 1"}, "carol"))
#print("search carol no spaceId ->", call("odw_search_tables", {"keyword": "orders"}, "carol"))
#print("unknown user dave ->", call("odw_list_my_spaces", {}, "dave", "Dave W"))
#print("dave query default space (via 所有用户) ->", call("odw_query_readonly", {"spaceId": 1, "database": "odw_acc_sp_sales", "sql": "SELECT COUNT(*) FROM orders"}, "dave"))
#print("no header (service acct) ->", call("odw_list_my_spaces", {}))
#print("bad username ->", call("odw_list_my_spaces", {}, "bad user!"))
#print("admin via header is not platform admin ->", call("odw_query_readonly", {"spaceId": 3, "database": "odw_acc_sp_fin", "sql": "SELECT 1"}, "admin"))
