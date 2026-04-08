## 보안 정책

### 위험 명령 금지 목록

아래 명령은 절대 실행하지 않습니다:

| 명령 | 위험성 |
|------|--------|
| `rm -rf /` 또는 `rm -rf ~` | 시스템/홈 디렉토리 전체 삭제 |
| `sudo` (불필요한 경우) | 권한 상승으로 인한 시스템 손상 |
| `git push --force` (main/master) | 원격 저장소 히스토리 파괴 |
| `git reset --hard` (확인 없이) | 로컬 변경사항 영구 손실 |
| `git clean -fd` (확인 없이) | 추적되지 않는 파일 영구 삭제 |
| `--no-verify` | pre-commit/pre-push hook 우회 |
| `chmod 777` | 보안 권한 완전 해제 |
| `curl \| bash` (검증 없이) | 임의 코드 실행 위험 |

### 민감 파일 보호

아래 파일은 절대 커밋하거나 외부에 노출하지 않습니다:

```
보호 대상 파일:
  - .env, .env.local, .env.production
  - *.pem, *.key, *.crt
  - credentials.json, secrets.json
  - *_secret*, *_token*
  - id_rsa, id_ed25519
  - .aws/credentials
  - kubeconfig
  - firebase-adminsdk-*.json
```

**조치 사항**:
- 이 파일들이 git에 추가되려 하면 즉시 경고
- `.gitignore`에 포함되어 있는지 확인
- 실수로 커밋된 경우 즉시 사용자에게 알림

### 이중 방어 원칙

보안은 **Hook + Rules** 이중 방어로 보호합니다:

```
1차 방어 (Hook):
  - pre-commit hook이 민감 파일 커밋을 차단
  - pre-push hook이 force push를 차단
  → Hook이 exit 2를 반환하면 차단됨

2차 방어 (Rules):
  - 이 규칙 파일에서 명시적으로 금지
  - Hook이 우회되더라도 에이전트가 스스로 차단

주의: Hook은 exit 2만 차단하며, exit 1은 차단하지 않습니다.
      따라서 Rules에서의 명시적 금지가 반드시 필요합니다.
```

### API 키 및 비밀번호 처리

```
올바른 방식:
  - 환경 변수로 관리 (os.environ, process.env)
  - .env 파일에 저장 (절대 커밋 금지)
  - 비밀 관리 서비스 사용 (AWS Secrets Manager, Vault 등)

잘못된 방식:
  - 소스코드에 하드코딩
  - 설정 파일에 평문으로 저장
  - 로그에 출력
  - 에러 메시지에 포함
```

### 의존성 보안

- 알려진 취약점이 있는 패키지 사용 금지
- 패키지 설치 시 공식 레지스트리(npm, PyPI) 확인
- 버전 고정 (lockfile 사용) 권장
