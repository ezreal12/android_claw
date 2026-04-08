#!/bin/bash
set -e

# ============================================================
# Claude Code 개발 환경 자동 설치 스크립트 v2
# 하네스 엔지니어링 v2 — 어떤 프로젝트에서든 실행하면
# 최적화된 Claude Code 환경을 구성합니다.
# ============================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
TEMPLATES_DIR="$SCRIPT_DIR/templates"
TIMESTAMP=$(date +%Y%m%d_%H%M%S)
PROJECT_DIR="$(pwd)"

# 색상 정의
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
BLUE='\033[0;34m'
NC='\033[0m'

echo -e "${BLUE}============================================================${NC}"
echo -e "${BLUE}  Claude Code 개발 환경 자동 설치 스크립트 v2${NC}"
echo -e "${BLUE}============================================================${NC}"
echo ""
echo -e "프로젝트 디렉토리: ${GREEN}$PROJECT_DIR${NC}"
echo -e "템플릿 디렉토리:   ${GREEN}$TEMPLATES_DIR${NC}"
echo ""

# ============================================================
# Step 0: 사전 검증
# ============================================================
echo -e "${YELLOW}[Step 0] 사전 검증...${NC}"

if [ ! -d "$TEMPLATES_DIR" ]; then
  echo -e "${RED}오류: templates/ 디렉토리를 찾을 수 없습니다.${NC}"
  echo "이 스크립트는 templates/ 디렉토리와 같은 위치에서 실행해야 합니다."
  exit 1
fi

if ! command -v claude &>/dev/null; then
  echo -e "${RED}오류: claude CLI가 설치되어 있지 않습니다.${NC}"
  exit 1
fi

if ! command -v npx &>/dev/null; then
  echo -e "${RED}오류: npx가 설치되어 있지 않습니다. Node.js를 설치하세요.${NC}"
  exit 1
fi

echo -e "${GREEN}  사전 검증 통과${NC}"

# ============================================================
# Step 1: API 키 입력 (대화형)
# ============================================================
echo ""
echo -e "${YELLOW}[Step 1] API 키 설정...${NC}"

TAVILY_KEY=""
read -p "Tavily API 키를 입력하세요 (없으면 Enter 스킵): " TAVILY_KEY

if [ -z "$TAVILY_KEY" ]; then
  echo -e "${YELLOW}  Tavily API 키 미입력 — Tavily MCP는 설치하지 않습니다.${NC}"
else
  echo -e "${GREEN}  Tavily API 키 설정 완료${NC}"
fi

# ============================================================
# Step 2: 기존 파일 백업
# ============================================================
echo ""
echo -e "${YELLOW}[Step 2] 기존 파일 백업...${NC}"

BACKUP_DIR="$PROJECT_DIR/.claude-backup-$TIMESTAMP"
mkdir -p "$BACKUP_DIR"

# CLAUDE.md 백업
if [ -f "$PROJECT_DIR/CLAUDE.md" ]; then
  cp "$PROJECT_DIR/CLAUDE.md" "$BACKUP_DIR/CLAUDE.md"
  echo -e "  백업: CLAUDE.md → ${BACKUP_DIR}/CLAUDE.md"
fi

# .claude/rules/ 백업
if [ -d "$PROJECT_DIR/.claude/rules" ]; then
  cp -r "$PROJECT_DIR/.claude/rules" "$BACKUP_DIR/rules"
  echo -e "  백업: .claude/rules/ → ${BACKUP_DIR}/rules/"
fi

# .claude/settings.json 백업
if [ -f "$PROJECT_DIR/.claude/settings.json" ]; then
  cp "$PROJECT_DIR/.claude/settings.json" "$BACKUP_DIR/settings.json"
  echo -e "  백업: .claude/settings.json → ${BACKUP_DIR}/settings.json"
fi

# .memory/memory.jsonl 백업
if [ -f "$PROJECT_DIR/.memory/memory.jsonl" ]; then
  mkdir -p "$BACKUP_DIR/.memory"
  cp "$PROJECT_DIR/.memory/memory.jsonl" "$BACKUP_DIR/.memory/memory.jsonl"
  echo -e "  백업: .memory/memory.jsonl → ${BACKUP_DIR}/.memory/memory.jsonl"
