#!/usr/bin/env bash
# Keeps punctuation in the shipped string resources to one form per language, so a screen does not
# show two different apostrophes or dashes side by side. Lint's TypographyQuotes (enabled in
# app/lint.xml) already rejects straight quotes and apostrophes - the form Android's resource
# compiler silently drops when unescaped, which is how "No channels match "%1$s"" reached the
# screen without its quotes. This script covers what that check does not:
#
#   - a spaced hyphen used as a dash (" - ") in any language: every language uses " — ";
#   - «guillemets» in English, which quotes with “ and ”;
#   - the modifier-letter apostrophe ʼ in Ukrainian, which uses ’ everywhere else.
#
# Only text inside <string> and <item> is checked; comments may say anything.
#
# Usage: scripts/check-string-typography.sh (run from the repo root)

set -euo pipefail

RES="app/src/main/res"
# One string value per line: the opening tag, then text up to the next markup.
VALUE='<(string|item)\b[^>]*>[^<]*'

failures=""
check() {
    local description=$1 pattern=$2
    shift 2
    local found
    found=$(grep -HnE "${VALUE}${pattern}" "$@" || true)
    if [ -n "$found" ]; then
        failures+="${description}:"$'\n'"${found}"$'\n'
    fi
}

check "spaced hyphen used as a dash (use \" — \")" ' - ' "$RES"/values*/*.xml
check "guillemet in English (use “ and ”)" '(«|»)' "$RES"/values/*.xml
check "modifier-letter apostrophe in Ukrainian (use ’)" 'ʼ' "$RES"/values-uk/*.xml

if [ -n "$failures" ]; then
    printf 'check-string-typography: FAILED\n%s' "$failures" >&2
    exit 1
fi
echo "check-string-typography: OK"
