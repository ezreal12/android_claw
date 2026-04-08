#!/bin/bash
# PreToolUse:Bash Hook: git push 전 확인 리마인더
# push 명령 감지 시 원격 브랜치 충돌 여부 확인을 상기시킵니다.

INPUT=$(cat)
COMMAND=$(echo "$INPUT" | python3 -c "import sys,json; data=json.load(sys.stdin); print(data.get('tool_input',{}).get('command',''))" 2>/dev/null)

if echo "$COMMAND" | grep -qE '^\s*git\s+push'; then
  echo "{\"additionalContext\": \"Push 전 확인: 원격 브랜치와 충돌 여부를 확인하세요. force push는 금지됩니다.\"}"
fi

exit 0
