"""GitHub API 클라이언트 모듈.

PyGithub를 사용한 GitHub REST API 래퍼입니다.
Rate Limit 관리, 레포지토리 검색, 정보 추출 기능을 제공합니다.
"""
import time
import base64
import logging
from datetime import datetime
from typing import Callable, Generator, Optional

from github import Github, Auth
from github.Repository import Repository
from github.GithubException import RateLimitExceededException, UnknownObjectException
from github.GithubObject import NotSet

from core.config import Config
from core.search_builder import SearchBuilder
from models.search_params import SearchParams
from models.repo_info import RepoBasic, RepoReadme, RepoDetails, RepoInfo


logger = logging.getLogger(__name__)


class GitHubClient:
    """GitHub API 클라이언트.

    PyGithub를 활용하여 GitHub REST API와 통신합니다.
    Rate Limit 관리 및 다양한 레포지토리 정보 추출 기능을 제공합니다.

    Attributes:
        github: PyGithub Github 인스턴스
        config: 환경 설정 객체
        rate_limit_callback: Rate Limit 도달 시 호출될 콜백 함수
    """

    def __init__(
        self,
        config: Optional[Config] = None,
        rate_limit_callback: Optional[Callable[[int], None]] = None,
    ):
        """GitHubClient 초기화.

        Args:
            config: 환경 설정 객체 (None이면 새로 생성)
            rate_limit_callback: Rate Limit 대기 시 호출될 콜백 함수
                - 인자로 대기 시간(초)이 전달됨
        """
        self.config = config or Config()
        auth = Auth.Token(self.config.github_token)
        self.github = Github(auth=auth)
        self.rate_limit_callback = rate_limit_callback

    def get_rate_limit_info(self) -> dict:
        """현재 Rate Limit 정보 반환.

        Returns:
            Rate Limit 정보 딕셔너리:
            - remaining: 남은 요청 수
            - limit: 총 요청 한도
            - reset_time: 리셋 시간 (datetime)
        """
        rate_limit = self.github.get_rate_limit()
        rate = rate_limit.rate

        return {
            "remaining": rate.remaining,
            "limit": rate.limit,
            "reset_time": rate.reset,
        }

    def wait_for_rate_limit(self) -> None:
        """Rate Limit 리셋까지 대기.

        Rate Limit가 소진된 경우 리셋 시간까지 대기합니다.
        rate_limit_callback이 설정된 경우 대기 시간을 전달하여 호출합니다.
        """
        rate_info = self.get_rate_limit_info()

        if rate_info["remaining"] > 0:
            return

        reset_time = rate_info["reset_time"]
        now = datetime.now(reset_time.tzinfo)
        wait_seconds = max(0, (reset_time - now).total_seconds()) + 5  # 5초 버퍼 추가

        logger.warning(
            f"Rate Limit 도달. {wait_seconds:.0f}초 후 재시도합니다. "
            f"(리셋 시간: {reset_time.isoformat()})"
        )

        if self.rate_limit_callback:
            self.rate_limit_callback(int(wait_seconds))

        time.sleep(wait_seconds)

    def _handle_rate_limit_exception(self, exc: RateLimitExceededException) -> None:
        """RateLimitExceededException 처리.

        Args:
            exc: Rate Limit 예외 객체
        """
        # 예외에서 리셋 시간 추출
        reset_time = datetime.fromtimestamp(exc.headers.get("x-ratelimit-reset", 0))
        now = datetime.now()
        wait_seconds = max(0, (reset_time - now).total_seconds()) + 5

        logger.warning(
            f"Rate Limit 예외 발생. {wait_seconds:.0f}초 후 재시도합니다."
        )

        if self.rate_limit_callback:
            self.rate_limit_callback(int(wait_seconds))

        time.sleep(wait_seconds)

    def search_repositories(
        self,
        params: SearchParams,
        max_results: Optional[int] = None,
    ) -> Generator[Repository, None, None]:
        """레포지토리 검색.

        SearchParams를 기반으로 GitHub 레포지토리를 검색합니다.

        Args:
            params: 검색 파라미터
            max_results: 최대 결과 수 (None이면 params.max_results 사용)

        Yields:
            PyGithub Repository 객체
        """
        query = SearchBuilder.build(params)
        sort = SearchBuilder.get_sort_param(params)
        order = SearchBuilder.get_order_param(params)

        logger.info(f"검색 쿼리: {query}")
        logger.info(f"정렬: {sort or 'best-match'}, 순서: {order}")

        max_count = max_results or params.max_results
        count = 0

        try:
            # Rate Limit 확인
            self.wait_for_rate_limit()

            # 검색 실행
            # best-match 정렬 시 sort 파라미터를 NotSet으로 전달 (PyGithub 요구사항)
            search_result = self.github.search_repositories(
                query=query,
                sort=sort if sort is not None else NotSet,
                order=order,
            )

            logger.info(f"검색 결과 총 {search_result.totalCount}개 발견")

            for repo in search_result:
                if count >= max_count:
                    break

                yield repo
                count += 1

                # 10개마다 Rate Limit 확인
                if count % 10 == 0:
                    rate_info = self.get_rate_limit_info()
                    if rate_info["remaining"] < 10:
                        self.wait_for_rate_limit()

        except RateLimitExceededException as e:
            self._handle_rate_limit_exception(e)
            # 재시도
            yield from self.search_repositories(params, max_results)

        logger.info(f"검색 완료: {count}개 레포지토리 반환")

    def get_repo_basic(self, repo: Repository) -> RepoBasic:
        """레포지토리 기본 정보 추출.

        Args:
            repo: PyGithub Repository 객체

        Returns:
            RepoBasic 객체
        """
        return RepoBasic(
            full_name=repo.full_name,
            url=repo.html_url,
            description=repo.description,
            stars=repo.stargazers_count,
            forks=repo.forks_count,
            created_at=repo.created_at,
            updated_at=repo.updated_at,
        )

    def get_repo_readme(self, repo: Repository) -> RepoReadme:
        """레포지토리 README 추출.

        Args:
            repo: PyGithub Repository 객체

        Returns:
            RepoReadme 객체 (README가 없으면 content=None)
        """
        try:
            readme = repo.get_readme()
            content = base64.b64decode(readme.content).decode("utf-8")
            return RepoReadme(content=content)
        except UnknownObjectException:
            logger.debug(f"{repo.full_name}: README 없음")
            return RepoReadme(content=None)
        except Exception as e:
            logger.warning(f"{repo.full_name}: README 추출 실패 - {e}")
            return RepoReadme(content=None)

    def get_repo_details(self, repo: Repository) -> RepoDetails:
        """레포지토리 상세 정보 추출.

        언어 비율, 라이선스, 토픽, 컨트리뷰터 수 등을 추출합니다.

        Args:
            repo: PyGithub Repository 객체

        Returns:
            RepoDetails 객체
        """
        # 언어 정보
        try:
            languages = repo.get_languages()
        except Exception as e:
            logger.warning(f"{repo.full_name}: 언어 정보 추출 실패 - {e}")
            languages = {}

        # 라이선스
        license_name = None
        if repo.license:
            license_name = repo.license.name

        # 토픽
        try:
            topics = repo.get_topics()
        except Exception as e:
            logger.warning(f"{repo.full_name}: 토픽 정보 추출 실패 - {e}")
            topics = []

        # 컨트리뷰터 수 (페이지네이션으로 효율적 카운트)
        contributors_count = 0
        try:
            contributors = repo.get_contributors()
            # totalCount가 있으면 사용, 없으면 첫 페이지 기준
            contributors_count = contributors.totalCount
        except Exception as e:
            logger.warning(f"{repo.full_name}: 컨트리뷰터 수 추출 실패 - {e}")

        return RepoDetails(
            language=repo.language,
            languages_breakdown=dict(languages),
            license_name=license_name,
            topics=list(topics),
            contributors_count=contributors_count,
            open_issues=repo.open_issues_count,
            default_branch=repo.default_branch,
        )

    def get_repo_info(
        self,
        repo: Repository,
        include_readme: bool = True,
        include_details: bool = True,
    ) -> RepoInfo:
        """레포지토리 전체 정보 수집.

        기본 정보, README, 상세 정보를 모두 수집합니다.

        Args:
            repo: PyGithub Repository 객체
            include_readme: README 포함 여부
            include_details: 상세 정보 포함 여부

        Returns:
            RepoInfo 객체
        """
        # Rate Limit 확인
        rate_info = self.get_rate_limit_info()
        if rate_info["remaining"] < 5:
            self.wait_for_rate_limit()

        # 기본 정보
        basic = self.get_repo_basic(repo)

        # README
        readme = None
        if include_readme:
            readme = self.get_repo_readme(repo)

        # 상세 정보
        details = None
        if include_details:
            details = self.get_repo_details(repo)

        return RepoInfo(basic=basic, readme=readme, details=details)

    def get_repo_by_name(self, full_name: str) -> Optional[Repository]:
        """레포지토리 이름으로 조회.

        Args:
            full_name: 레포지토리 전체 이름 (owner/repo 형식)

        Returns:
            Repository 객체 (없으면 None)
        """
        try:
            self.wait_for_rate_limit()
            return self.github.get_repo(full_name)
        except UnknownObjectException:
            logger.warning(f"레포지토리를 찾을 수 없습니다: {full_name}")
            return None
        except RateLimitExceededException as e:
            self._handle_rate_limit_exception(e)
            return self.get_repo_by_name(full_name)

    def verify_connection(self) -> dict:
        """GitHub API 연결 확인.

        Returns:
            연결 상태 정보 딕셔너리:
            - success: 연결 성공 여부
            - user: 인증된 사용자 이름
            - rate_limit: Rate Limit 정보
            - error: 에러 메시지 (실패 시)
        """
        try:
            user = self.github.get_user()
            rate_info = self.get_rate_limit_info()

            return {
                "success": True,
                "user": user.login,
                "rate_limit": rate_info,
            }
        except Exception as e:
            return {
                "success": False,
                "error": str(e),
            }
