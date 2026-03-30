"""GitHub 검색 파라미터 데이터 모델."""
from dataclasses import dataclass, field
from datetime import date
from typing import Optional


@dataclass
class SearchParams:
    """GitHub 레포지토리 검색 파라미터.

    Attributes:
        query: 검색어 (필수)
        search_in: 검색 범위 (name, description, readme 중 선택)
        stars_min: 최소 별 수
        stars_max: 최대 별 수
        created_after: 이 날짜 이후 생성된 레포
        created_before: 이 날짜 이전 생성된 레포
        pushed_after: 이 날짜 이후 푸시된 레포
        pushed_before: 이 날짜 이전 푸시된 레포
        topics: 토픽 필터 리스트
        sort_by: 정렬 기준 (stars, updated, forks, best-match)
        order: 정렬 순서 (asc, desc)
        max_results: 최대 결과 수
        duplicate_action: 중복 처리 방식 (skip, overwrite, ask)
    """

    query: str
    search_in: list[str] = field(default_factory=lambda: ["name", "description", "readme"])
    stars_min: Optional[int] = None
    stars_max: Optional[int] = None
    created_after: Optional[date] = None
    created_before: Optional[date] = None
    pushed_after: Optional[date] = None
    pushed_before: Optional[date] = None
    topics: Optional[list[str]] = None
    language: Optional[str] = None
    forks_min: Optional[int] = None
    forks_max: Optional[int] = None
    user: Optional[str] = None
    org: Optional[str] = None
    license: Optional[str] = None
    sort_by: str = "stars"
    order: str = "desc"
    max_results: int = 100
    duplicate_action: str = "skip"

    # 유효한 값들 정의
    VALID_SEARCH_IN = {"name", "description", "readme", "topics"}
    VALID_SORT_BY = {"stars", "updated", "forks", "best-match"}
    VALID_ORDER = {"asc", "desc"}
    VALID_DUPLICATE_ACTIONS = {"skip", "overwrite", "ask"}

    def __post_init__(self) -> None:
        """유효성 검사 수행."""
        self._validate_query()
        self._validate_search_in()
        self._validate_stars()
        self._validate_forks()
        self._validate_dates()
        self._validate_sort_by()
        self._validate_order()
        self._validate_max_results()
        self._validate_duplicate_action()

    def _validate_query(self) -> None:
        """검색어 유효성 검사."""
        if not self.query or not self.query.strip():
            raise ValueError("검색어(query)는 필수입니다.")
        self.query = self.query.strip()

    def _validate_search_in(self) -> None:
        """검색 범위 유효성 검사."""
        if not self.search_in:
            raise ValueError("검색 범위(search_in)는 최소 1개 이상 지정해야 합니다.")

        invalid_values = set(self.search_in) - self.VALID_SEARCH_IN
        if invalid_values:
            raise ValueError(
                f"유효하지 않은 검색 범위: {invalid_values}. "
                f"유효한 값: {self.VALID_SEARCH_IN}"
            )

    def _validate_stars(self) -> None:
        """별 수 범위 유효성 검사."""
        if self.stars_min is not None and self.stars_min < 0:
            raise ValueError("stars_min은 0 이상이어야 합니다.")

        if self.stars_max is not None and self.stars_max < 0:
            raise ValueError("stars_max는 0 이상이어야 합니다.")

        if (self.stars_min is not None and self.stars_max is not None
            and self.stars_min > self.stars_max):
            raise ValueError("stars_min은 stars_max보다 클 수 없습니다.")

    def _validate_forks(self) -> None:
        """포크 수 범위 유효성 검사."""
        if self.forks_min is not None and self.forks_min < 0:
            raise ValueError("forks_min은 0 이상이어야 합니다.")

        if self.forks_max is not None and self.forks_max < 0:
            raise ValueError("forks_max는 0 이상이어야 합니다.")

        if (self.forks_min is not None and self.forks_max is not None
            and self.forks_min > self.forks_max):
            raise ValueError("forks_min은 forks_max보다 클 수 없습니다.")

    def _validate_dates(self) -> None:
        """날짜 범위 유효성 검사."""
        if (self.created_after is not None and self.created_before is not None
            and self.created_after > self.created_before):
            raise ValueError("created_after는 created_before보다 늦을 수 없습니다.")

        if (self.pushed_after is not None and self.pushed_before is not None
            and self.pushed_after > self.pushed_before):
            raise ValueError("pushed_after는 pushed_before보다 늦을 수 없습니다.")

    def _validate_sort_by(self) -> None:
        """정렬 기준 유효성 검사."""
        if self.sort_by not in self.VALID_SORT_BY:
            raise ValueError(
                f"유효하지 않은 정렬 기준: {self.sort_by}. "
                f"유효한 값: {self.VALID_SORT_BY}"
            )

    def _validate_order(self) -> None:
        """정렬 순서 유효성 검사."""
        if self.order not in self.VALID_ORDER:
            raise ValueError(
                f"유효하지 않은 정렬 순서: {self.order}. "
                f"유효한 값: {self.VALID_ORDER}"
            )

    def _validate_max_results(self) -> None:
        """최대 결과 수 유효성 검사."""
        if self.max_results < 1:
            raise ValueError("max_results는 1 이상이어야 합니다.")

        if self.max_results > 1000:
            raise ValueError("max_results는 1000 이하이어야 합니다.")

    def _validate_duplicate_action(self) -> None:
        """중복 처리 방식 유효성 검사."""
        if self.duplicate_action not in self.VALID_DUPLICATE_ACTIONS:
            raise ValueError(
                f"유효하지 않은 중복 처리 방식: {self.duplicate_action}. "
                f"유효한 값: {self.VALID_DUPLICATE_ACTIONS}"
            )

    def build_github_query(self) -> str:
        """GitHub API 검색 쿼리 문자열 생성.

        Returns:
            GitHub Search API에서 사용할 쿼리 문자열
        """
        query_parts = []

        # 기본 검색어와 검색 범위
        if self.search_in == ["name", "description", "readme"]:
            # 기본값이면 그냥 검색어만
            query_parts.append(self.query)
        else:
            # 특정 범위 지정
            for scope in self.search_in:
                query_parts.append(f"{self.query} in:{scope}")

        # 별 수 필터
        if self.stars_min is not None and self.stars_max is not None:
            query_parts.append(f"stars:{self.stars_min}..{self.stars_max}")
        elif self.stars_min is not None:
            query_parts.append(f"stars:>={self.stars_min}")
        elif self.stars_max is not None:
            query_parts.append(f"stars:<={self.stars_max}")

        # 생성 날짜 필터
        if self.created_after is not None:
            query_parts.append(f"created:>={self.created_after.isoformat()}")
        if self.created_before is not None:
            query_parts.append(f"created:<={self.created_before.isoformat()}")

        # 푸시 날짜 필터
        if self.pushed_after is not None:
            query_parts.append(f"pushed:>={self.pushed_after.isoformat()}")
        if self.pushed_before is not None:
            query_parts.append(f"pushed:<={self.pushed_before.isoformat()}")

        # 토픽 필터
        if self.topics:
            for topic in self.topics:
                query_parts.append(f"topic:{topic}")

        return " ".join(query_parts)
