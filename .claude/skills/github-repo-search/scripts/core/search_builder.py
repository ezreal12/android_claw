"""GitHub 검색 쿼리 빌더 모듈."""
from models.search_params import SearchParams


class SearchBuilder:
    """GitHub 검색 쿼리 문자열 빌더.

    SearchParams 객체를 GitHub Search API에서 사용할 수 있는
    쿼리 문자열로 변환합니다.
    """

    @staticmethod
    def build(params: SearchParams) -> str:
        """SearchParams를 GitHub 검색 쿼리 문자열로 변환.

        Args:
            params: 검색 파라미터 객체

        Returns:
            GitHub Search API용 쿼리 문자열

        Example:
            >>> params = SearchParams(query="python", stars_min=100)
            >>> SearchBuilder.build(params)
            'python in:name,description,readme stars:>=100'
        """
        parts = []

        # 검색어
        parts.append(params.query)

        # 검색 범위 (in:name, in:description, in:readme)
        if params.search_in:
            in_parts = ",".join(params.search_in)
            parts.append(f"in:{in_parts}")

        # 스타 수 필터
        if params.stars_min is not None and params.stars_max is not None:
            parts.append(f"stars:{params.stars_min}..{params.stars_max}")
        elif params.stars_min is not None:
            parts.append(f"stars:>={params.stars_min}")
        elif params.stars_max is not None:
            parts.append(f"stars:<={params.stars_max}")

        # 생성일 필터 (범위 형식 사용 - GitHub API 권장)
        if params.created_after and params.created_before:
            parts.append(f"created:{params.created_after.isoformat()}..{params.created_before.isoformat()}")
        elif params.created_after:
            parts.append(f"created:>={params.created_after.isoformat()}")
        elif params.created_before:
            parts.append(f"created:<={params.created_before.isoformat()}")

        # 업데이트일 필터 (범위 형식 사용 - GitHub API 권장)
        if params.pushed_after and params.pushed_before:
            parts.append(f"pushed:{params.pushed_after.isoformat()}..{params.pushed_before.isoformat()}")
        elif params.pushed_after:
            parts.append(f"pushed:>={params.pushed_after.isoformat()}")
        elif params.pushed_before:
            parts.append(f"pushed:<={params.pushed_before.isoformat()}")

        # 토픽 필터
        if params.topics:
            for topic in params.topics:
                parts.append(f"topic:{topic}")

        # 언어 필터
        if params.language:
            parts.append(f"language:{params.language}")

        # 포크 수 필터
        if params.forks_min is not None and params.forks_max is not None:
            parts.append(f"forks:{params.forks_min}..{params.forks_max}")
        elif params.forks_min is not None:
            parts.append(f"forks:>={params.forks_min}")
        elif params.forks_max is not None:
            parts.append(f"forks:<={params.forks_max}")

        # 사용자 필터
        if params.user:
            parts.append(f"user:{params.user}")

        # 조직 필터
        if params.org:
            parts.append(f"org:{params.org}")

        # 라이선스 필터
        if params.license:
            parts.append(f"license:{params.license}")

        return " ".join(parts)

    @staticmethod
    def get_sort_param(params: SearchParams) -> str | None:
        """정렬 파라미터 반환 (best-match는 None).

        GitHub API에서 best-match 정렬은 sort 파라미터를
        전달하지 않음으로써 구현됩니다.

        Args:
            params: 검색 파라미터 객체

        Returns:
            정렬 파라미터 문자열 또는 None (best-match인 경우)
        """
        if params.sort_by == "best-match":
            return None
        return params.sort_by

    @staticmethod
    def get_order_param(params: SearchParams) -> str:
        """정렬 순서 파라미터 반환.

        Args:
            params: 검색 파라미터 객체

        Returns:
            'asc' 또는 'desc'
        """
        return params.order
