"""메인 검색 실행기 모듈.

SearchRunner 클래스를 통해 전체 검색 파이프라인을 실행합니다.
검색 -> 중복 필터 -> 병렬 수집 -> 파일 저장 흐름을 관리합니다.
"""
import signal
import sys
import logging
from datetime import datetime
from pathlib import Path
from typing import Optional

from tqdm import tqdm

from core.config import Config
from core.github_client import GitHubClient
from core.collector import Collector
from core.duplicate_checker import DuplicateChecker
from core.file_manager import FileManager
from models.search_params import SearchParams
from models.repo_info import RepoInfo


logger = logging.getLogger(__name__)


class SearchRunner:
    """GitHub 레포지토리 검색 실행기.

    전체 검색 파이프라인을 관리합니다:
    1. GitHub API로 레포지토리 검색
    2. 중복 레포 필터링
    3. 병렬로 상세 정보 수집
    4. 마크다운 파일로 저장

    Graceful Shutdown을 지원하여 SIGINT/SIGTERM 시 부분 결과를 저장합니다.

    Attributes:
        config: 환경 설정 객체
        github_client: GitHub API 클라이언트
        collector: 병렬 데이터 수집기
        duplicate_checker: 중복 검사기
        file_manager: 파일 관리자
        shutdown_requested: 종료 요청 플래그
    """

    def __init__(self, config: Optional[Config] = None):
        """SearchRunner 초기화.

        Args:
            config: 환경 설정 객체 (None이면 새로 생성)
        """
        self.config = config or Config()
        self.shutdown_requested = False
        self._original_sigint_handler = None
        self._original_sigterm_handler = None

        # 컴포넌트 초기화
        self.github_client = GitHubClient(
            config=self.config,
            rate_limit_callback=self._on_rate_limit
        )
        self.collector = Collector(
            github_client=self.github_client,
            max_workers=self.config.max_workers
        )
        self.duplicate_checker = DuplicateChecker(self.config.output_dir)
        self.file_manager = FileManager(self.config)

        # 진행 상황 추적
        self._progress_bar: Optional[tqdm] = None
        self._search_folder: Optional[Path] = None
        self._partial_results: list[RepoInfo] = []

    def _setup_signal_handlers(self) -> None:
        """시그널 핸들러 설정 (SIGINT, SIGTERM)."""
        self._original_sigint_handler = signal.signal(signal.SIGINT, self._signal_handler)
        self._original_sigterm_handler = signal.signal(signal.SIGTERM, self._signal_handler)
        logger.debug("시그널 핸들러 설정 완료")

    def _restore_signal_handlers(self) -> None:
        """원래 시그널 핸들러로 복원."""
        if self._original_sigint_handler is not None:
            signal.signal(signal.SIGINT, self._original_sigint_handler)
        if self._original_sigterm_handler is not None:
            signal.signal(signal.SIGTERM, self._original_sigterm_handler)
        logger.debug("시그널 핸들러 복원 완료")

    def _signal_handler(self, signum: int, frame) -> None:
        """시그널 처리 핸들러.

        SIGINT/SIGTERM 수신 시 안전한 종료를 시작합니다.

        Args:
            signum: 시그널 번호
            frame: 현재 스택 프레임
        """
        signal_name = "SIGINT" if signum == signal.SIGINT else "SIGTERM"
        logger.info(f"{signal_name} 수신됨. 안전하게 종료 중...")
        print(f"\n{signal_name} 수신됨. 현재 작업을 마무리하고 부분 결과를 저장합니다...")

        self.shutdown_requested = True
        self.collector.request_shutdown()

    def _on_rate_limit(self, wait_seconds: int) -> None:
        """Rate Limit 도달 시 콜백.

        Args:
            wait_seconds: 대기해야 할 시간 (초)
        """
        print(f"\nRate Limit 도달. {wait_seconds}초 대기 중...")
        logger.warning(f"Rate Limit 대기: {wait_seconds}초")

    def run(self, params: SearchParams) -> dict:
        """검색 실행.

        전체 검색 파이프라인을 실행하고 결과를 반환합니다.

        Args:
            params: 검색 파라미터

        Returns:
            실행 결과 딕셔너리:
            - success: 성공 여부
            - total_found: 검색된 총 레포 수
            - collected: 수집 성공한 레포 수
            - saved: 저장된 레포 수
            - skipped_duplicates: 중복으로 건너뛴 레포 수
            - folder: 저장된 폴더 경로
            - partial: 부분 저장 여부
            - error: 에러 메시지 (실패 시)
        """
        self._setup_signal_handlers()
        self.shutdown_requested = False
        self._partial_results = []

        result = {
            "success": False,
            "total_found": 0,
            "collected": 0,
            "saved": 0,
            "skipped_duplicates": 0,
            "folder": None,
            "saved_files": [],
            "partial": False,
            "error": None,
        }

        try:
            # Step 1: GitHub API 연결 확인
            print("\n[1/5] GitHub API 연결 확인 중...")
            connection = self.github_client.verify_connection()
            if not connection["success"]:
                result["error"] = f"GitHub API 연결 실패: {connection.get('error')}"
                return result

            rate_info = connection["rate_limit"]
            print(f"      연결 성공! (사용자: {connection['user']}, "
                  f"남은 요청: {rate_info['remaining']}/{rate_info['limit']})")
            logger.info(f"GitHub API 연결 확인: {connection['user']}")

            # Step 2: 레포지토리 검색
            print("\n[2/5] 레포지토리 검색 중...")
            repos = list(self.github_client.search_repositories(params))
            result["total_found"] = len(repos)
            print(f"      {len(repos)}개 레포지토리 발견")

            if not repos:
                print("      검색 결과가 없습니다.")
                result["success"] = True
                return result

            if self.shutdown_requested:
                result["partial"] = True
                return result

            # Step 3: 중복 필터링
            print("\n[3/5] 중복 레포 필터링 중...")
            original_count = len(repos)
            repos = self.duplicate_checker.filter_new_repos(
                repos,
                action=params.duplicate_action
            )
            result["skipped_duplicates"] = original_count - len(repos)

            if result["skipped_duplicates"] > 0:
                print(f"      {result['skipped_duplicates']}개 중복 레포 건너뜀")

            if not repos:
                print("      모든 레포가 이미 수집되었습니다.")
                result["success"] = True
                return result

            print(f"      {len(repos)}개 레포 수집 예정")

            if self.shutdown_requested:
                result["partial"] = True
                return result

            # Step 4: 병렬 정보 수집
            print(f"\n[4/5] 레포 정보 수집 중... ({self.config.max_workers}개 워커)")

            # 진행률 표시를 위한 tqdm
            self._progress_bar = tqdm(
                total=len(repos),
                desc="      수집",
                unit="repo",
                ncols=80,
                leave=True,
            )

            def progress_callback(completed: int, total: int) -> None:
                """진행률 콜백."""
                if self._progress_bar:
                    self._progress_bar.n = completed
                    self._progress_bar.refresh()

            collected_data = self.collector.collect_all(repos, progress_callback)

            if self._progress_bar:
                self._progress_bar.close()
                self._progress_bar = None

            result["collected"] = len(collected_data)
            print(f"\n      {len(collected_data)}개 레포 정보 수집 완료")

            if not collected_data:
                result["error"] = "수집된 데이터가 없습니다."
                return result

            # 부분 결과 저장 (종료 요청 시)
            if self.shutdown_requested:
                self._partial_results = collected_data
                result["partial"] = True

            # Step 5: 파일 저장
            print("\n[5/5] 마크다운 파일 저장 중...")
            self._search_folder = self.file_manager.create_search_folder(params)
            result["folder"] = str(self._search_folder.resolve())

            saved_count = 0
            collected_entries: list[tuple[str, str]] = []

            save_progress = tqdm(
                total=len(collected_data),
                desc="      저장",
                unit="repo",
                ncols=80,
                leave=True,
            )

            for repo_info in collected_data:
                if self.shutdown_requested and saved_count > 0:
                    # 최소 1개는 저장하고 종료
                    break

                try:
                    repo_folder = self.file_manager.save_repo_info(
                        self._search_folder, repo_info
                    )
                    collected_entries.append((repo_info.full_name, str(repo_folder)))
                    saved_count += 1
                    save_progress.update(1)

                except Exception as e:
                    logger.warning(f"저장 실패 ({repo_info.full_name}): {e}")

            save_progress.close()

            # 수집 이력 기록
            if collected_entries:
                self.duplicate_checker.mark_multiple_collected(collected_entries)

            result["saved"] = saved_count
            result["saved_files"] = [file_path for _, file_path in collected_entries]

            # 요약 파일 저장
            saved_repos = collected_data[:saved_count]
            if saved_repos:
                self.file_manager.save_summary(self._search_folder, params, saved_repos)

            print(f"\n      {saved_count}개 레포 정보 저장 완료")
            print(f"      저장 완료: {self._search_folder.resolve()}")
            print(f"      파일 목록:")
            for _, file_path in collected_entries:
                print(f"        - {file_path}")

            result["success"] = True

            if self.shutdown_requested:
                result["partial"] = True
                print("\n(부분 결과가 저장되었습니다)")

        except KeyboardInterrupt:
            result["partial"] = True
            result["error"] = "사용자에 의해 중단됨"
            print("\n\n사용자에 의해 중단되었습니다.")
            self._save_partial_results(params, result)

        except Exception as e:
            logger.exception("검색 실행 중 예외 발생")
            result["error"] = str(e)
            self._save_partial_results(params, result)

        finally:
            self._restore_signal_handlers()
            if self._progress_bar:
                self._progress_bar.close()
                self._progress_bar = None

        return result

    def _save_partial_results(self, params: SearchParams, result: dict) -> None:
        """부분 결과 저장.

        중단 시 현재까지 수집된 데이터를 저장합니다.

        Args:
            params: 검색 파라미터
            result: 결과 딕셔너리 (업데이트됨)
        """
        partial_data = self._partial_results or self.collector.get_partial_results()

        if not partial_data:
            return

        print(f"\n부분 결과 저장 중... ({len(partial_data)}개)")

        try:
            if not self._search_folder:
                self._search_folder = self.file_manager.create_search_folder(params)
                result["folder"] = str(self._search_folder.resolve())

            saved_count = 0
            collected_entries: list[tuple[str, str]] = []

            for repo_info in partial_data:
                try:
                    repo_folder = self.file_manager.save_repo_info(
                        self._search_folder, repo_info
                    )
                    collected_entries.append((repo_info.full_name, str(repo_folder)))
                    saved_count += 1
                except Exception as e:
                    logger.warning(f"부분 저장 실패 ({repo_info.full_name}): {e}")

            if collected_entries:
                self.duplicate_checker.mark_multiple_collected(collected_entries)

            # 요약 파일 저장
            if saved_count > 0:
                saved_repos = partial_data[:saved_count]
                self.file_manager.save_summary(self._search_folder, params, saved_repos)

            result["saved"] = saved_count
            result["saved_files"] = [file_path for _, file_path in collected_entries]
            result["partial"] = True
            print(f"부분 결과 저장 완료: {saved_count}개")

        except Exception as e:
            logger.exception("부분 결과 저장 중 예외 발생")
            print(f"부분 결과 저장 실패: {e}")

    def print_summary(self, result: dict) -> None:
        """실행 결과 요약 출력.

        Args:
            result: run() 메서드의 반환값
        """
        print("\n" + "=" * 60)
        print("                    실행 결과 요약")
        print("=" * 60)

        if result["success"]:
            status = "성공 (부분)" if result.get("partial") else "성공"
            print(f"  상태: {status}")
        else:
            print(f"  상태: 실패")
            if result.get("error"):
                print(f"  오류: {result['error']}")

        print()
        print(f"  검색된 레포:      {result.get('total_found', 0):>6}개")
        print(f"  중복 건너뜀:      {result.get('skipped_duplicates', 0):>6}개")
        print(f"  정보 수집 성공:   {result.get('collected', 0):>6}개")
        print(f"  파일 저장 완료:   {result.get('saved', 0):>6}개")

        if result.get("folder"):
            print()
            print(f"  저장 완료: {result['folder']}")
            if result.get("saved_files"):
                print(f"  파일 목록:")
                for file_path in result["saved_files"]:
                    print(f"    - {file_path}")

        print("=" * 60)
