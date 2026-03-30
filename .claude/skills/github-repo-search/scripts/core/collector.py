"""병렬 데이터 수집기 모듈.

ThreadPoolExecutor를 사용하여 여러 레포지토리의 정보를 병렬로 수집합니다.
Graceful Shutdown을 지원하여 중단 시 부분 결과를 반환할 수 있습니다.
"""
import logging
from concurrent.futures import ThreadPoolExecutor, as_completed
from typing import Callable, Optional

from github.Repository import Repository

from core.github_client import GitHubClient
from models.repo_info import RepoInfo


logger = logging.getLogger(__name__)


class Collector:
    """병렬 데이터 수집기.

    여러 GitHub 레포지토리의 정보를 병렬로 수집합니다.
    ThreadPoolExecutor를 사용하여 동시에 여러 레포지토리 정보를 가져옵니다.

    Attributes:
        client: GitHubClient 인스턴스
        max_workers: 최대 동시 작업자 수
        collected_data: 수집된 레포지토리 정보 리스트
        shutdown_requested: 종료 요청 플래그
    """

    def __init__(self, github_client: GitHubClient, max_workers: int = 5):
        """Collector 초기화.

        Args:
            github_client: GitHub API 클라이언트
            max_workers: 최대 동시 작업자 수 (기본값: 5)
        """
        self.client = github_client
        self.max_workers = max_workers
        self.collected_data: list[RepoInfo] = []
        self.shutdown_requested = False

    def request_shutdown(self) -> None:
        """종료 요청.

        이 메서드를 호출하면 현재 진행 중인 수집이 안전하게 중단됩니다.
        이미 수집된 데이터는 get_partial_results()로 가져올 수 있습니다.
        """
        self.shutdown_requested = True
        logger.info("종료 요청 수신됨")

    def collect_all(
        self,
        repos: list[Repository],
        progress_callback: Optional[Callable[[int, int], None]] = None
    ) -> list[RepoInfo]:
        """모든 레포 정보 병렬 수집.

        주어진 레포지토리 목록의 정보를 병렬로 수집합니다.

        Args:
            repos: 수집할 PyGithub Repository 객체 리스트
            progress_callback: 진행 상황 콜백 함수
                - 첫 번째 인자: 현재까지 수집 완료된 수
                - 두 번째 인자: 전체 수

        Returns:
            수집된 RepoInfo 객체 리스트
        """
        self.collected_data = []
        self.shutdown_requested = False
        total = len(repos)

        if total == 0:
            logger.info("수집할 레포지토리가 없습니다")
            return self.collected_data

        logger.info(f"병렬 수집 시작: {total}개 레포지토리, {self.max_workers}개 워커")

        with ThreadPoolExecutor(max_workers=self.max_workers) as executor:
            # 모든 작업 제출
            futures = {
                executor.submit(self._collect_one, repo): repo
                for repo in repos
            }

            # 완료된 작업 처리
            for i, future in enumerate(as_completed(futures)):
                if self.shutdown_requested:
                    logger.info("종료 요청됨. 수집 중단...")
                    executor.shutdown(wait=False, cancel_futures=True)
                    break

                repo = futures[future]
                try:
                    data = future.result(timeout=60)
                    self.collected_data.append(data)

                    if progress_callback:
                        progress_callback(len(self.collected_data), total)

                    logger.debug(f"수집 완료: {repo.full_name}")

                except Exception as e:
                    logger.warning(f"수집 실패 ({repo.full_name}): {e}")

        logger.info(f"수집 완료: {len(self.collected_data)}/{total}개 성공")
        return self.collected_data

    def _collect_one(self, repo: Repository) -> RepoInfo:
        """단일 레포 정보 수집.

        Args:
            repo: PyGithub Repository 객체

        Returns:
            RepoInfo 객체
        """
        return self.client.get_repo_info(repo)

    def get_partial_results(self) -> list[RepoInfo]:
        """현재까지 수집된 결과 반환 (Graceful Shutdown용).

        수집 중단 시 현재까지 수집된 데이터를 안전하게 반환합니다.

        Returns:
            현재까지 수집된 RepoInfo 객체 리스트의 복사본
        """
        return self.collected_data.copy()
