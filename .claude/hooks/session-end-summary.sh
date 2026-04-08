#!/bin/bash
# SessionEnd Hook: 세션 종료 시 로그 기록

LOG_DIR=".claude/logs"
mkdir -p "$LOG_DIR"
echo "[$(date '+%Y-%m-%d %H:%M:%S')] Session ended" >> "$LOG_DIR/sessions.log"

exit 0