fi

# .learnings/ 백업
if [ -d "$PROJECT_DIR/.learnings" ]; then
  cp -r "$PROJECT_DIR/.learnings" "$BACKUP_DIR/.learnings"
  echo -e "  백업: .learnings/ → ${BACKUP_DIR}/.learnings/"
fi

echo -e "${GREEN}  백업 완료: $BACKUP_DIR${NC}"

# ============================================================
# Step 3: CLAUDE.md 설치
# ============================================================
echo ""
echo -e "${YELLOW}[Step 3] CLAUDE.md 설치...${NC}"

cp "$TEMPLATES_DIR/CLAUDE.md" "$PROJECT_DIR/CLAUDE.md"
echo -e "${GREEN}  CLAUDE.md 설치 완료${NC}"

# ============================================================
# Step 4: .claude/rules/ 설치 (10개: always-loaded 8 + conditional 2)
# ============================================================
echo ""
echo -e "${YELLOW}[Step 4] .claude/rules/ 설치...${NC}"

mkdir -p "$PROJECT_DIR/.claude/rules/always-loaded"
mkdir -p "$PROJECT_DIR/.claude/rules/conditional"

# always-loaded 규칙 복사
ALWAYS_COUNT=0
for f in "$TEMPLATES_DIR/rules/always-loaded/"*.md; do
  if [ -f "$f" ]; then
    cp "$f" "$PROJECT_DIR/.claude/rules/always-loaded/"
    echo -e "  설치: rules/always-loaded/$(basename "$f")"
    ALWAYS_COUNT=$((ALWAYS_COUNT + 1))
  fi
done

# conditional 규칙 복사
COND_COUNT=0
for f in "$TEMPLATES_DIR/rules/conditional/"*.md; do
  if [ -f "$f" ]; then
    cp "$f" "$PROJECT_DIR/.claude/rules/conditional/"
    echo -e "  설치: rules/conditional/$(basename "$f")"
    COND_COUNT=$((COND_COUNT + 1))
  fi
done

echo -e "${GREEN}  rules/ 설치 완료 (always-loaded ${ALWAYS_COUNT}개 + conditional ${COND_COUNT}개 = 총 $((ALWAYS_COUNT + COND_COUNT))개)${NC}"

# ============================================================
# Step 5: Hooks 설치 (20개)
# ============================================================
echo ""
echo -e "${YELLOW}[Step 5] Hooks 설치...${NC}"

HOOKS_DIR="$PROJECT_DIR/.claude/hooks"
mkdir -p "$HOOKS_DIR"

HOOKS_COUNT=0
for f in "$TEMPLATES_DIR/hooks/"*.sh; do
  if [ -f "$f" ]; then
    cp "$f" "$HOOKS_DIR/"
    chmod +x "$HOOKS_DIR/$(basename "$f")"
    echo -e "  설치: hooks/$(basename "$f")"
    HOOKS_COUNT=$((HOOKS_COUNT + 1))
  fi
done

echo -e "${GREEN}  Hooks 설치 완료 (${HOOKS_COUNT}개)${NC}"

# ============================================================
# Step 6: settings.json 생성 (전면 재작성)
# ============================================================
echo ""
echo -e "${YELLOW}[Step 6] settings.json 생성...${NC}"

