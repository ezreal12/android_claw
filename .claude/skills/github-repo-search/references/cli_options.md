# CLI Options Reference

GitHub Repository Search CLI Tool의 전체 명령줄 옵션 레퍼런스 문서입니다.

---

## Overview

`github-repo-search`는 GitHub Search API를 활용하여 레포지토리를 검색하고 결과를 Markdown 파일로 저장하는 CLI 도구입니다. 다양한 필터 옵션을 통해 원하는 조건에 맞는 레포지토리를 정밀하게 검색할 수 있습니다.

**기본 사용법:**
```bash
python scripts/main.py -q "검색어" [옵션...]
```

---

## All CLI Options Table

| Option | Short | Type | Default | Description | GitHub API Mapping |
|--------|-------|------|---------|-------------|-------------------|
| `--query` | `-q` | string | (필수) | 검색어 | 기본 검색 쿼리 |
| `--search-in` | `-s` | string | `name,description,readme` | 검색 범위 | `in:name`, `in:description`, `in:readme` |
| `--stars-min` | - | int | None | 최소 스타 수 | `stars:>=VALUE` |
| `--stars-max` | - | int | None | 최대 스타 수 | `stars:<=VALUE` |
| `--forks-min` | - | int | None | 최소 포크 수 | `forks:>=VALUE` |
| `--forks-max` | - | int | None | 최대 포크 수 | `forks:<=VALUE` |
| `--language` | - | string | None | 프로그래밍 언어 | `language:LANG` |
| `--license` | - | string | None | 라이선스 종류 | `license:LICENSE` |
| `--user` | - | string | None | 사용자 필터 | `user:USERNAME` |
| `--org` | - | string | None | 조직 필터 | `org:ORGNAME` |
| `--created-after` | - | date | None | 생성일 이후 | `created:>=DATE` |
| `--created-before` | - | date | None | 생성일 이전 | `created:<=DATE` |
| `--pushed-after` | - | date | None | 업데이트일 이후 | `pushed:>=DATE` |
| `--pushed-before` | - | date | None | 업데이트일 이전 | `pushed:<=DATE` |
| `--topics` | `-t` | string | None | 토픽 필터 (쉼표 구분) | `topic:TOPIC` |
| `--sort` | - | string | `stars` | 정렬 기준 | API sort 파라미터 |
| `--order` | - | string | `desc` | 정렬 순서 | API order 파라미터 |
| `--max-results` | `-n` | int | `30` | 최대 결과 수 | API per_page/pagination |
| `--duplicates` | `-d` | string | `skip` | 중복 처리 방식 | (로컬 처리) |

---

## Options by Category

### 1. Search Options (검색 옵션)

#### `-q, --query` (필수)
검색어를 지정합니다. 공백이 포함된 검색어는 따옴표로 감싸야 합니다.

```bash
# 단일 단어
python scripts/main.py -q "kubernetes"

# 여러 단어
python scripts/main.py -q "machine learning framework"

# 특정 문구 검색
python scripts/main.py -q "\"web framework\""
```

**GitHub API 매핑:** 기본 검색 쿼리로 전달됩니다.

---

#### `-s, --search-in`
검색할 범위를 지정합니다. 쉼표로 구분하여 여러 범위를 지정할 수 있습니다.

| 값 | 설명 |
|----|------|
| `name` | 레포지토리 이름에서 검색 |
| `description` | 설명에서 검색 |
| `readme` | README 파일에서 검색 |
| `topics` | 토픽에서 검색 |

```bash
# 이름과 설명에서만 검색
python scripts/main.py -q "react" -s name,description

# README에서만 검색
python scripts/main.py -q "installation guide" -s readme

# 토픽에서만 검색
python scripts/main.py -q "cli" -s topics
```

**기본값:** `name,description,readme`

**GitHub API 매핑:** `in:name`, `in:description`, `in:readme`, `in:topics`

---

### 2. Filter Options (필터 옵션)

#### `--stars-min`, `--stars-max`
스타 수로 필터링합니다.

