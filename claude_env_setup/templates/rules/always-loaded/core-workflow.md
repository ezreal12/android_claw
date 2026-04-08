## 핵심 워크플로우 규칙

### 필수 규칙 3가지

**Rule 1**: 모든 작업 전 `using-superpowers` 실행 (스킬 확인 필수)

**Rule 2**: 프로덕션 코드 작성 전 반드시 계획/설계 수행
- 구현 전 전략 수립
- 아키텍처/구조 설계
- 단계별 실행 계획 수립

**Rule 3**: 작업 완료 주장 전 반드시 실제 검증 수행 (증거 필수)
- 테스트 결과, 빌드 성공, UI 스크린샷 등 증거 포함
- 프론트엔드: devtools-mcp-testing 스킬로 검증 필수

### TDD 원칙 (모든 코딩 작업에 적용)

코드 구현 시 테스트 먼저 작성을 기본으로 합니다:
- Red: 실패하는 테스트 먼저 작성
- Green: 테스트를 통과하는 최소 구현
- Refactor: 코드 개선

### 프론트엔드 작업 완료 조건

프론트엔드/UI 기능이 포함된 모든 작업:
1. 코드 수정 완료
2. devtools-mcp-testing 스킬 로드
3. Phase 1-5 워크플로우 실행
4. 검증 체크리스트 통과
5. "작업 완료" 선언

검증 체크리스트:
- Visual Verification: 스크린샷으로 확인
- No JavaScript Errors: 콘솔 에러 없음
- API Calls Correct: 올바른 API 호출
- Data Rendering: 올바른 데이터 표시
- User Flow Complete: 모든 작업 완료
- Production-Ready: 고객에게 바로 제공 가능한 상태

### 작업 완료 시 .learnings/ 기록 (필수)

모든 작업 완료 시 아래 절차를 반드시 수행합니다:

1. **에러가 발생했다면**: `.learnings/ERRORS.md`에 기록 (ERR-YYYYMMDD-XXX 형식)
2. **새로운 학습이 있었다면**: `.learnings/LEARNINGS.md`에 기록 (LRN-YYYYMMDD-XXX 형식)
3. **작업 이력 기록**: `.learnings/done-tasks.md`에 작업 내용, 사용 스킬, 결과 기록
4. **스킬 Gotchas 업데이트**: 사용한 스킬에서 함정을 발견했다면 해당 스킬의 Gotchas 섹션 업데이트
5. (선택) `/reflection`으로 CLAUDE.md 개선점 분석

> 상세 기록 형식은 `.claude/rules/self-improvement.md` 참조