cat > "$PROJECT_DIR/.claude/settings.json" << 'SETTINGS_EOF'
{
  "env": {
    "ENABLE_LSP_TOOL": "1",
    "CLAUDE_AUTOCOMPACT_PCT_OVERRIDE": "50",
    "CLAUDE_CODE_NO_FLICKER": "1"
  },
  "permissions": {
    "allow": ["Read", "Glob", "Grep"],
    "deny": [
      "mcp__tavily__tavily_research",
      "Read(./.env)",
      "Read(./.env.*)",
      "Read(./secrets/)"
    ]
  },
  "hooks": {
    "PreToolUse": [
      {
        "matcher": "mcp__tavily__tavily_research",
        "hooks": [
          {
            "type": "command",
            "command": "echo 'BLOCKED: tavily_research is disabled. Use tavily_search instead.' && exit 2"
          }
        ]
      },
      {
        "matcher": "Bash",
        "hooks": [
          {"type": "command", "command": "cat | .claude/hooks/bash-safety-guard.sh"},
          {"type": "command", "command": "cat | .claude/hooks/block-no-verify.sh"},
          {"type": "command", "command": "cat | .claude/hooks/branch-guard.sh"},
          {"type": "command", "command": "cat | .claude/hooks/pre-commit-check.sh"},
          {"type": "command", "command": "cat | .claude/hooks/git-push-confirm.sh"}
        ]
      },
      {
        "matcher": "Edit|Write",
        "hooks": [
          {"type": "command", "command": "cat | .claude/hooks/protect-sensitive-files.sh"},
          {"type": "command", "command": "cat | .claude/hooks/protect-tests.sh"},
          {"type": "command", "command": "cat | .claude/hooks/protect-lockfiles.sh"}
        ]
      },
      {
        "matcher": "Read",
        "hooks": [
          {"type": "command", "command": "cat | .claude/hooks/pdf-to-text.sh"}
        ]
      }
    ],
    "PostToolUse": [
      {
        "matcher": "Edit|Write",
        "hooks": [
          {"type": "command", "command": "cat | .claude/hooks/auto-format.sh"},
          {"type": "command", "command": "cat | .claude/hooks/typecheck.sh"},
          {"type": "command", "command": "cat | .claude/hooks/lint-on-edit.sh"}
        ]
      }
    ],
    "Stop": [
      {
        "hooks": [
          {"type": "command", "command": ".claude/hooks/auto-test.sh"}
        ]
      }
    ],
    "Notification": [
      {
        "hooks": [
          {"type": "command", "command": ".claude/hooks/notify.sh"}
        ]
      }
    ],
    "SessionStart": [
      {
        "hooks": [
          {"type": "command", "command": ".claude/hooks/session-start.sh"}
        ]
      }
    ],
    "SessionEnd": [
      {
        "hooks": [
          {"type": "command", "command": ".claude/hooks/session-end-summary.sh"}
        ]
      }
    ],
    "UserPromptSubmit": [
      {
        "hooks": [
          {"type": "command", "command": "cat | .claude/hooks/prompt-logger.sh"}
        ]
      }
    ],
    "SubagentStop": [
      {
        "hooks": [
          {"type": "command", "command": "cat | .claude/hooks/subagent-verify.sh"}
        ]
      }
    ],
    "PreCompact": [
      {
        "hooks": [
          {"type": "command", "command": ".claude/hooks/precompact.sh"}
        ]
      }
    ],
    "PostCompact": [
      {
        "hooks": [
          {"type": "command", "command": ".claude/hooks/postcompact-reinject.sh"}
        ]
      }
    ]
  }
}
SETTINGS_EOF

echo -e "${GREEN}  settings.json 생성 완료${NC}"

# ============================================================
# Step 7: MCP 서버 설치 (6개 — 변경 없음)
# ============================================================
echo ""
echo -e "${YELLOW}[Step 7] MCP 서버 설치...${NC}"

# MCP 설치 함수: local scope에서 remove → add (실패 시 스크립트 중단)
install_mcp_stdio() {
  local name="$1"
  shift
  echo -e "  설치 중: ${name}..."
  claude mcp remove "$name" -s local 2>/dev/null || true
  claude mcp add "$name" -s local -- "$@"
  echo -e "${GREEN}  ${name} 설치 완료${NC}"
}

# 기존 serena MCP 제거 (local scope)
claude mcp remove serena -s local 2>/dev/null || true
echo -e "  기존 serena MCP 제거됨"

