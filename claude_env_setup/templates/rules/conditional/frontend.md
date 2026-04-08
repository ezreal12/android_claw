---
match: "*.tsx,*.jsx,*.vue,*.html,*.css,*.scss"
---
## 프론트엔드 작업 규칙

프론트엔드/UI 파일 작업 시 반드시 적용:

### 필수 스킬: devtools-mcp-testing
- Phase 1-5 워크플로우 실행 필수
- 검증 체크리스트 모두 통과 필수
- 코드 수정만으로는 작업 미완료
- Chrome DevTools MCP로 실제 브라우저 동작 확인 필수
- 스크린샷 증거 수집 필수

### Chrome DevTools MCP 규칙
- UI 상호작용 전 반드시 html/xpath 확인 후 시도
- 타임아웃 값: 최소 5초 이상 (최대 100초)
- 프론트엔드 테스트 우선: curl은 백엔드 단독 검증 시만
- 스크린샷 기반 UI/UX 검증 필수
