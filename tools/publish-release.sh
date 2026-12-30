#!/usr/bin/env bash
# Invoked from the Actions release job only, after all five APKs verify.
set -euo pipefail
: "${VERSION:?Version required}"
: "${GITHUB_SHA:?Commit SHA required}"
: "${GH_TOKEN:?GitHub token required}"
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
notes=$(mktemp)
trap 'rm -f "$notes"' EXIT
cat > "$notes" <<EOF
PalmOS Android $VERSION (commit $GITHUB_SHA)

- **Universal**: one APK for all four Android ABIs.
- **x86**: original Dell Venue 7 / other 32-bit Intel Android, API 19+.
- **armeabi-v7a**: older 32-bit ARM Android, API 19+.
- **arm64-v8a**: modern 64-bit ARM Android, API 21+.
- **x86_64**: 64-bit Intel Android, API 21+.

The application ID and private PalmOS data layout remain unchanged. No PalmOS ROM is bundled. These are development builds; hardware testing on every ABI is not implied.
EOF
if [[ "${PERSISTENT_SIGNING:-false}" != true ]]; then
  cat >> "$notes" <<'EOF'

**Signing warning:** this run uses a temporary CI debug certificate. These APKs are for fresh installations only and cannot update an APK signed with a different key. Do not uninstall an existing PalmOS installation to change keys; that deletes private guest data. For rolling in-place updates, configure the repository's encrypted PALMOS_SIGNING_KEYSTORE_B64 secret using the existing signing key.
EOF
else
  cat >> "$notes" <<'EOF'

Signed using the configured persistent development key. In-place upgrades require the currently installed APK to use the same certificate.
EOF
fi

# Versioned release is immutable: a previously published version is never
# overwritten by a later commit or a different signing certificate.
if gh release view "$tag" --json tagName >/dev/null 2>&1; then
  echo "$tag already published; leaving it unchanged."
else
  gh release create "$tag" "${files[@]}" --target "$GITHUB_SHA" --title "PalmOS Android $tag" --notes-file "$notes" --latest
fi

# Only the explicitly rolling tag moves. Publish the complete new asset set
# before pruning version-specific APKs left by older rolling builds.
if gh release view rolling --json tagName >/dev/null 2>&1; then
  gh release upload rolling "${files[@]}" --clobber
  git push --force origin "$GITHUB_SHA:refs/tags/rolling"
  gh release edit rolling --title "PalmOS Android rolling ($tag)" --notes-file "$notes" --prerelease --latest=false
  while IFS= read -r old; do
    case "$old" in
      PalmOS-Android-*-debug.apk)
        if [[ ! -f "$dir/$old" ]]; then gh release delete-asset rolling "$old" --yes; fi ;;
    esac
  done < <(gh release view rolling --json assets --jq '.assets[].name')
else
  # A previous interrupted run may have created the tag but not the release.
  git push --force origin "$GITHUB_SHA:refs/tags/rolling"
  gh release create rolling "${files[@]}" --verify-tag --title "PalmOS Android rolling ($tag)" --notes-file "$notes" --prerelease --latest=false
fi
