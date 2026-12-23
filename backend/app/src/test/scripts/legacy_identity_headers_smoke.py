"""Verify obsolete headers cannot replace or change an authenticated MCP principal.

Read-only. --integration is a private JSON file with token/service_id fields.
Prepare a space that both the fixture SERVICE and the named user can read.
"""
import argparse
import json
from pathlib import Path
import httpx


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--integration', type=Path, required=True)
    parser.add_argument('--backend-url', default='http://127.0.0.1:8082/api')
    parser.add_argument('--mcp-url', default='http://127.0.0.1:8082/api/mcp/')
    parser.add_argument('--database', required=True)
    parser.add_argument('--space-id', type=int, required=True)
    parser.add_argument('--human-name', required=True, help='ODW login name')
    parser.add_argument('--human-id', type=int, required=True, help='Reported DataAgent account ID')
    args = parser.parse_args()
    identity = json.loads(args.integration.read_text())
    headers = {'Authorization': 'Bearer ' + identity['token'],
               'Accept': 'application/json, text/event-stream'}
    forged = {'X-Agent-Id': 'forged-service', 'X-Agent-Operator': 'admin'}
    checks = []

    def check(label, condition):
        assert condition, label
        checks.append(label)
        print('PASS', label, flush=True)

    def rpc(method, params, extra=None):
        return httpx.post(args.mcp_url, headers={**headers, **(extra or {})}, timeout=30,
                          json={'jsonrpc': '2.0', 'id': 1, 'method': method, 'params': params})

    tool_args = {'spaceId': args.space_id, 'database': args.database, 'sql': 'SELECT COUNT(*) AS cnt FROM orders',
                 'preferredEngine': 'mysql', 'limit': 1}

    def query(extra=None):
        result = rpc('tools/call', {'name': 'odw_query_readonly', 'arguments': tool_args}, extra)
        assert result.status_code == 200
        body = result.json()['result']
        assert not body.get('isError'), 'read-only query rejected'
        return body['structuredContent']['rows']

    expected = query()
    check('obsolete identity headers cannot change the query result', query(forged) == expected)
    reported = {'X-Agent-User-Id': str(args.human_id)}
    check('username selects the delegated user',
          query({**reported, 'X-Agent-User-Name': args.human_name}) == expected)
    response = rpc('tools/list', {}, reported)
    check('reported user ID without a username returns HTTP 400', response.status_code == 400)
    listing = rpc('tools/list', {}).json()['result']['tools']
    check('space discovery and all 23 space tools remain available', len(listing) == 24)
    response = httpx.get(args.backend_url + '/v1/users', headers=headers, timeout=30)
    check('service identity cannot enter browser administration', response.status_code == 401)
    for label, sent in [
        ('obsolete headers alone cannot authenticate', forged),
        ('invalid service token is rejected', {'Authorization': 'Bearer odw_sa_' + 'a' * 43, **forged}),
    ]:
        response = httpx.post(args.mcp_url, headers={'Accept': headers['Accept'], **sent}, timeout=30,
                              json={'jsonrpc': '2.0', 'id': 1, 'method': 'tools/list', 'params': {}})
        check(label, response.status_code == 401)
    print('ACCEPTANCE CHECKS', len(checks), flush=True)


if __name__ == '__main__':
    main()
