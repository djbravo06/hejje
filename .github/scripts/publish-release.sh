#!/usr/bin/env bash
# Publish or update a Release with asset files on either GitHub or Forgejo.
# Usage:
#   publish-release.sh <tag> <title> <notes-file> <prerelease:true|false> <file1> [file2 ...]
set -euo pipefail

TAG="$1"
TITLE="$2"
NOTES_FILE="$3"
PRERELEASE="$4"
shift 4
FILES=("$@")

SERVER_URL="${GITHUB_SERVER_URL%/}"
REPO="${GITHUB_REPOSITORY}"
TOKEN="${GH_TOKEN:-${GITHUB_TOKEN:-}}"
SHA="${GITHUB_SHA:-}"

if [ -z "$TOKEN" ]; then
  echo "::error::Missing GH_TOKEN / GITHUB_TOKEN for publishing release."
  exit 1
fi

if [ "$SERVER_URL" = "https://github.com" ] && command -v gh >/dev/null 2>&1; then
  # On GitHub: create the release if missing, then upload/replace assets.
  if gh release view "$TAG" --repo "$REPO" >/dev/null 2>&1; then
    if [ "${#FILES[@]}" -gt 0 ]; then
      gh release upload "$TAG" "${FILES[@]}" --repo "$REPO" --clobber
    fi
  else
    PRE_FLAG=()
    if [ "$PRERELEASE" = "true" ]; then PRE_FLAG=(--prerelease); fi
    gh release create "$TAG" "${FILES[@]}" \
      --repo "$REPO" \
      --title "$TITLE" \
      --notes-file "$NOTES_FILE" \
      --target "$SHA" \
      "${PRE_FLAG[@]}"
  fi
  echo "Release ready: ${SERVER_URL}/${REPO}/releases/tag/${TAG}"
  exit 0
fi

# On Forgejo (or when gh CLI isn't available): use the Forgejo/Gitea v1 REST API.
API="${SERVER_URL}/api/v1/repos/${REPO}/releases"
AUTH="Authorization: token ${TOKEN}"

RELEASE_ID="$(
  curl -fsS -H "$AUTH" "${API}/tags/${TAG}" 2>/dev/null \
    | python3 -c "import json,sys; print(json.load(sys.stdin).get('id',''))" 2>/dev/null \
    || true
)"

if [ -z "$RELEASE_ID" ]; then
  PAYLOAD="$(python3 - "$TAG" "$TITLE" "$NOTES_FILE" "$PRERELEASE" "$SHA" <<'PY'
import json, pathlib, sys
tag, title, notes_file, pre, sha = sys.argv[1:6]
body = pathlib.Path(notes_file).read_text(encoding="utf-8") if pathlib.Path(notes_file).is_file() else ""
print(json.dumps({
    "tag_name": tag,
    "target_commitish": sha,
    "name": title,
    "body": body,
    "draft": False,
    "prerelease": pre.lower() == "true",
}))
PY
)"
  RELEASE_ID="$(
    curl -fsSL -X POST \
      -H "$AUTH" \
      -H "Content-Type: application/json" \
      -d "$PAYLOAD" \
      "$API" \
      | python3 -c "import json,sys; print(json.load(sys.stdin)['id'])"
  )"
fi

for f in "${FILES[@]}"; do
  [ -f "$f" ] || { echo "::error::Asset file not found: $f"; exit 1; }
  NAME="$(basename "$f")"
  # Remove existing asset with same name (best effort) so re-runs stay idempotent.
  EXISTING_ID="$(
    curl -fsS -H "$AUTH" "${API}/${RELEASE_ID}/assets" 2>/dev/null \
      | python3 -c "import json,sys; name=sys.argv[1]; print(next((str(a['id']) for a in json.load(sys.stdin) if a.get('name')==name), ''))" "$NAME" 2>/dev/null \
      || true
  )"
  if [ -n "$EXISTING_ID" ]; then
    curl -fsS -X DELETE -H "$AUTH" "${API}/${RELEASE_ID}/assets/${EXISTING_ID}" >/dev/null || true
  fi
  echo "Uploading asset ${NAME} to release ${TAG}..."
  curl -fsSL -X POST \
    -H "$AUTH" \
    -F "attachment=@${f}" \
    "${API}/${RELEASE_ID}/assets?name=${NAME}" >/dev/null
done

echo "Release ready: ${SERVER_URL}/${REPO}/releases/tag/${TAG}"
