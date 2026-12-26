#!/usr/bin/env bash
# Gives a version that was published to Google Play its tag and its GitHub Release. Both can run again safely.
# Usage: TAG=... android-release.sh tag
#        TAG=... APK=... TRACK=... android-release.sh release
set -euo pipefail

push_tag() {
  local head existing
  head=$(git rev-parse HEAD)
  existing=$(git ls-remote origin "refs/tags/$TAG" | cut -f 1)
  if [ -z "$existing" ]; then
    git push origin "$head:refs/tags/$TAG"
  elif [ "$existing" = "$head" ]; then
    echo "::notice::$TAG already exists"
  else
    echo "::error::$TAG already exists on another commit, $existing"
    exit 1
  fi
}

create_release() {
  local file assets previous args
  file=$(basename "$APK")
  [ -s "$APK" ] || { echo "::error::$file is missing"; exit 1; }

  # An interrupted run can leave a draft, or a release without the file.
  if assets=$(gh release view "$TAG" --json isDraft,assets --jq '(.isDraft | tostring), .assets[].name'); then
    if [ "${assets%%$'\n'*}" = "false" ] && grep -qxF "$file" <<< "$assets"; then
      echo "::notice::The release $TAG already has $file"
      return
    fi
    gh release upload "$TAG" "$APK" --clobber
    gh release edit "$TAG" --draft=false
    return
  fi

  args=(--title "Android ${TAG#android-v}" --verify-tag --generate-notes)
  # The newest Android version on an earlier commit. GitHub would pick a release of any app in this repository.
  if previous=$(git describe --tags --abbrev=0 --first-parent --match 'android-v*' HEAD^ 2>/dev/null); then
    args+=(--notes-start-tag "$previous")
  fi
  case "$TRACK" in
    internal | alpha) args+=(--prerelease) ;;
  esac
  gh release create "$TAG" "$APK" "${args[@]}" --notes "This APK is signed with our upload key, and Google Play signs its version with another key. To switch between the two, uninstall the app first. That removes your widgets, keys and settings."
}

case "${1:-}" in
  tag) push_tag ;;
  release) create_release ;;
  *) echo "Usage: $0 tag|release" >&2; exit 2 ;;
esac
