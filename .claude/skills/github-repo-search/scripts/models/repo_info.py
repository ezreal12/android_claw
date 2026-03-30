"""GitHub 레포지토리 정보 데이터 모델."""
from dataclasses import dataclass, field
from datetime import datetime
from typing import Optional


@dataclass
class RepoBasic:
    """레포지토리 기본 정보.

    Attributes:
        full_name: 전체 레포명 (owner/repo 형식)
        url: GitHub URL
        description: 레포 설명
        stars: 별 수
        forks: 포크 수
        created_at: 생성 일시
        updated_at: 최종 업데이트 일시
    """

    full_name: str
    url: str
    description: Optional[str] = None
    stars: int = 0
    forks: int = 0
    created_at: Optional[datetime] = None
    updated_at: Optional[datetime] = None

    @property
    def owner(self) -> str:
        """레포지토리 소유자 반환."""
        return self.full_name.split("/")[0] if "/" in self.full_name else ""

    @property
    def name(self) -> str:
        """레포지토리 이름 반환."""
        return self.full_name.split("/")[1] if "/" in self.full_name else self.full_name

    @classmethod
    def from_api_response(cls, data: dict) -> "RepoBasic":
        """GitHub API 응답에서 RepoBasic 객체 생성.

        Args:
            data: GitHub API 응답 데이터

        Returns:
            RepoBasic 인스턴스
        """
        created_at = None
        updated_at = None

        if data.get("created_at"):
            created_at = datetime.fromisoformat(data["created_at"].replace("Z", "+00:00"))
        if data.get("updated_at"):
            updated_at = datetime.fromisoformat(data["updated_at"].replace("Z", "+00:00"))

        return cls(
            full_name=data.get("full_name", ""),
            url=data.get("html_url", ""),
            description=data.get("description"),
            stars=data.get("stargazers_count", 0),
            forks=data.get("forks_count", 0),
            created_at=created_at,
            updated_at=updated_at,
        )


@dataclass
class RepoReadme:
    """레포지토리 README 정보.

    Attributes:
        content: README 내용 (마크다운)
    """

    content: Optional[str] = None

    @property
    def has_readme(self) -> bool:
        """README 존재 여부 확인."""
        return self.content is not None and len(self.content.strip()) > 0

    @property
    def content_preview(self) -> str:
        """README 미리보기 (처음 500자)."""
        if not self.content:
            return ""
        return self.content[:500] + ("..." if len(self.content) > 500 else "")


@dataclass
class RepoDetails:
    """레포지토리 상세 정보.

    Attributes:
        language: 주 언어
        languages_breakdown: 언어별 바이트 수 딕셔너리
        license_name: 라이선스 이름
        topics: 토픽 리스트
        contributors_count: 기여자 수
        open_issues: 열린 이슈 수
        default_branch: 기본 브랜치명
    """

    language: Optional[str] = None
    languages_breakdown: dict[str, int] = field(default_factory=dict)
    license_name: Optional[str] = None
    topics: list[str] = field(default_factory=list)
    contributors_count: int = 0
    open_issues: int = 0
    default_branch: str = "main"

    @property
    def languages_percentage(self) -> dict[str, float]:
        """언어별 백분율 계산.

        Returns:
            언어별 백분율 딕셔너리
        """
        total = sum(self.languages_breakdown.values())
        if total == 0:
            return {}
        return {
            lang: round(bytes_count / total * 100, 2)
            for lang, bytes_count in self.languages_breakdown.items()
        }

    @classmethod
    def from_api_response(cls, repo_data: dict, languages_data: Optional[dict] = None) -> "RepoDetails":
        """GitHub API 응답에서 RepoDetails 객체 생성.

        Args:
            repo_data: 레포지토리 API 응답 데이터
            languages_data: languages API 응답 데이터 (선택)

        Returns:
            RepoDetails 인스턴스
        """
        license_info = repo_data.get("license")
        license_name = license_info.get("name") if license_info else None

        return cls(
            language=repo_data.get("language"),
            languages_breakdown=languages_data or {},
            license_name=license_name,
            topics=repo_data.get("topics", []),
            contributors_count=0,  # 별도 API 호출 필요
            open_issues=repo_data.get("open_issues_count", 0),
            default_branch=repo_data.get("default_branch", "main"),
        )


@dataclass
class RepoInfo:
    """레포지토리 통합 정보.

    기본 정보, README, 상세 정보를 통합한 완전한 레포지토리 정보.

    Attributes:
        basic: 기본 정보 (RepoBasic)
        readme: README 정보 (RepoReadme)
        details: 상세 정보 (RepoDetails)
    """

    basic: RepoBasic
    readme: Optional[RepoReadme] = None
    details: Optional[RepoDetails] = None

    @property
    def full_name(self) -> str:
        """전체 레포명 반환."""
        return self.basic.full_name

    @property
    def url(self) -> str:
        """GitHub URL 반환."""
        return self.basic.url

    @property
    def stars(self) -> int:
        """별 수 반환."""
        return self.basic.stars

    @property
    def has_details(self) -> bool:
        """상세 정보 존재 여부."""
        return self.details is not None

    @property
    def has_readme(self) -> bool:
        """README 존재 여부."""
        return self.readme is not None and self.readme.has_readme

    def to_dict(self) -> dict:
        """딕셔너리로 변환.

        Returns:
            레포지토리 정보 딕셔너리
        """
        result = {
            "full_name": self.basic.full_name,
            "url": self.basic.url,
            "description": self.basic.description,
            "stars": self.basic.stars,
            "forks": self.basic.forks,
            "created_at": self.basic.created_at.isoformat() if self.basic.created_at else None,
            "updated_at": self.basic.updated_at.isoformat() if self.basic.updated_at else None,
        }

        if self.readme:
            result["readme"] = self.readme.content

        if self.details:
            result["language"] = self.details.language
            result["languages_breakdown"] = self.details.languages_breakdown
            result["license"] = self.details.license_name
            result["topics"] = self.details.topics
            result["contributors_count"] = self.details.contributors_count
            result["open_issues"] = self.details.open_issues
            result["default_branch"] = self.details.default_branch

        return result

    @classmethod
    def from_dict(cls, data: dict) -> "RepoInfo":
        """딕셔너리에서 RepoInfo 객체 생성.

        Args:
            data: 레포지토리 정보 딕셔너리

        Returns:
            RepoInfo 인스턴스
        """
        created_at = None
        updated_at = None

        if data.get("created_at"):
            created_at = datetime.fromisoformat(data["created_at"])
        if data.get("updated_at"):
            updated_at = datetime.fromisoformat(data["updated_at"])

        basic = RepoBasic(
            full_name=data.get("full_name", ""),
            url=data.get("url", ""),
            description=data.get("description"),
            stars=data.get("stars", 0),
            forks=data.get("forks", 0),
            created_at=created_at,
            updated_at=updated_at,
        )

        readme = None
        if "readme" in data:
            readme = RepoReadme(content=data["readme"])

        details = None
        if any(key in data for key in ["language", "topics", "license", "open_issues"]):
            details = RepoDetails(
                language=data.get("language"),
                languages_breakdown=data.get("languages_breakdown", {}),
                license_name=data.get("license"),
                topics=data.get("topics", []),
                contributors_count=data.get("contributors_count", 0),
                open_issues=data.get("open_issues", 0),
                default_branch=data.get("default_branch", "main"),
            )

        return cls(basic=basic, readme=readme, details=details)
