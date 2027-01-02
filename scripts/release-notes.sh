#!/usr/bin/env bash
#
# Print the release notes for a version, in Markdown, for the GitHub release (which the web app's
# "What's new" dialog also shows).
#
#   scripts/release-notes.sh TAG [PREVIOUS_TAG]
#
# The notes are the CHANGELOG.md section whose heading starts with the tag ("## v1.1.0 — ...") up to
# the next "## " heading. Without one, they list the commit subjects since the previous release.
# Either way they end with the image to pull and a link to the full comparison.
#
# The release commit is TAG, or RELEASE_REF if set (to try it out before tagging: RELEASE_REF=HEAD).
# PREVIOUS_TAG defaults to the newest vX.Y.Z tag before that commit.
set -euo pipefail

tag="${1:?usage: release-notes.sh TAG [PREVIOUS_TAG]}"
ref="${RELEASE_REF:-$tag}"
repo="${GITHUB_REPOSITORY:-X2-Consult/trove}"
image="ghcr.io/$(echo "$repo" | tr '[:upper:]' '[:lower:]')"
cd "$(dirname "${BASH_SOURCE[0]}")/.."

git rev-parse --quiet --verify "$ref^{commit}" >/dev/null || { echo "release-notes: no commit $ref" >&2; exit 1; }
previous="${2:-$(git describe --tags --abbrev=0 --match 'v[0-9]*.[0-9]*.[0-9]*' --exclude '*-*' "$ref^" 2>/dev/null || true)}"

# The section for this tag, without its heading (the release has its own title). Blank lines at the
# start and end are dropped.
section=$(awk -v tag="$tag" '
  /^## / { if (found) exit; if (index($0, "## " tag " ") == 1 || $0 == "## " tag) { found = 1; next } }
  found { print }
' CHANGELOG.md | sed -e '/./,$!d' | sed -e ':a' -e '/^\n*$/{$d;N;ba' -e '}')

if [ -n "$section" ]; then
  printf '%s\n' "$section"
else
  echo "### Changes"
  echo
  if [ -n "$previous" ]; then
    git log --no-merges --reverse --format='- %s' "$previous..$ref"
  else
    git log --no-merges --reverse --format='- %s' "$ref"
  fi
fi

echo
echo "### Docker image"
echo
echo "\`\`\`"
echo "docker pull $image:$tag"
echo "\`\`\`"
if [ -n "$previous" ]; then
  echo
  echo "**Full list of changes:** https://github.com/$repo/compare/$previous...$tag"
fi
