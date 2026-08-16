#!/usr/bin/env bash
# Quick manual test of the ingest endpoint. Server must be running with the same
# API_KEY.   API_KEY=yourkey ./test-client.sh http://localhost:8080
set -euo pipefail
BASE="${1:-http://localhost:8080}"
KEY="${API_KEY:?set API_KEY env var}"
UA="MCUUIDLogger/1.0 (test)"

echo "== health =="; curl -s "$BASE/health"; echo

echo "== valid post w/ sender (premium accepted, offline/invalid rejected) =="
curl -s -X POST "$BASE/api/players" \
  -H "Content-Type: application/json" -H "X-Api-Key: $KEY" -H "User-Agent: $UA" \
  -d '{
        "sender": {"uuid": "069a79f4-44e9-4726-a5be-fca90e38aaf5", "name": "Notch"},
        "players": [
          {"name": "Notch", "uuid": "069a79f4-44e9-4726-a5be-fca90e38aaf5", "source": "tablist"},
          {"name": "jeb_",  "uuid": "853c80ef3c3749fdaa49938b674adae6",  "source": "tablist"},
          {"name": "Notch", "uuid": "b50ad385-829d-3141-a216-7e7d7539ba7f"},
          {"name": "bad name!", "uuid": "069a79f4-44e9-4726-a5be-fca90e38aaf5"},
          {"name": "Steve", "uuid": "not-a-uuid"}
        ]
      }'; echo
echo "  (the b50ad385... v3 uuid is Notch's OFFLINE uuid -> must be rejected)"

echo "== wrong key (401) =="
curl -s -o /dev/null -w "%{http_code}\n" -X POST "$BASE/api/players" \
  -H "Content-Type: application/json" -H "X-Api-Key: wrong" -H "User-Agent: $UA" \
  -d '{"players":[]}'

echo "== wrong user-agent (403) =="
curl -s -o /dev/null -w "%{http_code}\n" -X POST "$BASE/api/players" \
  -H "Content-Type: application/json" -H "X-Api-Key: $KEY" -H "User-Agent: curl/8" \
  -d '{"players":[]}'

echo "== count =="; curl -s "$BASE/api/count" -H "X-Api-Key: $KEY" -H "User-Agent: $UA"; echo
echo "== export first page of uuids =="
curl -s "$BASE/api/export/uuids?limit=100" -H "X-Api-Key: $KEY" -H "User-Agent: $UA"; echo