```bash
# 1000개 이상 스타
python scripts/main.py -q "python" --stars-min 1000

# 100-500개 스타 범위
python scripts/main.py -q "python" --stars-min 100 --stars-max 500

# 10000개 이상 스타 (인기 레포만)
python scripts/main.py -q "javascript" --stars-min 10000
```

**GitHub API 매핑:**
- `--stars-min 100` -> `stars:>=100`
- `--stars-max 500` -> `stars:<=500`
- 둘 다 지정 시: `stars:100..500`

---

#### `--forks-min`, `--forks-max`
포크 수로 필터링합니다.

```bash
# 100개 이상 포크
python scripts/main.py -q "api" --forks-min 100

# 50-200개 포크 범위
python scripts/main.py -q "template" --forks-min 50 --forks-max 200
```

**GitHub API 매핑:**
- `--forks-min 100` -> `forks:>=100`
- `--forks-max 200` -> `forks:<=200`

---

#### `--language`
프로그래밍 언어로 필터링합니다. 대소문자 구분 없음.

```bash
# Python 레포만
python scripts/main.py -q "web framework" --language python

# TypeScript 레포만
python scripts/main.py -q "react" --language typescript

# Rust 레포만
python scripts/main.py -q "cli tool" --language rust
```

**일반적인 언어 값:**
- `python`, `javascript`, `typescript`, `java`, `go`, `rust`, `c`, `cpp`, `csharp`, `ruby`, `php`, `swift`, `kotlin`

**GitHub API 매핑:** `language:LANG`

---

#### `--license`
라이선스로 필터링합니다.

```bash
# MIT 라이선스만
python scripts/main.py -q "library" --license mit

# Apache 2.0 라이선스만
python scripts/main.py -q "framework" --license apache-2.0

# GPL 3.0 라이선스만
python scripts/main.py -q "tool" --license gpl-3.0
```

**일반적인 라이선스 값:**
- `mit` - MIT License
- `apache-2.0` - Apache License 2.0
- `gpl-3.0` - GNU General Public License v3.0
- `bsd-3-clause` - BSD 3-Clause License
- `mpl-2.0` - Mozilla Public License 2.0
- `lgpl-2.1` - GNU Lesser General Public License v2.1
- `unlicense` - The Unlicense

**GitHub API 매핑:** `license:LICENSE`

---

#### `--user`
특정 사용자의 레포지토리만 검색합니다.

```bash
# torvalds 사용자의 레포만
python scripts/main.py -q "" --user torvalds

# 특정 사용자의 Python 레포
python scripts/main.py -q "python" --user username --language python
```

**GitHub API 매핑:** `user:USERNAME`

---

#### `--org`
특정 조직의 레포지토리만 검색합니다.

```bash
# Microsoft 조직의 레포만
python scripts/main.py -q "vscode" --org microsoft

# Google 조직의 Go 레포
python scripts/main.py -q "" --org google --language go

# Facebook 조직의 React 관련 레포
python scripts/main.py -q "react" --org facebook
```

**GitHub API 매핑:** `org:ORGNAME`

---

### 3. Date Options (날짜 옵션)

날짜는 모두 `YYYY-MM-DD` 형식으로 지정합니다.

#### `--created-after`, `--created-before`
레포지토리 생성일로 필터링합니다.

```bash
# 2024년 이후 생성된 레포
python scripts/main.py -q "AI" --created-after 2024-01-01

# 2023년에 생성된 레포 (범위)
python scripts/main.py -q "AI" --created-after 2023-01-01 --created-before 2023-12-31

# 최근 6개월 이내 생성
python scripts/main.py -q "new project" --created-after 2024-07-01
```

**GitHub API 매핑:**
- `--created-after 2024-01-01` -> `created:>=2024-01-01`
- `--created-before 2023-12-31` -> `created:<=2023-12-31`

---

#### `--pushed-after`, `--pushed-before`
마지막 커밋(push) 날짜로 필터링합니다. 활성 프로젝트를 찾는 데 유용합니다.

