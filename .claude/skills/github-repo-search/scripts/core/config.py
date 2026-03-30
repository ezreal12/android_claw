"""환경 설정 모듈.

환경 변수 로드 우선순위:
1. 스킬 디렉토리의 .env 파일
2. 전역 환경 변수
3. 둘 다 없으면 오류 발생
"""
import os
from pathlib import Path
from dotenv import load_dotenv


def _load_env_with_priority() -> None:
    """스킬 디렉토리 .env 우선 로드.

    스킬 디렉토리의 .env 파일을 먼저 확인하고,
    없으면 전역 환경변수를 사용합니다.
    """
    # 스킬 디렉토리의 .env 파일 경로 (scripts/core/config.py 기준 2단계 상위)
    skill_dir = Path(__file__).parent.parent.parent
    skill_env_path = skill_dir / ".env"

    if skill_env_path.exists():
        load_dotenv(skill_env_path, override=True)
    else:
        # 전역 환경변수 사용 (이미 설정된 경우)
        load_dotenv()


# 모듈 로드 시 환경변수 로드
_load_env_with_priority()


class Config:
    """환경 설정 관리 클래스."""

    def __init__(self):
        """Config 초기화."""
        self.github_token = os.getenv("GITHUB_TOKEN")

        if not self.github_token:
            skill_dir = Path(__file__).parent.parent.parent
            raise EnvironmentError(
                "GITHUB_TOKEN이 설정되지 않았습니다.\n"
                f"1. 스킬 .env 파일에 설정: {skill_dir / '.env'}\n"
                "2. 또는 전역 환경변수로 설정: export GITHUB_TOKEN=ghp_xxx\n"
                "토큰 생성: https://github.com/settings/tokens"
            )

        self.max_workers = int(os.getenv("MAX_WORKERS", "5"))
        self.output_dir = Path(os.getenv("OUTPUT_DIR", "./output"))
        self.default_max_results = int(os.getenv("DEFAULT_MAX_RESULTS", "30"))

        # 출력 디렉토리 생성
        self.output_dir.mkdir(parents=True, exist_ok=True)

    def __repr__(self):
        return (
            f"Config(max_workers={self.max_workers}, "
            f"output_dir={self.output_dir}, "
            f"default_max_results={self.default_max_results})"
        )
