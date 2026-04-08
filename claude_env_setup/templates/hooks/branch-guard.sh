#!/bin/bash
# PreToolUse:Bash Hook: main/master 브랜치에서 직접 commit/push 경고
# 범용 템플릿이므로 차단하지 않고 경고만 합니다 (exit 1).

INPUT=$(cat)
COMMAND=$(echo "$INPUT" | python3 -c "import sys,json; data=json.load(sys.stdin); print(data.get('tool_input',{}).get('command',''))" 2>/dev/null)

BRANCH=$(git branch --show-current 2>/dev/null)

if [[ "$BRANCH" == "main" || "$BRANCH" == "master" ]]; then
  if echo "$COMMAND" | grep -qE '\bgit\b.*(commit|push)'; then
    echo "WARNING: Direct commit/push on $BRANCH branch detected. Consider using a feature branch." >&2
    exit 1  # 경고만 (차단하지 않음 — 범용 템플릿이므로)
  fi
fi

exit 0
