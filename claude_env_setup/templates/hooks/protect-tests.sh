#!/bin/bash
# PreToolUse:Edit|Write Hook: 테스트 파일 삭제/비활성화 차단
# 테스트 파일이 비워지거나 삭제되는 것을 방지합니다.

INPUT=$(cat)
FILE_PATH=$(echo "$INPUT" | python3 -c "import sys,json; data=json.load(sys.stdin); print(data.get('tool_input',{}).get('file_path',''))" 2>/dev/null)

# 테스트 파일인지 확인
if echo "$FILE_PATH" | grep -qE '\.(test|spec)\.(ts|tsx|js|jsx|py)$|test_.*\.py$'; then
  NEW_CONTENT=$(echo "$INPUT" | python3 -c "import sys,json; data=json.load(sys.stdin); print(data.get('tool_input',{}).get('content',''))" 2>/dev/null)
  # 파일이 비워지거나 전체 삭제되는 경우 차단
  if [ -z "$NEW_CONTENT" ] || [ ${#NEW_CONTENT} -lt 10 ]; then
    echo "BLOCKED: Test file deletion or emptying is not allowed: $FILE_PATH" >&2
    exit 2
  fi
fi

exit 0
