#!/bin/bash
# PreToolUse:Read Hook: PDF 파일을 텍스트로 자동 변환
# pdftotext가 설치되어 있으면 PDF를 텍스트로 변환 후 읽기 경로를 대체합니다.

INPUT=$(cat)
FILE_PATH=$(echo "$INPUT" | python3 -c "import sys,json; data=json.load(sys.stdin); print(data.get('tool_input',{}).get('file_path',''))" 2>/dev/null)

if [ -z "$FILE_PATH" ]; then exit 0; fi

if [[ "$FILE_PATH" == *.pdf ]]; then
  if command -v pdftotext >/dev/null 2>&1; then
    TMPFILE=$(mktemp /tmp/claude-pdf-XXXXXX.txt)
    pdftotext "$FILE_PATH" "$TMPFILE" 2>/dev/null
    if [ -s "$TMPFILE" ]; then
      ORIG_SIZE=$(wc -c < "$FILE_PATH")
      TEXT_SIZE=$(wc -c < "$TMPFILE")
      CONTEXT="PDF converted to text. Original: $FILE_PATH (${ORIG_SIZE} bytes -> ${TEXT_SIZE} bytes)"
      python3 -c "
import json
print(json.dumps({
    'hookSpecificOutput': {
        'hookEventName': 'PreToolUse',
        'permissionDecision': 'allow',
        'updatedInput': {'file_path': '$TMPFILE'},
        'additionalContext': '$CONTEXT'
    }
}))
"
      exit 0
    fi
    rm -f "$TMPFILE"
  fi
fi

exit 0
