#!/bin/bash
# Notification Hook: 사용자 주의가 필요할 때 OS별 알림
# OS를 자동 감지하여 적절한 알림 방식을 사용합니다.

MSG="Claude Code needs your attention"

if [[ "$OSTYPE" == "darwin"* ]]; then
  osascript -e "display notification \"$MSG\" with title \"Claude Code\"" 2>/dev/null
  afplay /System/Library/Sounds/Glass.aiff 2>/dev/null &
elif command -v notify-send >/dev/null 2>&1; then
  notify-send "Claude Code" "$MSG" 2>/dev/null
elif command -v powershell.exe >/dev/null 2>&1; then
  powershell.exe -c "[console]::beep(800,200)" 2>/dev/null
fi

exit 0
