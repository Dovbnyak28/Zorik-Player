#!/usr/bin/env bash
# Keeps punctuation in the shipped string resources to one form per language, so a screen does not
# show two different apostrophes or dashes side by side. Lint's TypographyQuotes (enabled in
# app/lint.xml) already rejects straight quotes and apostrophes - the form Android's resource
# compiler silently drops when unescaped, which is how "No channels match "%1$s"" reached the
# screen without its quotes. This script covers what that check does not:
#
#   - a spaced hyphen used as a dash (" - ") in any language: every language uses " — ";
#   - «guillemets» in English, which quotes with “ and ”;
#   - the modifier-letter apostrophe ʼ in Ukrainian, which uses ’ everywhere else;
#   - a number and its unit split by an ordinary space ("8 MB", "%1$d kbps", "−10 s"), a digit
#     group split the same way ("45 000"), or "×" between two numbers with ordinary spaces: the
#     line could break there, which at large font sizes left "8" at the end of one line and "MB" at
#     the start of the next. These take a no-break space, written \u00A0;
#   - a per-second unit whose slash the line could break after ("8000 кбіт/" + "с"): these take a
#     word joiner after the slash, written \u2060;
#   - a count in front of a word in a <string> ("%1$d плейлисти"): a <string> has one fixed form,
#     which agrees with some counts and not others ("1 плейлисти", "Imported: 1 playlists"). The
#     sentence goes in <plurals>, one <item> per form. A unit after \u00A0 is not a word here.
#
# Only text inside <string> and <item> is checked; comments may say anything.
#
# Usage: scripts/check-string-typography.sh (run from the repo root)

set -euo pipefail

RES="${RES:-app/src/main/res}"
# [:alpha:] has to know Cyrillic letters, so "10 с" is a unit but "10 сезонів" is not.
export LC_ALL=C.UTF-8
# One string value per line: the opening tag, then text up to the next markup.
VALUE='<(string|item)\b[^>]*>[^<]*'
STRING_VALUE='<string\b[^>]*>[^<]*'

failures=""
check() {
    check_values "$VALUE" "$@"
}
check_values() {
    local value=$1 description=$2 pattern=$3
    shift 3
    local found
    found=$(grep -HnE "${value}${pattern}" "$@" || true)
    if [ -n "$found" ]; then
        failures+="${description}:"$'\n'"${found}"$'\n'
    fi
}

check "spaced hyphen used as a dash (use \" — \")" ' - ' "$RES"/values*/*.xml
check "guillemet in English (use “ and ”)" '(«|»)' "$RES"/values/*.xml
check "modifier-letter apostrophe in Ukrainian (use ’)" 'ʼ' "$RES"/values-uk/*.xml
check "number and unit split by an ordinary space (use \\u00A0)" \
    '([0-9]|%[0-9]\$[ds]) (MB|МБ|GB|ГБ|KB|КБ|fps|kbps|кбіт/с|кбит/с|кадр/с|kHz|кГц|min|хв|мин|sec|s|с)([^[:alpha:]]|$)' \
    "$RES"/values*/*.xml
check "digit group split by an ordinary space (use \\u00A0)" '[0-9] [0-9]{3}([^0-9]|$)' "$RES"/values*/*.xml
check "× between numbers with ordinary spaces (use \\u00A0)" '([0-9d] ×|× [0-9%])' "$RES"/values*/*.xml
check "per-second unit that can break after its slash (use /\\u2060)" '(кбіт|кбит|кадр|kbit|bit)/(s|с)' \
    "$RES"/values*/*.xml
check_values "$STRING_VALUE" "count in front of a word in a <string> (use <plurals>)" '%([0-9]\$)?d [[:alpha:]]' \
    "$RES"/values*/*.xml

if [ -n "$failures" ]; then
    printf 'check-string-typography: FAILED\n%s' "$failures" >&2
    exit 1
fi
echo "check-string-typography: OK"
