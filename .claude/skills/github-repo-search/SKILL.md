---
name: github-repo-search
description: Use when searching GitHub repositories, finding open-source projects, researching tech trends, or analyzing competitor repositories. Searches with advanced filters (language, stars, forks, license, user, org) and saves results as markdown files for analysis.
allowed-tools: Read,Write,Bash,Glob
---

# GitHub Repository Search Skill

## Overview

GitHub 레포지토리를 검색하고 결과를 Markdown 파일로 저장하는 CLI 도구입니다. GitHub Search API를 활용하여 언어, 스타, 포크, 라이선스, 사용자, 조직 등 다양한 필터를 적용한 정밀 검색이 가능합니다.

---

## Prerequisites

- **Python**: 3.10 이상
- **GitHub Personal Access Token**: GitHub API 인증용 토큰 필요
- **Dependencies**: pip로 필수 패키지 설치

```bash
pip install -r {baseDir}/scripts/requirements.txt
```

---

## Environment Setup

GitHub 토큰을 설정하는 두 가지 방법:

### 방법 1: 스킬 디렉토리 .env 파일 (권장)

```bash
# {baseDir}/.env 파일 생성
cp {baseDir}/.env_example {baseDir}/.env

# .env 파일 편집
GITHUB_TOKEN=ghp_xxxxxxxxxxxxxxxxxxxx
OUTPUT_DIR=./output
```

### 방법 2: 전역 환경변수

```bash
export GITHUB_TOKEN=ghp_xxxxxxxxxxxxxxxxxxxx
```

**토큰 생성 방법:**
1. https://github.com/settings/tokens 접속
2. "Generate new token (classic)" 클릭
3. `public_repo` 권한 선택
4. 토큰 생성 및 복사

---

## Usage

**기본 사용법:**

```bash
python {baseDir}/scripts/main.py -q "검색어" [옵션...]
```

**주의:** 결과는 `./output` 디렉토리에 Markdown 파일로 저장되며, 실행 후 **절대 경로**가 출력됩니다.

---

## Common Options

| Option | Short | Description | Default |
|--------|-------|-------------|---------|
| `--query` | `-q` | 검색어 (필수) | - |
| `--language` | - | 프로그래밍 언어 필터 | None |
| `--stars-min` | - | 최소 스타 수 | None |
| `--stars-max` | - | 최대 스타 수 | None |
| `--forks-min` | - | 최소 포크 수 | None |
| `--license` | - | 라이선스 필터 (mit, apache-2.0, gpl-3.0 등) | None |
| `--user` | - | 특정 사용자 레포만 검색 | None |
| `--org` | - | 특정 조직 레포만 검색 | None |
| `--topics` | `-t` | 토픽 필터 (쉼표 구분) | None |
| `--created-after` | - | 생성일 이후 (YYYY-MM-DD) | None |
| `--pushed-after` | - | 업데이트일 이후 (YYYY-MM-DD) | None |
| `--sort` | - | 정렬 기준 (stars, forks, updated, best-match) | stars |
| `--order` | - | 정렬 순서 (desc, asc) | desc |
| `--max-results` | `-n` | 최대 결과 수 (1-1000) | 30 |
| `--duplicates` | `-d` | 중복 처리 (skip, overwrite) | skip |

---

## Examples

### 1. 기술 리서치: 인기 Python 머신러닝 라이브러리

```bash
python {baseDir}/scripts/main.py \
  -q "machine learning" \
  --language python \
  --stars-min 5000 \
  --sort stars \
  -n 20
```

### 2. 트렌드 분석: 2024년 이후 생성된 LLM 프로젝트

```bash
python {baseDir}/scripts/main.py \
  -q "LLM" \
  -t artificial-intelligence,llm,gpt \
  --created-after 2024-01-01 \
  --stars-min 100 \
  --sort stars \
  -n 50
```

### 3. 경쟁사 분석: Microsoft의 오픈소스 프로젝트

```bash
python {baseDir}/scripts/main.py \
  -q "" \
  --org microsoft \
  --license mit \
  --stars-min 10000 \
  --sort stars \
  -n 50
```

### 4. 활성 프로젝트: 최근 업데이트된 React 컴포넌트

```bash
python {baseDir}/scripts/main.py \
  -q "react component library" \
  --language typescript \
  --pushed-after 2024-01-01 \
  --stars-min 1000 \
  --sort updated \
  -n 30
```

### 5. 특정 사용자의 프로젝트 조회

```bash
python {baseDir}/scripts/main.py \
  -q "" \
  --user jesseduffield \
  --language go \
  --sort stars
```

### 6. CLI 도구 검색: Rust로 작성된 터미널 도구

```bash
python {baseDir}/scripts/main.py \
  -q "terminal" \
  -t cli,command-line,terminal \
  --language rust \
  --stars-min 500 \
  --sort stars
```

---

## Output Format

검색 결과는 다음과 같은 형식으로 출력됩니다:

```
검색 완료!
  저장 완료: /absolute/path/to/output/search_query_2024-01-15
  파일 목록:
    - /absolute/path/to/output/search_query_2024-01-15/repo1.md
    - /absolute/path/to/output/search_query_2024-01-15/repo2.md
    - /absolute/path/to/output/search_query_2024-01-15/repo3.md
```

**Markdown 파일 구조:**
- 레포지토리 이름, URL
- 설명, 언어, 라이선스
- 스타, 포크, 워처 수
- 생성일, 최근 업데이트일
- 토픽 목록

---

## Error Handling

### GITHUB_TOKEN 미설정

```
GITHUB_TOKEN이 설정되지 않았습니다.
1. {baseDir}/.env 파일에 설정하거나
2. 전역 환경변수로 설정하세요.
토큰 생성: https://github.com/settings/tokens
```

**해결:** `.env` 파일에 `GITHUB_TOKEN=ghp_xxx` 추가

### Rate Limit 초과

```
API rate limit exceeded
```

**해결:** GitHub API는 인증된 요청에 대해 시간당 30회 검색 요청 제한이 있습니다. 잠시 후 다시 시도하세요.

### Network Error

```
네트워크 오류가 발생했습니다.
```

**해결:**
1. 인터넷 연결 확인
2. GitHub API 상태 확인 (https://www.githubstatus.com/)
3. 프록시 설정 확인 (기업 환경)

---

## References

전체 CLI 옵션 상세 설명은 아래 문서를 참조하세요:

- **CLI Options Reference**: [{baseDir}/references/cli_options.md]({baseDir}/references/cli_options.md)
- **GitHub Search API**: https://docs.github.com/en/search-github/searching-on-github/searching-for-repositories
- **GitHub Token Settings**: https://github.com/settings/tokens
