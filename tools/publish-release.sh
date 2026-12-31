#!/usr/bin/env bash
# Invoked from the Actions release job only, after all five APKs verify.
set -euo pipefail
: "${VERSION:?Version required}"
: "${GITHUB_SHA:?Commit SHA required}"
: "${GH_TOKEN:?GitHub token required}"
if [[ "${PERSISTENT_SIGNING:-false}" != true ]]; then
  echo "::error::A verified persistent signing key is required to publish releases."
  exit 1
fi
dir="${1:?Release assets directory required}"
[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
[[ "$GITHUB_SHA" =~ ^[0-9a-f]{40}$ ]]
tag="v$VERSION"
files=()
for abi in universal x86 armeabi-v7a arm64-v8a x86_64; do
  asset="PalmOS-Android-$VERSION-$abi-debug.apk"
  test -s "$dir/$asset"
  files+=("$dir/$asset")
done
test -s "$dir/SHA256SUMS.txt"
(cd "$dir" && sha256sum -c SHA256SUMS.txt)
files+=("$dir/SHA256SUMS.txt")
# Do not roll the published channel back if a newer main commit arrived.
if [[ "$(git ls-remote origin refs/heads/main | cut -f1)" != "$GITHUB_SHA" ]]; then
  echo "Main has advanced; skipping release of an older commit."
  exit 0
fi
work=$(mktemp -d)
notes="$work/notes"
trap 'rm -rf "$work"' EXIT
cat > "$notes" <<EOF
PalmOS Android $VERSION (commit $GITHUB_SHA)

- **Universal**: one APK for all four Android ABIs.
- **x86**: original Dell Venue 7 / other 32-bit Intel Android, API 19+.
- **armeabi-v7a**: older 32-bit ARM Android, API 19+.
- **arm64-v8a**: modern 64-bit ARM Android, API 21+.
- **x86_64**: 64-bit Intel Android, API 21+.

The application ID and private PalmOS data layout remain unchanged. No PalmOS ROM is bundled. These are development builds; hardware testing on every ABI is not implied.
EOF
cat >> "$notes" <<'EOF'

Signed with the original PalmOS development certificate, verified on all five APKs. In-place upgrades require the installed APK to use the same certificate.
EOF

# Versioned release is immutable: a previously published version is never
# overwritten by a later commit or a different signing certificate.
if gh release view "$tag" --json tagName >/dev/null 2>&1; then
  if [[ "$(git ls-remote origin "refs/tags/$tag" | cut -f1)" != "$GITHUB_SHA" ]]; then
    echo "$tag already exists on another commit. Retaining all releases."
    exit 0
  fi
else
  gh release create "$tag" "${files[@]}" --target "$GITHUB_SHA" --title "PalmOS Android $tag" --notes-file "$notes" --latest=false
fi

# Verify the complete published release before deleting any older releases.
# A failed upload, a draft, or an incomplete release must never trigger pruning.
if [[ "$(gh release view "$tag" --json isDraft --jq '.isDraft')" != false ]]; then
  echo "::error::Current release is not published; older releases retained."
  exit 1
fi
published=$(gh release view "$tag" --json assets --jq '.assets[] | select(.size > 0) | .name')
for file in "${files[@]}"; do
  if ! grep -Fxq -- "$(basename "$file")" <<< "$published"; then
    echo "::error::Current release is missing $(basename "$file"); older releases retained."
    exit 1
  fi
done
mkdir "$work/remote"
gh release download "$tag" --dir "$work/remote"
for file in "${files[@]}"; do
  cmp "$file" "$work/remote/$(basename "$file")" || {
    echo "::error::Published asset mismatch. Older releases retained."
    exit 1
  }
done
[[ "$(git ls-remote origin refs/heads/main | cut -f1)" == "$GITHUB_SHA" ]] || exit 0
[[ "$(git ls-remote origin "refs/tags/$tag" | cut -f1)" == "$GITHUB_SHA" ]] || exit 1
gh release edit "$tag" --latest --prerelease=false

# A newer main commit may have arrived while the assets were uploading.
if [[ "$(git ls-remote origin refs/heads/main | cut -f1)" != "$GITHUB_SHA" ]]; then
  echo "Main has advanced; skipping release cleanup."
  exit 0
fi

# Snapshot all pages before deleting anything. Keep drafts and git tags.
old_tags=$(gh api --paginate 'repos/{owner}/{repo}/releases' --jq '.[] | select(.draft == false) | .tag_name')
while IFS= read -r old; do
  [[ -n "$old" && "$old" != "$tag" ]] || continue
  gh release delete "$old" --yes
done <<< "$old_tags"
