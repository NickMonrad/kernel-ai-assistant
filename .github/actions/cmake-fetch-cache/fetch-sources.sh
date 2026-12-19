#!/usr/bin/env bash
# Downloads the two FetchContent archives pinned in core/voice/src/main/cpp/CMakeLists.txt (#2779), checks each
# against its pinned SHA-256, and extracts it into <dest>/phonemis and <dest>/verbalis. Used by the
# cmake-fetch-cache composite action on a cache miss, and for manual local runs.
#
# Usage: fetch-sources.sh <path/to/CMakeLists.txt> <dest-dir>
set -euo pipefail

cmakelists=$1
dest=$2

# Reads the value of a `set(NAME value)` line and checks its format before it is used in a URL.
pin() {
  local value
  value=$(sed -n "s/^set($1 \([^ )]*\).*/\1/p" "$cmakelists" | head -n1)
  case "$2" in
    commit) [[ "$value" =~ ^[0-9a-f]{40}$ ]] || { echo "::error::$1 is not a 40-hex commit: '$value'" >&2; exit 1; } ;;
    sha256) [[ "$value" =~ ^[0-9a-f]{64}$ ]] || { echo "::error::$1 is not a 64-hex SHA-256: '$value'" >&2; exit 1; } ;;
  esac
  printf '%s' "$value"
}

# fetch <dir-name> <repo> <commit-var> <sha256-var> <expected file inside the tree, relative to its root>
fetch() {
  local name=$1 repo=$2 commit sha256 out tmp
  commit=$(pin "$3" commit)
  sha256=$(pin "$4" sha256)
  out="$dest/$name"
  if [ -f "$out/$5" ]; then
    echo "$name already present in $out"
    return 0
  fi

  mkdir -p "$dest"
  tmp=$(mktemp -d "$dest/.$name.XXXXXX")
  curl --fail --location --silent --show-error \
    --connect-timeout 30 --retry 5 --retry-delay 5 --retry-all-errors \
    --output "$tmp/archive.tar.gz" \
    "https://github.com/software-mansion-labs/$repo/archive/$commit.tar.gz"
  echo "$sha256  $tmp/archive.tar.gz" | sha256sum -c -
  mkdir "$tmp/src"
  tar -xzf "$tmp/archive.tar.gz" -C "$tmp/src" --strip-components=1
  rm "$tmp/archive.tar.gz"
  if [ ! -f "$tmp/src/$5" ]; then
    echo "::error::$name archive has no $5" >&2
    exit 1
  fi
  rm -rf "$out"
  mv "$tmp/src" "$out"
  rm -rf "$tmp"
  echo "Fetched $name ($commit) into $out"
}

fetch verbalis Verbalis VERBALIS_COMMIT VERBALIS_SHA256 cpp/CMakeLists.txt
fetch phonemis Phonemis PHONEMIS_COMMIT PHONEMIS_SHA256 CMakeLists.txt
