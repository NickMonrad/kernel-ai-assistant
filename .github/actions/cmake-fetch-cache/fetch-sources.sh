#!/usr/bin/env bash
# Prepares the two FetchContent archives pinned in core/voice/src/main/cpp/CMakeLists.txt (#2779).
#
# Usage: fetch-sources.sh <path/to/CMakeLists.txt> <archive-dir> <extract-dir>
#
# 1. Downloads an archive into <archive-dir> only when it is missing (a cache miss). Downloads go to a .part file
#    and are renamed only after curl succeeds, so a partial download is never cached.
# 2. On every run, hit or miss, checks the archive against its pinned SHA-256 and fails on a mismatch.
# 3. Extracts the verified archive into a fresh <extract-dir>/<name>.
set -euo pipefail

cmakelists=$1
archive_dir=$2
extract_dir=$3

# Reads the value of a `set(NAME value)` line and checks its format before it is used in a URL or a hash check.
pin() {
  local value
  value=$(sed -n "s/^set($1 \([^ )]*\).*/\1/p" "$cmakelists" | head -n1)
  case "$2" in
    commit) [[ "$value" =~ ^[0-9a-f]{40}$ ]] || { echo "::error::$1 is not a 40-hex commit: '$value'" >&2; exit 1; } ;;
    sha256) [[ "$value" =~ ^[0-9a-f]{64}$ ]] || { echo "::error::$1 is not a 64-hex SHA-256: '$value'" >&2; exit 1; } ;;
  esac
  printf '%s' "$value"
}

# fetch <name> <repo> <commit-var> <sha256-var> <expected file inside the tree, relative to its root>
fetch() {
  local name=$1 repo=$2 commit sha256 archive url out
  commit=$(pin "$3" commit)
  sha256=$(pin "$4" sha256)
  archive="$archive_dir/$name-$commit.tar.gz"
  url="https://github.com/software-mansion-labs/$repo/archive/$commit.tar.gz"

  mkdir -p "$archive_dir"
  if [ -f "$archive" ]; then
    echo "$name archive present in $archive_dir (cache hit)"
  else
    echo "Downloading $name archive (cache miss)"
    curl --fail --location --silent --show-error \
      --connect-timeout 30 --retry 5 --retry-delay 5 --retry-all-errors \
      --output "$archive.part" "$url"
    mv "$archive.part" "$archive"
  fi

  # Every run, hit or miss: a cached archive is only trusted after its pinned hash matches.
  echo "$sha256  $archive" | sha256sum -c -

  out="$extract_dir/$name"
  rm -rf "$out"
  mkdir -p "$out"
  tar -xzf "$archive" -C "$out" --strip-components=1
  if [ ! -f "$out/$5" ]; then
    echo "::error::$name archive has no $5" >&2
    exit 1
  fi
  echo "Verified and extracted $name ($commit) into $out"
}

fetch verbalis Verbalis VERBALIS_COMMIT VERBALIS_SHA256 cpp/CMakeLists.txt
fetch phonemis Phonemis PHONEMIS_COMMIT PHONEMIS_SHA256 CMakeLists.txt
