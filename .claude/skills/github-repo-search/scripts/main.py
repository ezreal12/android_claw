#!/usr/bin/env python3
"""GitHub 레포지토리 검색 도구 - 진입점.

검색 결과를 Markdown 파일로 저장하는 CLI 도구입니다.

사용법:
    python main.py -q "python web framework"
    python main.py -q "machine learning" --stars-min 1000 --sort stars
"""
import logging
import sys
from pathlib import Path

from core.config import Config
from core.runner import SearchRunner
from interfaces.cli import parse_args, build_params_from_args


def setup_logging(level: int = logging.INFO) -> None:
    """로깅 설정.

    콘솔과 파일 핸들러를 설정합니다.

    Args:
        level: 로깅 레벨 (기본값: INFO)
    """
    # 로그 포맷 설정
    log_format = "%(asctime)s - %(name)s - %(levelname)s - %(message)s"
    date_format = "%Y-%m-%d %H:%M:%S"

    # 루트 로거 설정
    root_logger = logging.getLogger()
    root_logger.setLevel(level)

    # 기존 핸들러 제거 (중복 방지)
    for handler in root_logger.handlers[:]:
        root_logger.removeHandler(handler)

    # 콘솔 핸들러 (WARNING 이상만)
    console_handler = logging.StreamHandler(sys.stderr)
    console_handler.setLevel(logging.WARNING)
    console_handler.setFormatter(logging.Formatter(log_format, date_format))
    root_logger.addHandler(console_handler)

    # 파일 핸들러 (모든 로그)
    try:
        log_dir = Path("./logs")
        log_dir.mkdir(parents=True, exist_ok=True)

        file_handler = logging.FileHandler(
            log_dir / "github_search.log",
            encoding="utf-8",
            mode="a"
        )
        file_handler.setLevel(logging.DEBUG)
        file_handler.setFormatter(logging.Formatter(log_format, date_format))
        root_logger.addHandler(file_handler)
    except Exception as e:
        # 파일 로깅 실패해도 계속 진행
        print(f"경고: 로그 파일 생성 실패 - {e}", file=sys.stderr)


def run_cli_mode(runner: SearchRunner, args) -> int:
    """CLI 모드 실행.

    Args:
        runner: SearchRunner 인스턴스
        args: 파싱된 CLI 인자

    Returns:
        종료 코드 (0: 성공, 1: 실패)
    """
    try:
        params = build_params_from_args(args)
    except Exception as e:
        print(f"파라미터 오류: {e}", file=sys.stderr)
        return 1

    result = runner.run(params)
    runner.print_summary(result)

    return 0 if result["success"] else 1


def main() -> int:
    """메인 진입점.

    Returns:
        종료 코드
    """
    # 로깅 설정
    setup_logging(logging.INFO)

    logger = logging.getLogger(__name__)
    logger.info("GitHub 레포지토리 검색 도구 시작")

    try:
        # CLI 인자 파싱
        args = parse_args()

        # Config 초기화 (환경 변수 로드)
        try:
            config = Config()
        except ValueError as e:
            print(f"설정 오류: {e}", file=sys.stderr)
            return 1

        # SearchRunner 초기화
        runner = SearchRunner(config)

        # 대화형 모드 사용 불가 안내
        if hasattr(args, 'interactive') and args.interactive:
            print("오류: 대화형 모드(-i)는 이 스킬에서 지원되지 않습니다.", file=sys.stderr)
            print("CLI 인자를 사용하세요. 예: python main.py -q \"검색어\" --stars-min 100", file=sys.stderr)
            return 1

        # 검색어 필수 체크
        if not args.query:
            print("오류: 검색어(-q 또는 --query)가 필요합니다.", file=sys.stderr)
            print("사용법: python main.py -q \"검색어\" [옵션...]", file=sys.stderr)
            return 1

        return run_cli_mode(runner, args)

    except KeyboardInterrupt:
        print("\n\n사용자에 의해 중단되었습니다.")
        return 130  # 128 + SIGINT(2)

    except Exception as e:
        logger.exception("예상치 못한 오류 발생")
        print(f"오류 발생: {e}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
