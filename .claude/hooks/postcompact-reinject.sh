#!/bin/bash
# PostCompact Hook: 컴팩션 후 컨텍스트 앵커 파일 복원
# .claude/context-anchor.md가 있으면 additionalContext로 재주입합니다.

ANCHOR_FILE=".claude/context-anchor.md"

if [ -f "$ANCHOR_FILE" ]; then
  CONTENT=$(cat "$ANCHOR_FILE" | python3 -c "import sys,json; print(json.dumps(sys.stdin.read()))" 2>/dev/null)
  echo "{\"additionalContext\": \"컴팩션 후 복원된 컨텍스트 앵커:\\n$CONTENT\"}"
fi

exit 0