# API 키 불필요 MCP 서버
install_mcp_stdio "sequential-thinking" npx -y @modelcontextprotocol/server-sequential-thinking
install_mcp_stdio "context7" npx -y @upstash/context7-mcp@latest
install_mcp_stdio "git-mcp" npx -y @cyanheads/git-mcp-server
# Memory MCP (프로젝트 로컬 저장소 사용)
MEMORY_DIR="$PROJECT_DIR/.memory"
mkdir -p "$MEMORY_DIR"
echo -e "  설치 중: memory..."
claude mcp remove memory -s local 2>/dev/null || true
claude mcp add memory -s local -e MEMORY_FILE_PATH="$PROJECT_DIR/.memory/memory.jsonl" -- npx -y @modelcontextprotocol/server-memory
echo -e "${GREEN}  memory 설치 완료 (저장: $MEMORY_DIR/memory.jsonl)${NC}"

# 기존 npx 캐시 메모리 마이그레이션 (구버전 → 신버전 전환 시)
if [ ! -f "$MEMORY_DIR/memory.jsonl" ]; then
  NPX_MEMORY=$(find "$HOME/.npm/_npx" -path "*/server-memory/dist/memory.jsonl" 2>/dev/null | head -1)
  if [ -n "$NPX_MEMORY" ] && [ -f "$NPX_MEMORY" ]; then
    cp "$NPX_MEMORY" "$MEMORY_DIR/memory.jsonl"
    echo -e "${GREEN}  기존 메모리 데이터 마이그레이션 완료${NC}"
  fi
fi
install_mcp_stdio "chrome-devtools" npx chrome-devtools-mcp@latest

# Tavily (API 키 필요)
if [ -n "$TAVILY_KEY" ]; then
  echo -e "  설치 중: tavily..."
  claude mcp remove tavily -s local 2>/dev/null || true
  claude mcp add tavily -s local --transport http "https://mcp.tavily.com/mcp/?tavilyApiKey=${TAVILY_KEY}"
  echo -e "${GREEN}  tavily 설치 완료${NC}"
fi

echo -e "${GREEN}  MCP 서버 설치 완료${NC}"

# ============================================================
# Step 8: 스킬 설치 (ECC + confidence-check + reflection)
# ============================================================
echo ""
echo -e "${YELLOW}[Step 8] 스킬 설치...${NC}"

SKILLS_DIR="$HOME/.claude/skills"
mkdir -p "$SKILLS_DIR"

# --- 8-1: ECC (Everything Claude Code) 스킬 설치 ---
ECC_TEMP="/tmp/ecc-skills-$TIMESTAMP"
echo -e "  ECC 스킬 다운로드 중..."
if git clone --depth 1 https://github.com/affaan-m/everything-claude-code.git "$ECC_TEMP" 2>/dev/null; then

  SKILLS_TO_INSTALL=(
    "strategic-compact"
    "continuous-learning"
    "api-design"
    "codebase-onboarding"
    "architecture-decision-records"
    "tdd-workflow"
  )

  # ECC 레포에서 스킬 디렉토리 탐색 (여러 가능한 경로)
  for skill in "${SKILLS_TO_INSTALL[@]}"; do
    FOUND=false
    for search_dir in "$ECC_TEMP/skills" "$ECC_TEMP/.claude/skills" "$ECC_TEMP/claude-skills" "$ECC_TEMP"; do
      if [ -d "$search_dir/$skill" ]; then
        cp -r "$search_dir/$skill" "$SKILLS_DIR/$skill"
        echo -e "${GREEN}    설치: $skill${NC}"
        FOUND=true
        break
      fi
    done
    # find로 재검색
    if [ "$FOUND" = false ]; then
      SKILL_PATH=$(find "$ECC_TEMP" -type d -name "$skill" 2>/dev/null | head -1)
      if [ -n "$SKILL_PATH" ]; then
        cp -r "$SKILL_PATH" "$SKILLS_DIR/$skill"
        echo -e "${GREEN}    설치: $skill (경로: $SKILL_PATH)${NC}"
      else
        echo -e "${YELLOW}    미발견: $skill (수동 설치 필요)${NC}"
      fi
    fi
  done

  rm -rf "$ECC_TEMP"
else
  echo -e "${YELLOW}  ECC 레포 클론 실패. 수동 설치가 필요합니다.${NC}"
  echo -e "${YELLOW}  URL: https://github.com/affaan-m/everything-claude-code${NC}"
fi

