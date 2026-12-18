#!/usr/bin/env bash
# Each unit rule in scripts/check-string-typography.sh has to catch its own regression and leave
# ordinary counted nouns ("3 сезони", "10 seconds") alone.
set -euo pipefail

readonly checker=scripts/check-string-typography.sh
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
checks=0

expect() {
  local expected=$1 text=$2 actual=0 output
  mkdir -p "$work/values" "$work/values-uk"
  printf '<resources>\n    <string name="sample">%s</string>\n</resources>\n' "$text" > "$work/values-uk/strings.xml"
  printf '<resources/>\n' > "$work/values/strings.xml"
  output="$(RES="$work" "$BASH" "$checker" 2>&1)" || actual=$?
  if [[ "$actual" -ne "$expected" ]]; then
    printf 'Unexpected status %s (expected %s) for "%s": %s\n' "$actual" "$expected" "$text" "$output" >&2
    exit 1
  fi
  checks=$((checks + 1))
}

expect 0 "$(cat <<'TEXT'
3 сезони, 10 seconds, 5 minutes, 8\u00A0МБ, 45\u00A0000, %1$d\u00A0кбіт/\u2060с, %1$d\u00A0×\u00A0%2$d
TEXT
)"
expect 1 'Максимум — 8 МБ.'
expect 1 '%1$d хв'
expect 1 '−10 с'
expect 1 'приблизно 45 000 каналів'
expect 1 '%1$d\u00A0кбіт/с'
expect 1 '%1$d × %2$d'
expect 0 "$(cat <<'TEXT'
%1$d\u00A0kbps, %1$s\u00A0kHz, +10\u00A0sec
TEXT
)"
expect 1 'Імпортовано: %1$d плейлисти'
expect 1 'Знайдено: %1$d із %2$d зразків'
expect 1 'зараз %d відсотків'
expect 0 "$(cat <<'TEXT'
Заблоковані канали (%1$d), %1$d / %2$d, %1$d%%, Доріжка %1$d, %1$d\u00A0хв
TEXT
)"
# A counted noun belongs in <plurals>, where each <item> already agrees with its count.
mkdir -p "$work/values-uk"
printf '<resources>\n    <plurals name="sample">\n        <item quantity="few">%%1$d плейлисти</item>\n    </plurals>\n</resources>\n' \
  > "$work/values-uk/strings.xml"
RES="$work" "$BASH" "$checker" >/dev/null
checks=$((checks + 1))
"$BASH" "$checker" >/dev/null
checks=$((checks + 1))
printf 'check-string-typography-test: OK (%s cases)\n' "$checks"
