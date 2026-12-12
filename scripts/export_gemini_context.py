#!/usr/bin/env python3
"""
Nezha ROM Kitchen - Gemini x Antigravity Context Sync Exporter.

Generates `out/GEMINI_PROJECT_SYNC.md` combining:
  - `GEMINI.md` shared architecture & anti-hardbrick safety rules
  - Live `git status` and recent `git log` commits
  - Latest `out/nezha_*/BUILD_INFO.txt` and `PREFLASH_CHECK_REPORT.txt` (if built)
  - Ready-to-paste collaboration prompt for Gemini Web / Google AI Studio / Gemini CLI
"""

from __future__ import annotations

import argparse
import subprocess
import sys
from datetime import datetime
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
REPO_ROOT = SCRIPT_DIR.parent


def _git_output(args: list[str]) -> str:
    try:
        return subprocess.check_output(
            ["git", *args], cwd=str(REPO_ROOT), stderr=subprocess.DEVNULL, text=True
        ).strip()
    except Exception:
        return "(git info unavailable)"


def build_sync_bundle(out_file: Path) -> Path:
    ts = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    gemini_md = (REPO_ROOT / "GEMINI.md").read_text(encoding="utf-8") if (REPO_ROOT / "GEMINI.md").is_file() else ""
    git_branch = _git_output(["rev-parse", "--abbrev-ref", "HEAD"])
    git_head = _git_output(["rev-parse", "--short", "HEAD"])
    git_log = _git_output(["log", "-n", "10", "--oneline"])
    git_status = _git_output(["status", "-sb"])

    latest_build_section = "（目前 `out/` 尚無本機建置紀錄）"
    out_root = REPO_ROOT / "out"
    if out_root.is_dir():
        builds = sorted(
            [d for d in out_root.iterdir() if d.is_dir() and (d / "BUILD_INFO.txt").is_file()],
            key=lambda p: p.stat().st_mtime,
            reverse=True,
        )
        if builds:
            b = builds[0]
            b_info = (b / "BUILD_INFO.txt").read_text(encoding="utf-8", errors="ignore").strip()
            preflash = ""
            if (b / "PREFLASH_CHECK_REPORT.txt").is_file():
                preflash = "\n\n### 最新刷前深度體檢報告 (`PREFLASH_CHECK_REPORT.txt`)\n" + (
                    b / "PREFLASH_CHECK_REPORT.txt"
                ).read_text(encoding="utf-8", errors="ignore").strip()
            latest_build_section = f"最新輸出目錄：`{b.name}`\n\n```text\n{b_info}\n```{preflash}"

    content = f"""# Nezha ROM Kitchen — Gemini 聯動同步快照 (`GEMINI_PROJECT_SYNC.md`)

- **產生時間**：{ts}
- **GitHub 倉庫**：`https://github.com/wen2297/nezha-rom-kitchen`
- **目前分支 / Commit**：`{git_branch}` @ `{git_head}`

> **給 Gemini 的接手指令**：
> 你現在與 Antigravity 共同維護這座小米 17 Ultra (`nezha`, SM8850, HyperOS 3/4) 方案 B 官改 ROM 自動建置專案。
> 請嚴格遵守下方 `GEMINI.md` 的「六大防死機與防卡開機鐵律」（絕不鎖 BL、絕不觸碰 `xbl`/`abl`/`tz`/`hyp` 等底層引導分區、固定 `smali -a 34` DEX v040、獨立分區無前綴保留 EROFS SELinux 與 capabilities、修改後必跑 `pytest` 與 `verify_rom_package.py`）。

---

## A. 即時 Git 狀態與近期提交紀錄

### `git status -sb`
```text
{git_status}
```

### 近期 10 筆 Commits (`git log -n 10 --oneline`)
```text
{git_log}
```

---

## B. 本機最新建置與刷前體檢狀態

{latest_build_section}

---

## C. 專案共用規範全文 (`GEMINI.md`)

{gemini_md}
"""
    out_file.parent.mkdir(parents=True, exist_ok=True)
    out_file.write_text(content, encoding="utf-8")
    return out_file


def main() -> int:
    parser = argparse.ArgumentParser(description="Export unified project context snapshot for Gemini collaboration.")
    parser.add_argument(
        "-o",
        "--output",
        type=Path,
        default=REPO_ROOT / "out" / "GEMINI_PROJECT_SYNC.md",
        help="Output markdown snapshot path (default: ./out/GEMINI_PROJECT_SYNC.md)",
    )
    args = parser.parse_args()
    out_path = build_sync_bundle(args.output)
    print(f"[OK] 已產生 Gemini 聯動同步快照: {out_path} ({out_path.stat().st_size} bytes)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
