#!/bin/bash
# SubagentStop Hook: 서브 에이전트 종료 시 로그 기록
# 에이전트 ID와 종료 시간을 기록합니다.

INPUT=$(cat)
AGENT_ID=$(echo "$INPUT" | python3 -c "import sys,json; data=json.load(sys.stdin); print(data.get('agent_id','unknown'))" 2>/dev/null)

LOG_DIR=".claude/logs"
mkdir -p "$LOG_DIR"
echo "[$(date '+%Y-%m-%d %H:%M:%S')] SubagentStop: $AGENT_ID" >> "$LOG_DIR/subagents.log"

exit 0
