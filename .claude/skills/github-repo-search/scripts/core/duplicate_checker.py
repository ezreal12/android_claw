import json
import logging
from datetime import datetime
from pathlib import Path
from typing import Optional


logger = logging.getLogger(__name__)


class DuplicateChecker:
    """중복 검색 방지 관리자"""

    HISTORY_FILE = ".collected_repos.json"

    def __init__(self, output_dir: Path):
        self.output_dir = output_dir
        self.history_file = output_dir / self.HISTORY_FILE
        self.history = self._load_history()

    def _load_history(self) -> dict:
        """이력 파일 로드"""
        if self.history_file.exists():
            try:
                with open(self.history_file, "r", encoding="utf-8") as f:
                    return json.load(f)
            except Exception as e:
                logger.warning(f"이력 파일 로드 실패: {e}")

        return {"repos": {}, "last_updated": None}

    def _save_history(self):
        """이력 파일 저장"""
        self.history["last_updated"] = datetime.now().isoformat()

        self.output_dir.mkdir(parents=True, exist_ok=True)
        with open(self.history_file, "w", encoding="utf-8") as f:
            json.dump(self.history, f, indent=2, ensure_ascii=False)

    def is_duplicate(self, repo_full_name: str) -> bool:
        """중복 여부 확인"""
        return repo_full_name in self.history["repos"]

    def get_existing_folder(self, repo_full_name: str) -> Optional[str]:
        """기존 수집 폴더 경로 반환"""
        if repo_full_name in self.history["repos"]:
            return self.history["repos"][repo_full_name].get("folder")
        return None

    def filter_new_repos(self, repos: list, action: str = "skip") -> list:
        """중복 레포 필터링 (action: skip, overwrite, ask)"""
        if action == "overwrite":
            return repos
        if action == "ask":
            return repos

        # skip
        new_repos = []
        skipped = 0

        for repo in repos:
            if self.is_duplicate(repo.full_name):
                skipped += 1
            else:
                new_repos.append(repo)

        if skipped > 0:
            logger.info(f"이미 수집된 {skipped}개 레포 건너뜀")
            print(f"ℹ️  이미 수집된 {skipped}개 레포 건너뜀")

        return new_repos

    def mark_collected(self, repo_full_name: str, folder: str):
        """수집 완료 기록"""
        self.history["repos"][repo_full_name] = {
            "collected_at": datetime.now().isoformat(),
            "folder": folder
        }
        self._save_history()

    def mark_multiple_collected(self, repos_folders: list[tuple[str, str]]):
        """여러 레포 수집 완료 기록"""
        for repo_full_name, folder in repos_folders:
            self.history["repos"][repo_full_name] = {
                "collected_at": datetime.now().isoformat(),
                "folder": folder
            }
        self._save_history()
