# Claude Code 개발 환경 자동 설치 스크립트 (v2 — 하네스 엔지니어링)

어떤 프로젝트에서든 실행하면 최적화된 Claude Code 개발 환경을 자동 구성하는 올인원 스크립트입니다.
하네스 엔지니어링 원칙에 기반하여 설계되었으며, 사용할수록 프로젝트에 최적화되는 자가진화 하네스를 제공합니다.

## 빠른 시작

```bash
# 프로젝트 디렉토리에서 실행
bash /path/to/setup-claude-env.sh
```

실행 시 Tavily API 키를 대화형으로 입력받습니다. 키가 없으면 Enter로 스킵 가능합니다.
기존 환경 위에 재실행하면 백업 후 덮어쓰기됩니다.

## 설치되는 항목

### CLAUDE.md (~80줄 라우터)
기존 CLAUDE.md를 백업 후 새 버전으로 교체합니다.
상세 규칙은 `.claude/rules/`로 분리되어 있으며, CLAUDE.md는 각 규칙 파일로의 라우터 역할을 합니다.

포함 내용:
- 프로젝트 소개 및 명령어
- 규칙 파일 참조 지시 (IMPORTANT/MUST 키워드)
- 실수 축적 시스템 (.learnings/) 안내
- 세션 종료 시 정리 규칙

### .claude/rules/ (10개 파일)

