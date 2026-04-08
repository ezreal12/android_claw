#!/bin/bash
# UserPromptSubmit Hook: 사용자 프롬프트를 로그 파일에 기록
# 프롬프트의 처음 200자를 타임스탬프와 함께 저장합니다.

INPUT=$(cat)
PROMPT=$(echo "$INPUT" | python3 -c "import sys,json; data=json.load(sys.stdin); print(data.get('prompt','')[:200])" 2>/dev/null)

LOG_DIR=".claude/logs"
mkdir -p "$LOG_DIR"
echo "[$(date '+%Y-%m-%d %H:%M:%S')] $PROMPT" >> "$LOG_DIR/prompts.log"

exit 0
