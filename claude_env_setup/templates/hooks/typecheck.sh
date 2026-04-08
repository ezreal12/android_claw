#!/bin/bash
# PostToolUse:Edit|Write Hook: 파일 수정 후 타입 체크 실행
# TypeScript는 tsc, Python은 pyright/mypy를 사용합니다.

INPUT=$(cat)
FILE_PATH=$(echo "$INPUT" | python3 -c "import sys,json; data=json.load(sys.stdin); print(data.get('tool_input',{}).get('file_path',''))" 2>/dev/null)

if [ -z "$FILE_PATH" ] || [ ! -f "$FILE_PATH" ]; then exit 0; fi

EXT="${FILE_PATH##*.}"

case "$EXT" in
  ts|tsx)
    if command -v npx >/dev/null 2>&1 && [ -f "tsconfig.json" ]; then
      npx tsc --noEmit 2>&1 | head -20 || true
    fi
    ;;
  py)
    if command -v pyright >/dev/null 2>&1; then
      pyright "$FILE_PATH" 2>&1 | tail -5 || true
    elif command -v mypy >/dev/null 2>&1; then
      mypy "$FILE_PATH" --no-error-summary 2>&1 | tail -5 || true
    fi
    ;;
esac

exit 0