```bash
# 최근 업데이트된 활성 레포
python scripts/main.py -q "framework" --pushed-after 2024-01-01

# 지난 30일 내 업데이트된 레포
python scripts/main.py -q "tool" --pushed-after 2024-12-01

# 특정 기간 동안 업데이트된 레포
python scripts/main.py -q "library" --pushed-after 2024-06-01 --pushed-before 2024-12-31
```

**GitHub API 매핑:**
- `--pushed-after 2024-01-01` -> `pushed:>=2024-01-01`
- `--pushed-before 2024-12-31` -> `pushed:<=2024-12-31`

---

### 4. Topic Option (토픽 옵션)

#### `-t, --topics`
토픽으로 필터링합니다. 쉼표로 구분하여 여러 토픽을 지정할 수 있습니다.

```bash
# 단일 토픽
python scripts/main.py -q "python" -t machine-learning

# 여러 토픽 (AND 조건)
python scripts/main.py -q "AI" -t artificial-intelligence,deep-learning

# 토픽과 다른 필터 조합
python scripts/main.py -q "" -t cli,automation --language python --stars-min 100
```

**GitHub API 매핑:** `topic:TOPIC` (여러 개인 경우 각각 추가)

---

### 5. Sort Options (정렬 옵션)

#### `--sort`
결과 정렬 기준을 지정합니다.

| 값 | 설명 |
|----|------|
| `stars` | 스타 수 기준 정렬 (기본값) |
| `forks` | 포크 수 기준 정렬 |
| `updated` | 최근 업데이트 기준 정렬 |
| `best-match` | 검색어 관련도 기준 정렬 |

```bash
# 스타 순 (기본)
python scripts/main.py -q "react" --sort stars

# 최근 업데이트 순
python scripts/main.py -q "react" --sort updated

# 포크 순
python scripts/main.py -q "react" --sort forks

# 관련도 순
python scripts/main.py -q "react hooks tutorial" --sort best-match
```

**기본값:** `stars`

---

#### `--order`
정렬 순서를 지정합니다.

| 값 | 설명 |
|----|------|
| `desc` | 내림차순 (기본값) |
| `asc` | 오름차순 |

```bash
# 스타 많은 순 (내림차순, 기본)
python scripts/main.py -q "python" --sort stars --order desc

# 스타 적은 순 (오름차순)
python scripts/main.py -q "python" --sort stars --order asc

# 가장 오래된 업데이트 순
python scripts/main.py -q "legacy" --sort updated --order asc
```

**기본값:** `desc`

---

### 6. Output Options (출력 옵션)

#### `-n, --max-results`
검색할 최대 레포지토리 수를 지정합니다.

```bash
# 상위 10개만
python scripts/main.py -q "python" -n 10

# 상위 100개
python scripts/main.py -q "javascript" -n 100

# 최대 1000개 (API 제한)
python scripts/main.py -q "react" -n 1000
```

**범위:** 1-1000

**기본값:** `30`

---

#### `-d, --duplicates`
이미 저장된 레포지토리(중복)를 어떻게 처리할지 지정합니다.

| 값 | 설명 |
|----|------|
| `skip` | 중복 건너뛰기 (기본값) |
| `overwrite` | 기존 파일 덮어쓰기 |
| `ask` | 사용자에게 물어보기 |

```bash
# 중복 건너뛰기 (기본)
python scripts/main.py -q "python" -d skip

# 기존 파일 덮어쓰기
python scripts/main.py -q "python" -d overwrite
```

**기본값:** `skip`

---

## Usage Examples

### Example 1: 인기 있는 Python 머신러닝 라이브러리 검색
```bash
python scripts/main.py \
  -q "machine learning" \
  --language python \
  --stars-min 5000 \
  --sort stars \
  -n 20
```
**설명:** Python으로 작성된, 스타 5000개 이상의 머신러닝 관련 레포를 스타 순으로 상위 20개 검색

---

### Example 2: 최근 활발히 업데이트되는 React 컴포넌트 라이브러리
```bash
python scripts/main.py \
  -q "react component library" \
  --language typescript \
  --pushed-after 2024-01-01 \
  --stars-min 1000 \
  --sort updated \
  -n 30
```
**설명:** TypeScript로 작성된, 2024년 이후 업데이트된, 스타 1000개 이상의 React 컴포넌트 라이브러리를 최근 업데이트 순으로 검색

