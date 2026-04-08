#!/bin/bash
# PreToolUse:Edit|Write Hook: 잠금 파일 직접 수정 차단
# package-lock.json, yarn.lock 등은 패키지 매니저 명령으로만 수정해야 합니다.

INPUT=$(cat)
FILE_PATH=$(echo "$INPUT" | python3 -c "import sys,json; data=json.load(sys.stdin); print(data.get('tool_input',{}).get('file_path',''))" 2>/dev/null)

if echo "$FILE_PATH" | grep -qE '(package-lock\.json|pnpm-lock\.yaml|yarn\.lock|Gemfile\.lock|Pipfile\.lock|poetry\.lock|composer\.lock|Cargo\.lock|pubspec\.lock|Podfile\.lock)$'; then
  echo "BLOCKED: Direct modification of lock files is not allowed. Use package manager commands instead." >&2
  exit 2
fi

exit 0
