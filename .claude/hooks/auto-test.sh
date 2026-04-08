#!/bin/bash
# Stop Hook: 작업 완료 시 테스트 자동 실행 (프로젝트 감지)
# 결과를 additionalContext로 주입 (block하지 않음)

INPUT=$(cat)
STOP_ACTIVE=$(echo "$INPUT" | python3 -c "import sys,json; data=json.load(sys.stdin); print(data.get('stop_hook_active', False))" 2>/dev/null)
if [ "$STOP_ACTIVE" = "True" ] || [ "$STOP_ACTIVE" = "true" ]; then
  exit 0
fi

TIMEOUT=60

run_tests() {
  if [ -f "pytest.ini" ] || [ -f "pyproject.toml" ] || [ -f "setup.py" ]; then
    timeout $TIMEOUT python3 -m pytest --tb=short -q 2>&1 | tail -20
  elif [ -f "package.json" ]; then
    if grep -q '"test"' package.json 2>/dev/null; then
      timeout $TIMEOUT npm test -- --watchAll=false 2>&1 | tail -20
    fi
  elif [ -f "go.mod" ]; then
    timeout $TIMEOUT go test ./... 2>&1 | tail -20
  elif [ -f "Cargo.toml" ]; then
    timeout $TIMEOUT cargo test 2>&1 | tail -20
  fi
}

TEST_OUTPUT=$(run_tests 2>&1)

if [ -n "$TEST_OUTPUT" ]; then
  # additionalContext로 테스트 결과 주입
  ESCAPED=$(echo "$TEST_OUTPUT" | python3 -c "import sys,json; print(json.dumps(sys.stdin.read()))" 2>/dev/null)
  echo "{\"additionalContext\": \"테스트 실행 결과:\\n${ESCAPED}\"}"
fi

exit 0
