#!/usr/bin/env bash
# Replay the hand-applied migration scripts on a scratch MariaDB database.
#
#   MYSQL_PWD=... ./scripts/verify-migrations.sh mariadb -h127.0.0.1 -uroot
#   MYSQL_PWD=... ./scripts/verify-migrations.sh docker exec -i -e MYSQL_PWD <container> mariadb -uroot
#
# The arguments are the client command. The password comes from MYSQL_PWD, never from the command line.
#
# 1) refuse a database that already holds tables — the script creates the database and drops nothing
# 2) apply scripts/migration-baseline.sql, then every V<n>__*.sql in numeric order
# 3) apply every script a second time, except the ones NOT_RERUNNABLE lists
#
# The schema it leaves behind is what MigratedSchemaValidationTest compares with the JPA mappings:
#
#   MIGRATED_SCHEMA_JDBC_URL=jdbc:mariadb://127.0.0.1:3306/migration_check MIGRATED_SCHEMA_USERNAME=root \
#   MIGRATED_SCHEMA_PASSWORD=... ./gradlew :infrastructure:test --tests '*MigratedSchemaValidationTest'
set -euo pipefail

DATABASE="${MIGRATION_CHECK_DATABASE:-migration_check}"
# V6 is a plain ADD COLUMN and V11 a DROP COLUMN. A new script joins them only if its header says why it
# cannot be guarded.
NOT_RERUNNABLE="V6 V11"

[ "$#" -gt 0 ] || { echo "FAIL: pass the client command, e.g. mariadb -h127.0.0.1 -uroot"; exit 1; }
case "$DATABASE" in
  "" | *[!A-Za-z0-9_]*) echo "FAIL: MIGRATION_CHECK_DATABASE must be letters, digits and underscores"; exit 1 ;;
esac

client=("$@")
root_dir="$(cd "$(dirname "$0")/.." && pwd)"
migration_dir="$root_dir/application/src/main/resources/db/migration"
baseline="$root_dir/scripts/migration-baseline.sql"

query() { "${client[@]}" --batch --skip-column-names -e "$1"; }

apply() {
  local label="$1" file="$2" output
  if ! output=$("${client[@]}" "$DATABASE" < "$file" 2>&1); then
    echo "FAIL: $label: $output"
    exit 1
  fi
}

script_of() {
  local matches=("$migration_dir"/V"$1"__*.sql)
  [ "${#matches[@]}" -eq 1 ] || { echo "FAIL: ${#matches[@]} scripts are numbered V$1" >&2; exit 1; }
  echo "${matches[0]}"
}

if ! tables=$(query "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = '$DATABASE'" 2>&1); then
  echo "FAIL: cannot reach the database server: $tables"
  exit 1
fi
[ "$tables" = "0" ] || {
  echo "FAIL: database $DATABASE already holds $tables table(s); drop it yourself or set MIGRATION_CHECK_DATABASE"
  exit 1
}
query "CREATE DATABASE IF NOT EXISTS $DATABASE"

versions=$(ls "$migration_dir" | sed -n 's/^V\([0-9][0-9]*\)__.*\.sql$/\1/p' | sort -n | uniq)
[ -n "$versions" ] || { echo "FAIL: no V<n>__*.sql under $migration_dir"; exit 1; }

apply "$(basename "$baseline")" "$baseline"
applied=0
for version in $versions; do
  script=$(script_of "$version")
  apply "$(basename "$script")" "$script"
  applied=$((applied + 1))
done

reapplied=0
for version in $versions; do
  case " $NOT_RERUNNABLE " in *" V$version "*) continue ;; esac
  script=$(script_of "$version")
  apply "$(basename "$script") (second run)" "$script"
  reapplied=$((reapplied + 1))
done

echo "OK: $applied scripts applied to $DATABASE on top of the baseline, $reapplied of them twice"
