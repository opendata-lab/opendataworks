import sys
sys.path.insert(0, __file__.rsplit("/", 1)[0])
from lib import *
alice, admin, carol = Api("alice"), Api("admin"), Api("carol")
def show(tag, r): print(tag, "->", r[0], str(r[1].get("message") if isinstance(r[1], dict) else r[1])[:150])
# UC7: alice cannot see or edit 财务 (space 3) datasources; platform admin can
show("UC7 alice list 财务 sources", alice.call("GET", "/v1/spaces/3/datasources"))
show("UC7 admin list 财务 sources", admin.call("GET", "/v1/spaces/3/datasources"))
# UC8: 所有用户 can only be VIEWER
show("UC8 ALL as DEVELOPER", admin.call("POST", "/v1/spaces/3/members", {"subjectType": "ALL", "subjectId": 0, "role": "DEVELOPER"}))
show("UC8 carol sees 财务 before", (200, {"message": [s["name"] for s in carol.call("GET", "/v1/spaces")[1]["data"]]}))
