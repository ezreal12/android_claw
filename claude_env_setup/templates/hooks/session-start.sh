#!/bin/bash
# SessionStart Hook: 세션 시작 시 프로젝트 환경 정보 수집
# 브랜치, 마지막 커밋, Node/Python 버전 등을 additionalContext로 제공

BRANCH=$(git branch --show-current 2>/dev/null || echo "unknown")
LAST_COMMIT=$(git log --oneline -1 2>/dev/null || echo "no commits")
NODE_VER=$(node -v 2>/dev/null || echo "N/A")
PYTHON_VER=$(python3 --version 2>/dev/null | awk '{print $2}' || echo "N/A")

echo "{\"hookSpecificOutput\":{\"hookEventName\":\"SessionStart\",\"additionalContext\":\"Branch: $BRANCH | Last commit: $LAST_COMMIT | Node: $NODE_VER | Python: $PYTHON_VER\"}}"

exit 0
