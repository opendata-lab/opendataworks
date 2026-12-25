-- 服务账号能用的 MCP 工具。NULL = 全部工具（已有账号升级后行为不变，以后新增的工具也自动可用）；
-- 否则是工具名的 JSON 数组，只能调用其中的工具。
ALTER TABLE sys_user ADD COLUMN mcp_tools JSON NULL COMMENT '服务账号可用的 MCP 工具，NULL 表示全部';
