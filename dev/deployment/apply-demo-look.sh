#!/usr/bin/env bash
# Gives the SYNTHETIC demo club the colours, style and logo from the look section of the demo config (OpenAPI 1.48.0, accent
# 1.49.0, heading style and button shape 1.50.0), the same as an administrator could under Administration → Settings → Colours, style and logo. Without a look
# section it goes back to the default colours and no logo. Rerun it after changing the section. demo-config.py checks
# the colour (white text on it at 4.5:1; the accent may be any #rrggbb) and the logo (a PNG or JPEG of at most 200 KB, by its first bytes) first.
#   bash dev/deployment/apply-demo-look.sh --synthetic-only          apply it to the running demo
#   bash dev/deployment/apply-demo-look.sh --synthetic-only --sql    only print the SQL (used by CI)
set -euo pipefail
[[ ( $# -eq 1 || ( $# -eq 2 && "${2:-}" == --sql ) ) && "$1" == --synthetic-only ]] ||
  { echo "Usage: bash dev/deployment/apply-demo-look.sh --synthetic-only [--sql]" >&2; exit 2; }
here="$(dirname "$0")"
cfg() { python3 "$here/demo-config.py" get "$1"; }
python3 "$here/demo-config.py" check >/dev/null
colour="$(cfg lookColour)" accent="$(cfg lookAccent)" logo="$(cfg lookLogo)" type="$(cfg lookLogoType)"
heading="$(cfg lookHeading)" buttons="$(cfg lookButtons)"

# The values are safe to place in SQL: the colours are #rrggbb, the type and the two styles one of fixed words, the logo base64.
sql() {
  echo "DO \$\$ BEGIN IF (SELECT count(*) FROM clubs) <> 1 THEN RAISE EXCEPTION 'expected exactly one club'; END IF; END \$\$;"
  if [[ -n "$colour" ]]; then echo "UPDATE clubs SET brand_color = '$colour';"
  else echo "UPDATE clubs SET brand_color = NULL;"; fi
  if [[ -n "$accent" ]]; then echo "UPDATE clubs SET accent_color = '$accent';"
  else echo "UPDATE clubs SET accent_color = NULL;"; fi
  echo "UPDATE clubs SET heading_style = '$heading', button_shape = '$buttons';"
  if [[ -n "$logo" ]]; then
    printf "UPDATE clubs SET logo = decode('%s', 'base64'), logo_type = '%s', logo_version = logo_version + 1;\n" \
      "$(base64 -w0 "$logo")" "$type"
  else
    echo "UPDATE clubs SET logo = NULL, logo_type = NULL, logo_version = logo_version + CASE WHEN logo IS NULL THEN 0 ELSE 1 END;"
  fi
}

if [[ "${2:-}" == --sql ]]; then sql; exit 0; fi
sql | bash "$here/demo-compose.sh" exec -T postgres psql --single-transaction -v ON_ERROR_STOP=1 -q -U openclub -d openclub
echo "Club look applied: colour ${colour:-default}, accent ${accent:-default}, headings $heading, buttons $buttons, logo ${logo:-none}. Reload the app to see it."
