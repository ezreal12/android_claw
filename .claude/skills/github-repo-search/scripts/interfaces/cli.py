"""CLI 인터페이스 - argparse 기반 명령줄 인터페이스."""
import argparse
from datetime import date, datetime
from typing import Optional

from models import SearchParams


def _parse_date(date_str: Optional[str]) -> Optional[date]:
    """날짜 문자열을 date 객체로 파싱.

    Args:
        date_str: YYYY-MM-DD 형식의 날짜 문자열 또는 None

    Returns:
        date 객체 또는 None

    Raises:
        argparse.ArgumentTypeError: 잘못된 날짜 형식인 경우
    """
    if date_str is None:
        return None

    try:
        return datetime.strptime(date_str, "%Y-%m-%d").date()
    except ValueError:
        raise argparse.ArgumentTypeError(
            f"잘못된 날짜 형식: '{date_str}'. YYYY-MM-DD 형식을 사용하세요. (예: 2024-01-15)"
        )


def _parse_search_in(search_in_str: str) -> list[str]:
    """검색 범위 문자열을 리스트로 파싱.

    Args:
        search_in_str: 쉼표로 구분된 검색 범위 문자열

    Returns:
        검색 범위 리스트

    Raises:
        argparse.ArgumentTypeError: 잘못된 검색 범위인 경우
    """
    valid_values = {"name", "description", "readme", "topics"}
    values = [v.strip().lower() for v in search_in_str.split(",")]

    invalid = set(values) - valid_values
    if invalid:
        raise argparse.ArgumentTypeError(
            f"잘못된 검색 범위: {invalid}. 유효한 값: {valid_values}"
        )

    return values


def _parse_topics(topics_str: str) -> list[str]:
    """토픽 문자열을 리스트로 파싱.

    Args:
        topics_str: 쉼표로 구분된 토픽 문자열

    Returns:
        토픽 리스트
    """
    return [t.strip() for t in topics_str.split(",") if t.strip()]


