#!/usr/bin/env bash
# Decide whether a release tag is a pre-release.
# Usage: tools/release_tag.sh <tag>
# Tag pushes are pre-release only for -rc, -beta, -alpha and -ui tags.
set -euo pipefail
TAG="${1:?release tag required}"
case "$TAG" in
  *-rc|*-rc.*|*-beta|*-beta.*|*-alpha|*-alpha.*|*-ui|*-ui.*) echo true ;;
  *) echo false ;;
esac
