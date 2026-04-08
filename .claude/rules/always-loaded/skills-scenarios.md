## 시나리오별 스킬 사용 가이드

### 새 기능 개발 (백엔드)

```
using-superpowers → brainstorming → writing-plans
→ test-driven-development → verification-before-completion
```

### 새 기능 개발 (프론트엔드)

```
using-superpowers → brainstorming → writing-plans
→ devtools-mcp-testing (필수!) → verification-before-completion
```

### 버그 수정 (독립적)

```
dispatching-parallel-agents (각 버그마다 에이전트)
→ systematic-debugging → verification-before-completion
```

### 버그 수정 (의존성 있는)

```
subagent-driven-development (단계별 순차)
→ systematic-debugging → verification-before-completion
```

### 리팩토링

```
using-superpowers → refactoring-workflow
→ test-driven-development → verification-before-completion
```

---

### 스킬 맵 (빠른 참조)

| 상황 | 스킬 |
|------|------|
| 버그 수정 | systematic-debugging, root-cause-tracing |
| 새 기능 설계 | brainstorming → writing-plans |
| TDD | test-driven-development |
| 리팩토링 | refactoring-workflow |
| 프론트엔드 테스트 | devtools-mcp-testing |
| API 설계 | api-design |
| 검증 (사전) | confidence-check |
| 검증 (사후) | verification-before-completion |
| 컨텍스트 관리 | strategic-compact |
| 새 프로젝트 분석 | codebase-onboarding |
| 아키텍처 결정 | architecture-decision-records |

> 이 맵은 빠른 참조용. using-superpowers가 동적 탐색으로 더 정확한 스킬을 찾을 수 있음.