# --- 8-2: Confidence Check (SuperClaude Framework에서 추출) ---
echo -e "  confidence-check 설치 중..."
CONF_TEMP="/tmp/confidence-check-$TIMESTAMP"
mkdir -p "$SKILLS_DIR/confidence-check"
if git clone --depth 1 --filter=blob:none --sparse https://github.com/SuperClaude-Org/SuperClaude_Framework.git "$CONF_TEMP" 2>/dev/null; then
  cd "$CONF_TEMP"
  git sparse-checkout set .claude/skills/confidence-check 2>/dev/null
  if [ -f ".claude/skills/confidence-check/SKILL.md" ]; then
    cp -r .claude/skills/confidence-check/* "$SKILLS_DIR/confidence-check/"
    echo -e "${GREEN}    설치: confidence-check${NC}"
  else
    # sparse-checkout 실패 시 전체에서 찾기
    cd /tmp
    rm -rf "$CONF_TEMP"
    git clone --depth 1 https://github.com/SuperClaude-Org/SuperClaude_Framework.git "$CONF_TEMP" 2>/dev/null
    SKILL_FILE=$(find "$CONF_TEMP" -path "*/confidence-check/SKILL.md" 2>/dev/null | head -1)
    if [ -n "$SKILL_FILE" ]; then
      cp -r "$(dirname "$SKILL_FILE")/"* "$SKILLS_DIR/confidence-check/"
      echo -e "${GREEN}    설치: confidence-check${NC}"
    else
      echo -e "${YELLOW}    confidence-check SKILL.md 미발견${NC}"
    fi
  fi
  cd "$PROJECT_DIR"
  rm -rf "$CONF_TEMP"
else
  # 직접 SKILL.md 내용을 인라인으로 생성
  cat > "$SKILLS_DIR/confidence-check/SKILL.md" << 'CONFIDENCE_EOF'
# Confidence Check Skill

Use before starting any implementation to verify readiness.

## 5-Point Evaluation

1. **Duplicate Check** (25%): No similar implementation exists
2. **Architecture Compliance** (25%): Uses existing tech stack
3. **Documentation Verified** (20%): Official docs reviewed
4. **OSS References** (15%): Working implementation found
5. **Root Cause Identified** (15%): Problem clearly understood

## Scoring

- Total >= 0.90: Proceed with implementation
- Total >= 0.70: Present alternatives, ask questions
- Total < 0.70: STOP - Request more context

## Output Format

```
Confidence Checks:
  [x] No duplicate implementations found
  [x] Uses existing tech stack
  [x] Official documentation verified
  [x] Working OSS implementation found
  [x] Root cause identified
  Confidence: X.XX (XX%) - [Proceed/Caution/Stop]
```
CONFIDENCE_EOF
  echo -e "${GREEN}    설치: confidence-check (인라인 생성)${NC}"
fi

# --- 8-3: Reflection 스킬 (feiskyer 레포에서 추출) ---
echo -e "  reflection 설치 중..."
REFL_TEMP="/tmp/reflection-skill-$TIMESTAMP"
mkdir -p "$SKILLS_DIR/reflection"
REFLECTION_INSTALLED=false

if git clone --depth 1 https://github.com/feiskyer/claude-code-settings.git "$REFL_TEMP" 2>/dev/null; then
  # feiskyer 레포에서 reflection 스킬 탐색
  REFL_SKILL=$(find "$REFL_TEMP" -type d -name "reflection" 2>/dev/null | head -1)
  if [ -n "$REFL_SKILL" ] && [ -f "$REFL_SKILL/SKILL.md" ]; then
    cp -r "$REFL_SKILL/"* "$SKILLS_DIR/reflection/"
    echo -e "${GREEN}    설치: reflection (feiskyer 레포)${NC}"
    REFLECTION_INSTALLED=true
  fi
  rm -rf "$REFL_TEMP"
fi

# feiskyer 레포에서 못 찾으면 인라인 생성
if [ "$REFLECTION_INSTALLED" = false ]; then
  cat > "$SKILLS_DIR/reflection/SKILL.md" << 'REFLECTION_EOF'
# Reflection Skill

Analyzes chat history to identify and implement CLAUDE.md improvements.

