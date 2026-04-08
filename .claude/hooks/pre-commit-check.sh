#!/bin/bash
# PreToolUse:Bash Hook: git commit 전 확인 리마인더
# commit 명령 감지 시 변경사항 검토, 테스트, debug 코드 제거를 상기시킵니다.

INPUT=$(cat)
COMMAND=$(echo "$INPUT" | python3 -c "import sys,json; data=json.load(sys.stdin); print(data.get('tool_input',{}).get('command',''))" 2>/dev/null)

if echo "$COMMAND" | grep -qE '^\s*git\s+commit'; then
  echo "{\"additionalContext\": \"Commit 전 확인: 1) git diff로 변경사항 검토 2) 테스트 통과 확인 3) debug/console.log 제거 확인\"}"
fi

exit 0