**always-loaded/** (항상 로딩 — 8개):
| 파일 | 내용 |
|------|------|
| `skills-workflow.md` | 스킬 탐색 필수 규칙, 체크리스트, 업무 단계 변화 검토 |
| `skills-scenarios.md` | 시나리오별 스킬 사용 가이드, 스킬 맵 |
| `code-quality.md` | 소스코드 관리(600줄), 디버깅/검증, 데이터 진실성, 로깅 |
| `self-improvement.md` | .learnings/ 축적 규칙, 4단계 승격 워크플로우, /reflection 연동 |
| `security.md` | 위험 명령 금지, 민감 파일 보호, 이중 방어 정책 |
| `core-workflow.md` | TDD 원칙, 프론트엔드 검증 체크리스트, 작업 완료 조건 |
| `web-search.md` | Memory MCP + Tavily 웹 검색 워크플로우 |
| `subagent-rules.md` | 서브에이전트 생성 시 필수 지시사항 |

**conditional/** (파일 패턴 매칭 시 로딩 — 2개):
| 파일 | 매칭 패턴 | 내용 |
|------|----------|------|
| `frontend.md` | `*.tsx,*.jsx,*.vue,*.html,*.css,*.scss` | devtools-mcp-testing 필수 사용 |
| `backend-python.md` | `*.py` | ruff 포맷팅, pytest, 타입 힌트 |

### Hooks (20개)

**방어 계층 (PreToolUse):**
| Hook | Matcher | 동작 |
|------|---------|------|
| `bash-safety-guard.sh` | Bash | rm -rf, sudo, force push 등 12+ 위험 패턴 차단 |
| `block-no-verify.sh` | Bash | --no-verify 플래그 차단 |
| `branch-guard.sh` | Bash | main/master 직접 commit/push 경고 |
| `pre-commit-check.sh` | Bash | commit 전 diff/test 리마인더 |
| `git-push-confirm.sh` | Bash | push 전 확인 리마인더 |
| `protect-sensitive-files.sh` | Edit\|Write | .env/.pem/.key/credentials 수정 차단 |
| `protect-tests.sh` | Edit\|Write | 테스트 파일 삭제/비활성화 차단 |
| `protect-lockfiles.sh` | Edit\|Write | lock 파일 직접 수정 차단 |
| `pdf-to-text.sh` | Read | PDF→텍스트 변환 (토큰 95% 절감) |

**품질 계층 (PostToolUse):**
| Hook | Matcher | 동작 |
|------|---------|------|
| `auto-format.sh` | Edit\|Write | 언어별 자동 포맷팅 (ruff/prettier/gofmt/rustfmt) |
| `typecheck.sh` | Edit\|Write | TypeScript/Python 타입 체크 |
| `lint-on-edit.sh` | Edit\|Write | ESLint/ruff check 자동 실행 |

**검증/알림/컨텍스트:**
| Hook | 이벤트 | 동작 |
|------|--------|------|
| `auto-test.sh` | Stop | 테스트 실행 + 무한루프 방지 |
| `notify.sh` | Notification | OS 자동 감지 알림 (macOS/Linux/Windows) |
| `session-start.sh` | SessionStart | git branch/commit/버전 정보 주입 |
| `session-end-summary.sh` | SessionEnd | 세션 종료 로깅 |
| `prompt-logger.sh` | UserPromptSubmit | 프롬프트 로깅 |
| `subagent-verify.sh` | SubagentStop | 서브에이전트 종료 로깅 |
| `precompact.sh` | PreCompact | 컴팩션 전 보존 지시 |
| `postcompact-reinject.sh` | PostCompact | 컴팩션 후 컨텍스트 재주입 |

### settings.json

```json
{
  "env": {
    "ENABLE_LSP_TOOL": "1",
    "CLAUDE_AUTOCOMPACT_PCT_OVERRIDE": "50",
    "CLAUDE_CODE_NO_FLICKER": "1"
  },
  "permissions": {
    "allow": ["Read", "Glob", "Grep"],
    "deny": ["mcp__tavily__tavily_research", "Read(./.env)", "Read(./.env.*)", "Read(./secrets/)"]
  },
  "hooks": { "10개 이벤트에 20개 hook 매핑" }
}
```

### .claudeignore (범용 16카테고리)
토큰 50-70% 절감. 의존성, 빌드산출물, Lock파일, 바이너리/미디어, 로그/캐시, IDE, OS, IaC, ML, 게임, 모바일 등 모든 프레임워크 대응.

### .learnings/ (실수 축적 시스템 — 5개 파일)

| 파일 | 용도 |
|------|------|
| `README.md` | 사용법 가이드, 승격 워크플로우 |
| `ERRORS.md` | 에러 기록 (ERR-YYYYMMDD-XXX) |
| `LEARNINGS.md` | 학습 기록 (LRN-YYYYMMDD-XXX) |
| `FEATURE_REQUESTS.md` | 개선 요청 (FEAT-YYYYMMDD-XXX) |
| `done-tasks.md` | 작업 이력 |

### MCP 서버 (6개)

| 서버 | API 키 | 용도 |
|------|--------|------|
| **sequential-thinking** | 불필요 | 복잡한 문제 단계별 추론 강화 |
| **context7** | 불필요 | 최신 라이브러리 문서 실시간 주입 |
| **git-mcp** | 불필요 | 구조화된 Git 데이터 접근 |
| **memory** | 불필요 | 지식 그래프 기반 영구 메모리 |
| **chrome-devtools** | 불필요 | 프론트엔드 브라우저 테스트 |
| **tavily** | 필요 | 웹 검색 (대화형 입력) |

### 스킬 (9개)

| 스킬 | 출처 | 용도 |
|------|------|------|
| **strategic-compact** | ECC | 컨텍스트 컴팩션 전략 가이드 |
| **continuous-learning** | ECC | 세션 패턴 자동 추출/영구 저장 |
| **api-design** | ECC | REST/GraphQL/gRPC 설계 원칙 |
| **codebase-onboarding** | ECC | 새 프로젝트 구조 자동 분석 |
| **architecture-decision-records** | ECC | 아키텍처 결정 문서화 |
| **tdd-workflow** | ECC | TDD 프로세스 표준화 |
| **confidence-check** | SuperClaude | 구현 전 5가지 기준 신뢰도 게이트 |
| **reflection** | feiskyer | 세션 분석 → CLAUDE.md 개선 제안 |

## 백업 및 복원

스크립트 실행 시 기존 파일은 자동 백업됩니다:

```
.claude-backup-YYYYMMDD_HHMMSS/
  CLAUDE.md
  rules/
  settings.json
  .claudeignore
  .learnings/
```

복원:
```bash
cp .claude-backup-*/CLAUDE.md .
cp -r .claude-backup-*/rules/ .claude/
cp .claude-backup-*/settings.json .claude/
```

## 사전 요구사항

- Claude Code CLI (`claude` 명령어)
- Node.js / npx
- Git
- (선택) Tavily API 키

## 파일 구조

```
setup-claude-env.sh          # 메인 설치 스크립트
CLAUDE-ENV-SETUP.md          # 이 문서
templates/
  CLAUDE.md                  # ~80줄 라우터
  .claudeignore              # 범용 16카테고리
  rules/
    always-loaded/           # 8개 파일
    conditional/             # 2개 파일
  hooks/                     # 20개 파일
  learnings/                 # 5개 파일
```

## 설치 후 프로젝트에 생성되는 파일

```
<프로젝트>/
  CLAUDE.md                  # 라우터 (~80줄)
  .claudeignore              # 토큰 절감
  .learnings/                # 실수 축적 시스템 (5개 파일)
  .claude/
    rules/
      always-loaded/         # 8개 파일
      conditional/           # 2개 파일
    hooks/                   # 20개 파일
    settings.json            # 환경변수 + 권한 + 20 hooks
    logs/                    # 자동 생성 (prompt/session/subagent 로그)
```