## Usage
- `/reflection` — Basic session analysis
- `/reflection deep` — Comprehensive analysis covering problems solved, patterns, user preferences, system understanding, and knowledge gaps

## Process
1. Review the current session's conversation history
2. Identify patterns: repeated mistakes, successful approaches, user preferences
3. Suggest specific CLAUDE.md or .claude/rules/ improvements
4. Present changes for user approval before applying

## Output Format
- **Discovered Patterns**: What was learned
- **Suggested Rules**: Concrete rules to add
- **Target File**: Where each rule should go (CLAUDE.md, rules/, or SKILL.md Gotchas)
REFLECTION_EOF
  echo -e "${GREEN}    설치: reflection (인라인 생성)${NC}"
fi

echo -e "${GREEN}  스킬 설치 완료${NC}"

# ============================================================
# Step 9: .claudeignore + .learnings/ 설치
# ============================================================
echo ""
echo -e "${YELLOW}[Step 9] .claudeignore + .learnings/ 설치...${NC}"

# .claudeignore 설치
if [ -f "$TEMPLATES_DIR/.claudeignore" ]; then
  cp "$TEMPLATES_DIR/.claudeignore" "$PROJECT_DIR/.claudeignore"
  echo -e "  설치: .claudeignore"
else
  echo -e "${YELLOW}  .claudeignore 템플릿 미발견 — 건너뜀${NC}"
fi

# .learnings/ 설치 (기존 내용은 보존)
LEARNINGS_DIR="$PROJECT_DIR/.learnings"
mkdir -p "$LEARNINGS_DIR"
LEARNINGS_COUNT=0

for f in "$TEMPLATES_DIR/learnings/"*.md; do
  if [ -f "$f" ]; then
    BASENAME=$(basename "$f")
    if [ ! -f "$LEARNINGS_DIR/$BASENAME" ] || [ "$BASENAME" = "README.md" ]; then
      cp "$f" "$LEARNINGS_DIR/$BASENAME"
      echo -e "  설치: .learnings/$BASENAME"
      LEARNINGS_COUNT=$((LEARNINGS_COUNT + 1))
    else
      echo -e "  보존: .learnings/$BASENAME (기존 데이터 유지)"
    fi
  fi
done

echo -e "${GREEN}  .claudeignore + .learnings/ 설치 완료 (learnings ${LEARNINGS_COUNT}개 설치)${NC}"

# ============================================================
# Step 10: 설치 결과 요약
# ============================================================
echo ""
echo -e "${BLUE}============================================================${NC}"
echo -e "${BLUE}  설치 완료!${NC}"
echo -e "${BLUE}============================================================${NC}"
echo ""
echo -e "  ${GREEN}CLAUDE.md${NC}            → 라우터 (~80줄)"
echo -e "  ${GREEN}rules/ (${ALWAYS_COUNT}+${COND_COUNT}=$((ALWAYS_COUNT + COND_COUNT))개)${NC}       → always-loaded ${ALWAYS_COUNT}개 + conditional ${COND_COUNT}개"
echo -e "  ${GREEN}hooks/ (${HOOKS_COUNT}개)${NC}        → 방어/품질/검증/알림/컨텍스트/로깅"
echo -e "  ${GREEN}settings.json${NC}        → 20 hooks + NO_FLICKER + permissions.deny"
echo -e "  ${GREEN}MCP 서버 (6개)${NC}       → sequential-thinking, context7, git, memory, chrome-devtools, tavily"
echo -e "  ${GREEN}스킬 (9개)${NC}           → strategic-compact, continuous-learning, api-design 등 + reflection"
echo -e "  ${GREEN}.claudeignore${NC}         → 범용 16카테고리"
echo -e "  ${GREEN}.learnings/ (5개)${NC}     → 실수 축적 시스템"
echo ""
echo -e "  ${YELLOW}백업 위치${NC}: $BACKUP_DIR"
echo -e "  ${YELLOW}복원 방법${NC}: cp -r $BACKUP_DIR/* $PROJECT_DIR/ (필요 시)"
echo ""
echo -e "${GREEN}Claude Code를 재시작하면 새 환경이 적용됩니다.${NC}"
