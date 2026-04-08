#!/bin/bash
# PostToolUse Hook: 파일 편집 후 자동 포맷팅 (언어 감지)
# stdin으로 JSON 입력 받음

INPUT=$(cat)
FILE_PATH=$(echo "$INPUT" | python3 -c "import sys,json; data=json.load(sys.stdin); print(data.get('tool_input',{}).get('file_path',''))" 2>/dev/null)

if [ -z "$FILE_PATH" ] || [ ! -f "$FILE_PATH" ]; then
  exit 0
fi

EXT="${FILE_PATH##*.}"

case "$EXT" in
  py)
    command -v ruff >/dev/null 2>&1 && ruff format "$FILE_PATH" 2>/dev/null
    ;;
  js|ts|jsx|tsx|json|css|scss|html|vue)
    command -v npx >/dev/null 2>&1 && npx prettier --write "$FILE_PATH" 2>/dev/null
    ;;
  go)
    command -v gofmt >/dev/null 2>&1 && gofmt -w "$FILE_PATH" 2>/dev/null
    ;;
  rs)
    command -v rustfmt >/dev/null 2>&1 && rustfmt "$FILE_PATH" 2>/dev/null
    ;;
esac

exit 0
