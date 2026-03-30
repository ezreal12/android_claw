"""파일 관리자 모듈.

검색 결과 폴더 구조 생성 및 마크다운 파일 저장을 담당합니다.
"""
import logging
import re
from datetime import datetime
from pathlib import Path
from typing import Optional

from models import RepoBasic, RepoDetails, RepoInfo, RepoReadme, SearchParams

from .config import Config

logger = logging.getLogger(__name__)


class FileManager:
    """파일 관리자.

    검색별/레포별 폴더를 생성하고 마크다운 파일로 정보를 저장합니다.

    Attributes:
        config: 설정 객체
        base_path: 기본 저장 경로
    """

    def __init__(self, config: Optional[Config] = None):
        """FileManager 초기화.

        Args:
            config: 설정 객체 (None이면 기본 설정 사용)
        """
        self.config = config or Config()
        self.base_path = self.config.output_dir

    def _sanitize_name(self, name: str) -> str:
        """파일/폴더명으로 사용 가능하게 변환.

        특수문자를 제거하고 공백을 언더스코어로 변환합니다.

        Args:
            name: 원본 이름

        Returns:
            안전한 파일/폴더명
        """
        # 슬래시를 언더스코어로 변환 (owner/repo 형식 처리)
        sanitized = name.replace("/", "_")
        # 허용 문자: 알파벳, 숫자, 언더스코어, 하이픈, 점
        sanitized = re.sub(r"[^a-zA-Z0-9_\-.]", "_", sanitized)
        # 연속된 언더스코어를 하나로
        sanitized = re.sub(r"_+", "_", sanitized)
        # 앞뒤 언더스코어 제거
        sanitized = sanitized.strip("_")
        # 빈 문자열 방지
        if not sanitized:
            sanitized = "unnamed"
        return sanitized

    def create_search_folder(self, params: SearchParams) -> Path:
        """검색별 폴더 생성.

        형식: YYYY-MM-DD_query_sort

        Args:
            params: 검색 파라미터

        Returns:
            생성된 폴더 경로
        """
        today = datetime.now().strftime("%Y-%m-%d")
        query_safe = self._sanitize_name(params.query)
        # 쿼리가 너무 길면 잘라냄 (최대 50자)
        if len(query_safe) > 50:
            query_safe = query_safe[:50]

        folder_name = f"{today}_{query_safe}_{params.sort_by}"
        folder_path = self.base_path / folder_name

        # 같은 이름의 폴더가 있으면 번호 추가
        original_path = folder_path
        counter = 1
        while folder_path.exists():
            folder_path = Path(f"{original_path}_{counter}")
            counter += 1

        folder_path.mkdir(parents=True, exist_ok=True)
        logger.info(f"검색 폴더 생성: {folder_path}")
        return folder_path.resolve()

    def create_repo_folder(self, search_folder: Path, repo_full_name: str) -> Path:
        """레포별 폴더 생성.

        Args:
            search_folder: 검색 폴더 경로
            repo_full_name: 레포 전체 이름 (owner/repo 형식)

        Returns:
            생성된 레포 폴더 경로
        """
        folder_name = self._sanitize_name(repo_full_name)
        folder_path = search_folder / folder_name

        folder_path.mkdir(parents=True, exist_ok=True)
        logger.debug(f"레포 폴더 생성: {folder_path}")
        return folder_path.resolve()

    def save_basic(self, folder: Path, basic: RepoBasic) -> Path:
        """기본 정보를 basic.md로 저장.

        내용: 레포명, URL, 설명, 스타, 포크, 생성일, 업데이트일

        Args:
            folder: 저장할 폴더 경로
            basic: 레포 기본 정보

        Returns:
            저장된 파일 경로
        """
        file_path = folder / "basic.md"

        content_lines = [
            f"# {basic.full_name}",
            "",
            f"**URL**: {basic.url}",
            "",
            "## 기본 정보",
            "",
            f"- **설명**: {basic.description or '설명 없음'}",
            f"- **Stars**: {basic.stars:,}",
            f"- **Forks**: {basic.forks:,}",
            f"- **생성일**: {self._format_datetime(basic.created_at)}",
            f"- **최종 업데이트**: {self._format_datetime(basic.updated_at)}",
            "",
        ]

        content = "\n".join(content_lines)
        file_path.write_text(content, encoding="utf-8")
        logger.debug(f"basic.md 저장: {file_path}")
        return file_path.resolve()

    def save_readme(self, folder: Path, readme: RepoReadme, repo_name: str) -> Path:
        """README 내용을 readme.md로 저장.

        Args:
            folder: 저장할 폴더 경로
            readme: README 정보
            repo_name: 레포 이름

        Returns:
            저장된 파일 경로
        """
        file_path = folder / "readme.md"

        content_lines = [
            f"# {repo_name} - README",
            "",
            "---",
            "",
        ]

        if readme.has_readme:
            content_lines.append(readme.content)
        else:
            content_lines.append("*README가 없거나 내용을 가져올 수 없습니다.*")

        content_lines.append("")

        content = "\n".join(content_lines)
        file_path.write_text(content, encoding="utf-8")
        logger.debug(f"readme.md 저장: {file_path}")
        return file_path.resolve()

    def save_details(self, folder: Path, details: RepoDetails, repo_name: str) -> Path:
        """상세 정보를 details.md로 저장.

        내용: 언어 비율 테이블, 라이선스, 토픽, 기여자 수, 이슈 수

        Args:
            folder: 저장할 폴더 경로
            details: 레포 상세 정보
            repo_name: 레포 이름

        Returns:
            저장된 파일 경로
        """
        file_path = folder / "details.md"

        content_lines = [
            f"# {repo_name} - 상세 정보",
            "",
            "## 언어 비율",
            "",
        ]

        # 언어 비율 테이블
        if details.languages_breakdown:
            content_lines.extend([
                "| 언어 | 비율 |",
                "|------|------|",
            ])
            for lang, percentage in details.languages_percentage.items():
                content_lines.append(f"| {lang} | {percentage}% |")
        else:
            content_lines.append("*언어 정보 없음*")

        content_lines.extend([
            "",
            "## 프로젝트 정보",
            "",
            f"- **주 언어**: {details.language or '알 수 없음'}",
            f"- **라이선스**: {details.license_name or '명시되지 않음'}",
            f"- **기본 브랜치**: {details.default_branch}",
            f"- **열린 이슈 수**: {details.open_issues:,}",
            f"- **기여자 수**: {details.contributors_count:,}",
            "",
            "## 토픽",
            "",
        ])

        if details.topics:
            topics_str = ", ".join(f"`{topic}`" for topic in details.topics)
            content_lines.append(topics_str)
        else:
            content_lines.append("*토픽 없음*")

        content_lines.append("")

        content = "\n".join(content_lines)
        file_path.write_text(content, encoding="utf-8")
        logger.debug(f"details.md 저장: {file_path}")
        return file_path.resolve()

    def save_repo_info(self, search_folder: Path, repo_info: RepoInfo) -> Path:
        """레포 전체 정보 저장.

        레포 폴더를 생성하고 basic.md, readme.md, details.md를 저장합니다.

        Args:
            search_folder: 검색 폴더 경로
            repo_info: 레포 통합 정보

        Returns:
            레포 폴더 경로
        """
        # 레포 폴더 생성
        repo_folder = self.create_repo_folder(search_folder, repo_info.full_name)

        # basic.md 저장 (항상)
        self.save_basic(repo_folder, repo_info.basic)

        # readme.md 저장 (README가 있으면)
        if repo_info.readme:
            self.save_readme(repo_folder, repo_info.readme, repo_info.basic.name)

        # details.md 저장 (상세 정보가 있으면)
        if repo_info.details:
            self.save_details(repo_folder, repo_info.details, repo_info.basic.name)

        logger.info(f"레포 정보 저장 완료: {repo_folder}")
        return repo_folder.resolve()

    def save_summary(
        self,
        search_folder: Path,
        params: SearchParams,
        repos: list[RepoInfo],
    ) -> Path:
        """검색 요약 정보를 summary.md로 저장.

        내용: 검색 조건, 전체 레포 목록 테이블

        Args:
            search_folder: 검색 폴더 경로
            params: 검색 파라미터
            repos: 레포 정보 리스트

        Returns:
            저장된 파일 경로
        """
        file_path = search_folder / "summary.md"

        content_lines = [
            "# 검색 결과 요약",
            "",
            f"**검색 일시**: {datetime.now().strftime('%Y-%m-%d %H:%M:%S')}",
            "",
            "## 검색 조건",
            "",
            f"- **검색어**: `{params.query}`",
            f"- **검색 범위**: {', '.join(params.search_in)}",
            f"- **정렬 기준**: {params.sort_by} ({params.order})",
        ]

        # 선택적 필터 조건
        if params.stars_min is not None or params.stars_max is not None:
            stars_range = self._format_range(params.stars_min, params.stars_max)
            content_lines.append(f"- **Stars 범위**: {stars_range}")

        if params.created_after or params.created_before:
            created_range = self._format_date_range(params.created_after, params.created_before)
            content_lines.append(f"- **생성일 범위**: {created_range}")

        if params.pushed_after or params.pushed_before:
            pushed_range = self._format_date_range(params.pushed_after, params.pushed_before)
            content_lines.append(f"- **푸시일 범위**: {pushed_range}")

        if params.topics:
            topics_str = ", ".join(f"`{t}`" for t in params.topics)
            content_lines.append(f"- **토픽 필터**: {topics_str}")

        content_lines.extend([
            "",
            f"## 검색 결과 ({len(repos)}개)",
            "",
            "| # | 레포지토리 | Stars | Forks | 설명 |",
            "|---|-----------|-------|-------|------|",
        ])

        # 레포 목록 테이블
        for idx, repo in enumerate(repos, 1):
            name = repo.full_name
            url = repo.url
            stars = f"{repo.stars:,}"
            forks = f"{repo.basic.forks:,}"
            # 설명이 너무 길면 잘라냄
            desc = repo.basic.description or ""
            if len(desc) > 80:
                desc = desc[:77] + "..."
            # 마크다운 테이블에서 파이프 문자 이스케이프
            desc = desc.replace("|", "\\|")

            content_lines.append(f"| {idx} | [{name}]({url}) | {stars} | {forks} | {desc} |")

        content_lines.append("")

        content = "\n".join(content_lines)
        file_path.write_text(content, encoding="utf-8")
        logger.info(f"summary.md 저장: {file_path}")
        return file_path.resolve()

    def _format_datetime(self, dt: Optional[datetime]) -> str:
        """datetime을 문자열로 포맷팅.

        Args:
            dt: datetime 객체

        Returns:
            포맷팅된 문자열
        """
        if dt is None:
            return "알 수 없음"
        return dt.strftime("%Y-%m-%d %H:%M:%S")

    def _format_range(self, min_val: Optional[int], max_val: Optional[int]) -> str:
        """숫자 범위를 문자열로 포맷팅.

        Args:
            min_val: 최소값
            max_val: 최대값

        Returns:
            포맷팅된 범위 문자열
        """
        if min_val is not None and max_val is not None:
            return f"{min_val:,} ~ {max_val:,}"
        elif min_val is not None:
            return f"{min_val:,} 이상"
        elif max_val is not None:
            return f"{max_val:,} 이하"
        return "전체"

    def _format_date_range(self, after: Optional[object], before: Optional[object]) -> str:
        """날짜 범위를 문자열로 포맷팅.

        Args:
            after: 시작 날짜
            before: 종료 날짜

        Returns:
            포맷팅된 범위 문자열
        """
        if after is not None and before is not None:
            return f"{after} ~ {before}"
        elif after is not None:
            return f"{after} 이후"
        elif before is not None:
            return f"{before} 이전"
        return "전체"
