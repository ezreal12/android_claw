#!/bin/bash
# PreToolUse:Bash Hook: git --no-verify 플래그 사용 차단
# Git hook을 우회하는 것을 방지합니다.

INPUT=$(cat)
COMMAND=$(echo "$INPUT" | python3 -c "import sys,json; data=json.load(sys.stdin); print(data.get('tool_input',{}).get('command',''))" 2>/dev/null)

if echo "$COMMAND" | grep -qE '\bgit\b.*--no-verify'; then
  echo "BLOCKED: --no-verify flag is not allowed. Git hooks must not be bypassed." >&2
  exit 2
fi

exit 0
