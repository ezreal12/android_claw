## 웹 검색 규칙 (Memory MCP + Tavily)

### 웹 검색 워크플로우

모든 웹 검색은 아래 순서를 반드시 따릅니다:

**Step 1: Memory MCP 우선 확인**
```
1. search_nodes("검색 키워드")로 관련 엔티티 검색
2. 관련 엔티티 있으면 open_nodes(["엔티티명"])로 상세 조회
3. 내용이 충분하면 → 웹 검색 불필요
4. 부족하거나 없으면 → Step 2로 진행
```

**Step 2: Tavily MCP로만 웹 검색**

| 사용 가능 | 사용 금지 |
|----------|---------|
| mcp__tavily__tavily_search | Claude 기본 WebSearch |
| mcp__tavily__tavily_extract | Claude 기본 WebFetch |
| mcp__tavily__tavily_crawl | 기타 모든 검색 도구 |

**Step 3: 결과를 Memory MCP에 즉시 저장**
```
create_entities([{
  "name": "소문자-하이픈-연결-제목",
  "entityType": "knowledge",
  "observations": ["검색 결과 핵심 내용"]
}])

엔티티명 규칙:
  좋은 예: "fastapi-websocket-connection-guide"
  나쁜 예: "search_result", "temp"
```

### 서브 에이전트 웹 검색 규칙

서브 에이전트도 동일한 규칙을 따릅니다:
1. Memory MCP search_nodes()로 먼저 확인
2. 없을 때만 mcp__tavily__ 도구로 검색
3. 검색 완료 즉시 create_entities()로 저장
