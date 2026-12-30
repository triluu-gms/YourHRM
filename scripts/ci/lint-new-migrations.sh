#!/usr/bin/env bash
# Lints the schema migrations a change ADDS under database/postgresql/migrations (US-TECH-028, ADR-0031):
#   1. file name V<yyyyMMddHHmm>__<what>.sql, version later than every migration of its location in <base>;
#   2. squawk (rules in /.squawk.toml), with --assume-in-transaction unless the file's .sql.conf sets
#      executeInTransaction=false (CREATE INDEX CONCURRENTLY files).
# Merged migrations are never edited, so they are not linted again; a MODIFIED merged migration fails here.
#
# Usage: scripts/ci/lint-new-migrations.sh <base-commit>     (squawk on PATH, or SQUAWK=/path/to/squawk)
set -euo pipefail

base="${1:?usage: $0 <base-commit>}"
squawk="${SQUAWK:-squawk}"
dir="database/postgresql/migrations"
cd "$(git rev-parse --show-toplevel)"

merge_base="$(git merge-base "$base" HEAD)"
status=0

modified="$(git diff --name-only --diff-filter=MRD "$merge_base" HEAD -- "$dir" | grep -E '\.sql(\.conf)?$' || true)"
if [[ -n "$modified" ]]; then
  echo "::error::merged migrations must not be changed (Flyway validates checksums); add a new migration instead:"
  echo "$modified"
  status=1
fi

mapfile -t added < <(git diff --name-only --diff-filter=A "$merge_base" HEAD -- "$dir" | grep -E '\.sql$' || true)
if [[ ${#added[@]} -eq 0 ]]; then
  echo "No new migration files since $merge_base."
  exit "$status"
fi

for f in "${added[@]}"; do
  name="$(basename "$f")"
  location="$(basename "$(dirname "$f")")"
  if [[ ! "$name" =~ ^V([0-9]{12})__[a-z0-9_]+\.sql$ ]]; then
    echo "::error file=$f::migration file name must be V<yyyyMMddHHmm>__<lower_snake_description>.sql"
    status=1
    continue
  fi
  version="${BASH_REMATCH[1]}"
  latest="$(git ls-tree --name-only "$merge_base" "$dir/$location/" 2>/dev/null \
            | sed -nE 's#.*/V([0-9]{12})__.*\.sql$#\1#p' | sort | tail -1)"
  if [[ -n "$latest" && "$version" -le "$latest" ]]; then
    echo "::error file=$f::version $version is not later than $latest, the latest merged migration of '$location'"
    status=1
  fi

  flags=(--assume-in-transaction)
  if [[ -f "$f.conf" ]] && grep -qiE '^\s*executeInTransaction\s*=\s*false' "$f.conf"; then
    flags=(--no-assume-in-transaction)
  fi
  echo "squawk ${flags[*]} $f"
  if ! "$squawk" "${flags[@]}" "$f"; then
    status=1
  fi
done

exit "$status"
