import json, sys, time
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from s14_mcp import call
def j(r):
    try: return json.loads(r[2])
    except Exception: return {"_raw": r[2][:400], "_code": r[0]}
t = j(call("odw_create_task", {"spaceId": 4, "inputTableIds": [], "outputTableIds": [6], "task": {"taskName": "acc_shell4", "taskCode": "acc_shell4", "taskType": "batch", "engine": "dolphin", "dolphinNodeType": "SHELL", "taskSql": "echo space-acc-ok", "status": "draft"}}, "bob"))
print("task ->", str(t)[:300])
tid = t.get("id") or (t.get("task") or {}).get("id")
w = j(call("odw_create_workflow", {"spaceId": 4, "workflow": {"workflowName": "acc_wf4", "tasks": [{"taskId": tid, "entry": True, "exit": True}]}}, "bob"))
print("workflow ->", str(w)[:300])
wid = w.get("id") or (w.get("workflow") or {}).get("id")
for op in ("deploy", "online"):
    print(op, "->", str(j(call("odw_publish_workflow", {"spaceId": 4, "workflowId": wid, "operation": op, "confirmDiff": True}, "bob")))[:300])
print("WID", wid)
