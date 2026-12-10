#!/usr/bin/env bash
# Worktree clean-up. Dry run by default; --apply deletes. See scripts/cleanup_worktrees.py.
set -euo pipefail
exec python3 "$(dirname "$0")/cleanup_worktrees.py" "$@"