---

### Example 3: Microsoft의 오픈소스 프로젝트 검색
```bash
python scripts/main.py \
  -q "" \
  --org microsoft \
  --license mit \
  --stars-min 10000 \
  --sort stars \
  -n 50
```
**설명:** Microsoft 조직의 MIT 라이선스 프로젝트 중 스타 10000개 이상인 것을 검색

---

### Example 4: 특정 토픽의 CLI 도구 검색
```bash
python scripts/main.py \
  -q "terminal" \
  -t cli,command-line,terminal \
  --language rust \
  --stars-min 500 \
  --sort stars
```
**설명:** cli, command-line, terminal 토픽을 가진 Rust CLI 도구 검색

---

### Example 5: 2024년에 생성된 AI/LLM 관련 프로젝트
```bash
python scripts/main.py \
  -q "LLM" \
  -t artificial-intelligence,llm,gpt \
  --created-after 2024-01-01 \
  --stars-min 100 \
  --sort stars \
  -n 50
```
**설명:** 2024년에 생성된 LLM 관련 프로젝트를 스타 순으로 50개 검색

---

### Example 6: 특정 사용자의 모든 Go 프로젝트
```bash
python scripts/main.py \
  -q "" \
  --user jesseduffield \
  --language go \
  --sort stars
```
**설명:** jesseduffield 사용자의 모든 Go 프로젝트를 스타 순으로 검색

---

## GitHub Search API Reference

이 도구는 [GitHub Search API](https://docs.github.com/en/search-github/searching-on-github/searching-for-repositories)를 사용합니다.

### API Qualifiers Mapping

CLI 옵션은 다음과 같이 GitHub Search API qualifier로 변환됩니다:

| CLI Option | API Qualifier | Example Query |
|------------|---------------|---------------|
| `-q "term"` | 기본 쿼리 | `term` |
| `-s name,description` | `in:name in:description` | `term in:name in:description` |
| `--stars-min 100` | `stars:>=100` | `term stars:>=100` |
| `--stars-max 500` | `stars:<=500` | `term stars:<=500` |
| `--forks-min 50` | `forks:>=50` | `term forks:>=50` |
| `--language python` | `language:python` | `term language:python` |
| `--license mit` | `license:mit` | `term license:mit` |
| `--user torvalds` | `user:torvalds` | `term user:torvalds` |
| `--org microsoft` | `org:microsoft` | `term org:microsoft` |
| `--created-after 2024-01-01` | `created:>=2024-01-01` | `term created:>=2024-01-01` |
| `--pushed-after 2024-01-01` | `pushed:>=2024-01-01` | `term pushed:>=2024-01-01` |
| `-t cli,tool` | `topic:cli topic:tool` | `term topic:cli topic:tool` |

### API Rate Limits

- **인증된 요청:** 시간당 30회 검색 요청
- **결과 제한:** 검색당 최대 1000개 결과
- **페이지당 결과:** 최대 100개

토큰이 올바르게 설정되어 있는지 확인하세요. Rate limit 초과 시 잠시 후 다시 시도하세요.

---

## Error Messages

### 일반적인 오류 및 해결 방법

| 오류 | 원인 | 해결 방법 |
|-----|------|----------|
| `GITHUB_TOKEN이 설정되지 않았습니다` | 환경변수 미설정 | `.env` 파일에 `GITHUB_TOKEN` 설정 |
| `잘못된 날짜 형식` | 날짜 형식 오류 | `YYYY-MM-DD` 형식 사용 |
| `잘못된 검색 범위` | `-s` 옵션 값 오류 | `name,description,readme,topics` 중 선택 |
| `API rate limit exceeded` | API 호출 제한 초과 | 잠시 후 재시도 |

---

## See Also

- [SKILL.md](../SKILL.md) - 스킬 사용 가이드
- [GitHub Search Documentation](https://docs.github.com/en/search-github/searching-on-github/searching-for-repositories)
- [GitHub Personal Access Tokens](https://github.com/settings/tokens)
