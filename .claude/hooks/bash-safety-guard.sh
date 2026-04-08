#!/bin/bash
# PreToolUse:Bash Hook: 위험한 명령어 패턴 차단
# 12+ 위험 패턴을 감지하여 실행을 블로킹합니다.

INPUT=$(cat)
COMMAND=$(echo "$INPUT" | python3 -c "import sys,json; data=json.load(sys.stdin); print(data.get('tool_input',{}).get('command',''))" 2>/dev/null)

if [ -z "$COMMAND" ]; then exit 0; fi

# 위험 패턴 목록
PATTERNS=(
  'rm\s+.*-[rf]'
  'rm\s+-[rf]'
  '\bsudo\b'
  '\bdoas\b'
  'chmod\s+777'
  'mkfs\b'
  'dd\s+.*of=/'
  '>\s*/etc/'
  '(curl|wget).*\|\s*(bash|sh|zsh)'
  '\bgit\b.*\bpush\b.*(-f\b|--force)'
  'truncate\b'
  ':>\s'
)

for pattern in "${PATTERNS[@]}"; do
  if echo "$COMMAND" | grep -qE "$pattern"; then
    echo "BLOCKED: Dangerous command pattern detected: $COMMAND" >&2
    exit 2
  fi
done

exit 0
