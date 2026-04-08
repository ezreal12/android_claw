#!/bin/bash
# PreToolUse:Edit|Write Hook: 민감한 파일 수정 차단
# .env, .pem, .key, credentials 등 민감 파일 보호

INPUT=$(cat)
FILE_PATH=$(echo "$INPUT" | python3 -c "import sys,json; data=json.load(sys.stdin); print(data.get('tool_input',{}).get('file_path',''))" 2>/dev/null)

if echo "$FILE_PATH" | grep -qE '\.(env|pem|key)$|\.env\.|credentials|secrets|\.secret'; then
  echo "BLOCKED: Sensitive file modification not allowed: $FILE_PATH" >&2
  exit 2
fi

exit 0