def parse_args(args: Optional[list[str]] = None) -> argparse.Namespace:
    """CLI 인자를 파싱.

    Args:
        args: 파싱할 인자 리스트 (None이면 sys.argv 사용)

    Returns:
        파싱된 인자를 담은 Namespace 객체
    """
    parser = argparse.ArgumentParser(
        prog="github-repo-search",
        description="GitHub 레포지토리 검색 도구 - 검색 결과를 Markdown으로 저장",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog="""
사용 예시:
  %(prog)s -q "python web framework"
  %(prog)s -q "machine learning" --stars-min 1000 --sort stars
  %(prog)s -q "react component" -s name,description -n 50
  %(prog)s -q "kubernetes" --created-after 2023-01-01 --pushed-after 2024-01-01
  %(prog)s -q "AI" -t artificial-intelligence,deep-learning --order desc
        """
    )

    # 검색어 (필수)
    parser.add_argument(
        "-q", "--query",
        type=str,
        required=True,
        help="검색어 (필수)"
    )

    # 검색 범위
    parser.add_argument(
        "-s", "--search-in",
        type=str,
        default="name,description,readme",
        help="검색 범위 (쉼표로 구분: name,description,readme). 기본값: name,description,readme"
    )

    # 스타 필터
    parser.add_argument(
        "--stars-min",
        type=int,
        default=None,
        help="최소 스타 수"
    )
    parser.add_argument(
        "--stars-max",
        type=int,
        default=None,
        help="최대 스타 수"
    )

    # 날짜 필터 - 생성일
    parser.add_argument(
        "--created-after",
        type=str,
        default=None,
        help="이 날짜 이후 생성된 레포 (YYYY-MM-DD)"
    )
    parser.add_argument(
        "--created-before",
        type=str,
        default=None,
        help="이 날짜 이전 생성된 레포 (YYYY-MM-DD)"
    )

    # 날짜 필터 - 업데이트일
    parser.add_argument(
        "--pushed-after",
        type=str,
        default=None,
        help="이 날짜 이후 업데이트된 레포 (YYYY-MM-DD)"
    )
    parser.add_argument(
        "--pushed-before",
        type=str,
        default=None,
        help="이 날짜 이전 업데이트된 레포 (YYYY-MM-DD)"
    )

    # 토픽 필터
    parser.add_argument(
        "-t", "--topics",
        type=str,
        default=None,
        help="토픽 필터 (쉼표로 구분). 예: python,machine-learning"
    )

    # 언어 필터
    parser.add_argument(
        "--language",
        type=str,
        default=None,
        help="프로그래밍 언어 필터. 예: python, javascript, rust"
    )

    # 포크 필터
    parser.add_argument(
        "--forks-min",
        type=int,
        default=None,
        help="최소 포크 수"
    )
    parser.add_argument(
        "--forks-max",
        type=int,
        default=None,
        help="최대 포크 수"
    )

    # 사용자 필터
    parser.add_argument(
        "--user",
        type=str,
        default=None,
        help="특정 사용자의 레포지토리만 검색. 예: torvalds"
    )

    # 조직 필터
    parser.add_argument(
        "--org",
        type=str,
        default=None,
        help="특정 조직의 레포지토리만 검색. 예: microsoft, google"
    )

    # 라이선스 필터
    parser.add_argument(
        "--license",
        type=str,
        default=None,
        help="라이선스 필터. 예: mit, apache-2.0, gpl-3.0"
    )

    # 정렬 옵션
    parser.add_argument(
        "--sort",
        type=str,
        choices=["stars", "updated", "forks", "best-match"],
        default="stars",
        help="정렬 기준 (stars, updated, forks, best-match). 기본값: stars"
    )
    parser.add_argument(
        "--order",
        type=str,
        choices=["asc", "desc"],
        default="desc",
        help="정렬 순서 (asc: 오름차순, desc: 내림차순). 기본값: desc"
    )

    # 결과 수
    parser.add_argument(
        "-n", "--max-results",
        type=int,
        default=30,
        help="최대 결과 수 (1-1000). 기본값: 30"
    )

    # 중복 처리
    parser.add_argument(
        "-d", "--duplicates",
        type=str,
        choices=["skip", "overwrite", "ask"],
        default="skip",
        help="중복 레포 처리 방식 (skip, overwrite, ask). 기본값: skip"
    )

    parsed = parser.parse_args(args)

    return parsed


def build_params_from_args(args: argparse.Namespace) -> SearchParams:
    """파싱된 CLI 인자로 SearchParams 객체 생성.

    Args:
        args: parse_args()에서 반환된 Namespace 객체

    Returns:
        SearchParams 객체

    Raises:
        ValueError: 잘못된 인자 값인 경우
        argparse.ArgumentTypeError: 날짜 파싱 오류인 경우
    """
    # 검색 범위 파싱
    search_in = _parse_search_in(args.search_in)

    # 날짜 파싱
    created_after = _parse_date(args.created_after)
    created_before = _parse_date(args.created_before)
    pushed_after = _parse_date(args.pushed_after)
    pushed_before = _parse_date(args.pushed_before)

    # 토픽 파싱
    topics = None
    if args.topics:
        topics = _parse_topics(args.topics)

    # SearchParams 생성
    return SearchParams(
        query=args.query,
        search_in=search_in,
        stars_min=args.stars_min,
        stars_max=args.stars_max,
        created_after=created_after,
        created_before=created_before,
        pushed_after=pushed_after,
        pushed_before=pushed_before,
        topics=topics,
        language=args.language,
        forks_min=args.forks_min,
        forks_max=args.forks_max,
        user=args.user,
        org=args.org,
        license=getattr(args, 'license'),
        sort_by=args.sort,
        order=args.order,
        max_results=args.max_results,
        duplicate_action=args.duplicates
    )


def print_help() -> None:
    """도움말 출력."""
    parse_args(["--help"])
