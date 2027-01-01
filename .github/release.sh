#!/usr/bin/env bash
set -euo pipefail

fail() { echo "::error::$*" >&2; exit 1; }
repo="repos/$GITHUB_REPOSITORY"
core=deduplicating-blocking-queue
group=io/github/xuminghai1
central=https://repo.maven.apache.org/maven2
portal=https://central.sonatype.com/api/v1/publisher
out="$RUNNER_TEMP/assets"
bundle="$RUNNER_TEMP/central-bundle.zip"
if [[ $GITHUB_EVENT_NAME == push ]]; then
  [[ $GITHUB_REF == refs/tags/v* ]] || fail "Expected a version tag"
  VERSION=${GITHUB_REF#refs/tags/v}
else
  [[ $GITHUB_REF == refs/heads/main ]] || fail "Dispatch from main"
fi
[[ $VERSION =~ ^[0-9]+\.[0-9]+\.[0-9]+(-(alpha|beta|rc)\.[0-9]+)?$ ]] || fail "Invalid release version"
tag=v$VERSION
name=$core-$VERSION
path=$group/$core/$VERSION

check_ref() {
  local endpoint="git/ref/${1#refs/}" object type sha
  # Branches and lightweight tags point directly to commits. Peel annotated tags.
  while true; do
    object=$(gh api "$repo/$endpoint" --jq '.object | [.type, .sha] | @tsv')
    read -r type sha <<<"$object"
    case $type in
      commit) break ;;
      tag) endpoint="git/tags/$sha" ;;
      *) fail "$1 resolves to an unexpected Git object: $type" ;;
    esac
  done
  [[ $sha == "$GITHUB_SHA" ]] || fail "$1 no longer points at $GITHUB_SHA"
}

check() {
  check_ref "refs/heads/main"
  if [[ $GITHUB_EVENT_NAME == push ]]; then
    check_ref "refs/tags/$tag"
  else
    refs=$(gh api "$repo/git/matching-refs/tags/$tag")
    jq -e --arg ref "refs/tags/$tag" 'all(.[]; .ref != $ref)' <<<"$refs" >/dev/null || fail "Tag already exists"
  fi
  python3 - "$VERSION" <<'PY'
import sys
import xml.etree.ElementTree as ET
for module in ('.', 'queue', 'examples', 'benchmarks', 'benchmarks/tools'):
    pom = ET.parse(module + '/pom.xml')
    if (pom.findtext('{*}version') or pom.findtext('{*}parent/{*}version')) != sys.argv[1]:
        sys.exit('Version mismatch in ' + module)
PY
  grep -Fq "<version>$VERSION</version>" README.md || fail "Update README version"
  ci=$(gh api "$repo/actions/workflows/ci.yml/runs?branch=main&event=push&head_sha=$GITHUB_SHA" |
    jq -er '.workflow_runs[0] | select(.conclusion == "success") | .html_url') || fail "Wait for Correctness on main"
  gh api "$repo/environments/release" |
    jq -e 'any(.protection_rules[]; .type == "required_reviewers" and (.reviewers | length > 0))' >/dev/null ||
    fail "Configure required reviewers on the release environment"
  releases=$(gh api --paginate "$repo/releases" --jq '.[].tag_name')
  if grep -Fxq "$tag" <<<"$releases"; then fail "Release already exists"; fi
  for artifact in "$core" "$core-parent"; do
    status=$(curl -sS -o /dev/null -w '%{http_code}' "$central/$group/$artifact/$VERSION/$artifact-$VERSION.pom")
    [[ $status == 404 ]] || fail "Expected unused $artifact coordinate, got HTTP $status"
  done
  printf 'version=%s\nci=%s\n' "$VERSION" "$ci" >> "$GITHUB_OUTPUT"
  echo "Review $tag at $GITHUB_SHA · $ci" >> "$GITHUB_STEP_SUMMARY"
}

import_signing_key() {
  local armor=${GPG_PRIVATE_KEY:?}
  unset GPG_PRIVATE_KEY
  armor=${armor#$'\xef\xbb\xbf'}
  armor=${armor//\\r\\n/$'\n'}
  armor=${armor//\\n/$'\n'}
  armor=${armor//$'\r\n'/$'\n'}
  armor=${armor#"${armor%%[![:space:]]*}"}
  armor=${armor%"${armor##*[![:space:]]}"}
  [[ $armor == '-----BEGIN PGP PRIVATE KEY BLOCK-----'$'\n'*$'\n''-----END PGP PRIVATE KEY BLOCK-----' ]] ||
    fail "Expected a complete armored private key in release/GPG_PRIVATE_KEY"
  gpg --batch --import <<<"$armor" 2>/dev/null ||
    fail "Invalid OpenPGP data in release/GPG_PRIVATE_KEY. Check the original export."
}

sign() {
  export GNUPGHOME="$RUNNER_TEMP/gnupg"
  mkdir -m700 "$GNUPGHOME" "$out"
  trap 'gpgconf --kill gpg-agent; rm -rf -- "$GNUPGHOME"' EXIT
  import_signing_key
  : "${MAVEN_GPG_PASSPHRASE:?}"
  git archive --prefix="$name/" --format=tar.gz -o "$out/$name.tar.gz" "$GITHUB_SHA"
  git archive --prefix="$name/" --format=zip -o "$out/$name.zip" "$GITHUB_SHA"
  tar xzf "$out/$name.tar.gz" -C "$RUNNER_TEMP"
  cd "$RUNNER_TEMP/$name"
  mvn -B -ntp -Pcentral-release -pl queue -am -Dcentral.skipUpload=true clean deploy
  cp target/central-publishing/central-bundle.zip "$bundle"
  unzip -q "$bundle" -d "$RUNNER_TEMP/signed"
  cd "$RUNNER_TEMP/signed"
  [[ $(find . -type f \( -name '*.pom' -o -name '*.jar' \) | wc -l) == 5 ]]
  for file in "$group/$core-parent/$VERSION/$core-parent-$VERSION.pom" "$path/$name".pom "$path/$name"{,-sources,-javadoc}.jar; do
    gpg --batch --verify "$file.asc" "$file"
    for alg in sha256 sha512 sha1 md5; do
      echo "$(cat "$file.$alg")  $file" | "${alg}sum" -c -
    done
    if [[ $file == *.jar ]]; then cp "$file" "$out/"; fi
  done
  cd "$out"
  sha256sum -- * > SHA256SUMS
}

portal_request() {
  local token
  token=$(printf '%s:%s' "${CENTRAL_USERNAME:?}" "${CENTRAL_PASSWORD:?}" | base64 -w0)
  echo "::add-mask::$token" >&2
  curl -fsS --max-time 180 -X POST -H "Authorization: Bearer $token" "$@"
}

deployment_state() {
  portal_request "$portal/status?id=$DEPLOYMENT" | jq -er .deploymentState
}

wait_for_state() {
  local state
  for ((i=0; i<240; i++)); do
    state=$(deployment_state)
    echo "Central $DEPLOYMENT: $state"
    [[ $state == "$1" ]] && return
    case $state in
      PENDING|VALIDATING|PUBLISHING) sleep 10 ;;
      *) fail "Unexpected Central state: $state" ;;
    esac
  done
  fail "Check Central deployment $DEPLOYMENT before retrying"
}

upload() {
  DEPLOYMENT=$(portal_request -F "bundle=@$bundle" "$portal/upload?name=$name&publishingType=USER_MANAGED")
  [[ $DEPLOYMENT =~ ^[a-fA-F0-9-]{36}$ ]] || fail "Invalid deployment ID"
  echo "deployment=$DEPLOYMENT" >> "$GITHUB_OUTPUT"
  echo "Check deployment $DEPLOYMENT for $tag before approving publication." >> "$GITHUB_STEP_SUMMARY"
}

draft() {
  check_ref "refs/heads/main"
  if [[ $GITHUB_EVENT_NAME == workflow_dispatch ]]; then
    object=$(gh api "$repo/git/tags" -f tag="$tag" -f message="Release $tag" -f object="$GITHUB_SHA" -f type=commit --jq .sha)
    gh api "$repo/git/refs" -f ref="refs/tags/$tag" -f sha="$object" --silent
  fi
  check_ref "refs/tags/$tag"
  flags=()
  if [[ $VERSION == *-* ]]; then flags+=(--prerelease); fi
  gh release create "$tag" "$out"/* --verify-tag --draft "${flags[@]}" --title "$tag" --generate-notes \
    --notes "Java 21 · io.github.xuminghai1:$core:$VERSION · [Correctness]($CI_URL)
Verify the named archives and JARs with SHA256SUMS. The 95% LinkedBlockingQueue target remains unverified."
  echo "digest=$(sha256sum "$out/SHA256SUMS" | cut -d' ' -f1)" >> "$GITHUB_OUTPUT"
}

verify_assets() {
  check_ref "refs/tags/$tag"
  gh release download "$tag" --dir "$out"
  (
    cd "$out"
    echo "$DIGEST  SHA256SUMS" | sha256sum -c -
    sha256sum -c SHA256SUMS
    [[ $(find . -mindepth 1 | wc -l) == 6 ]]
  )
}

consumer() {
  for ((i=0; i<40; i++)); do
    if curl -fsS -o /dev/null "$central/$path/$name.jar" &&
       curl -fsS -o /dev/null "$central/$group/$core-parent/$VERSION/$core-parent-$VERSION.pom"; then
      cache=$(mktemp -d)
      mvn -B -ntp -U -C -f docs/release-check/pom.xml "-Dqueue.version=$VERSION" "-Dmaven.repo.local=$cache" verify
      cmp "$out/$name.jar" "$cache/$path/$name.jar"
      return
    fi
    sleep 20
  done
  fail "Central download not yet available"
}

case $1 in
  check) check ;;
  sign) sign ;;
  upload) upload ;;
  draft) draft ;;
  verify-draft) verify_assets ;;
  publish)
    state=$(deployment_state)
    case $state in
      PENDING|VALIDATING) wait_for_state VALIDATED ;;
      VALIDATED|PUBLISHING|PUBLISHED) ;;
      *) fail "Deployment is not ready: $state" ;;
    esac
    case $(deployment_state) in
      VALIDATED) portal_request "$portal/deployment/$DEPLOYMENT" ;;
      PUBLISHING|PUBLISHED) ;;
      *) fail "Deployment is not ready" ;;
    esac
    wait_for_state PUBLISHED ;;
  consumer) consumer ;;
  public)
    out="$RUNNER_TEMP/rechecked"
    verify_assets
    out="$RUNNER_TEMP/public"
    verify_assets
    mkdir "$RUNNER_TEMP/tar" "$RUNNER_TEMP/zip"
    tar xzf "$out/$name.tar.gz" -C "$RUNNER_TEMP/tar"
    unzip -q "$out/$name.zip" -d "$RUNNER_TEMP/zip"
    diff -qr "$RUNNER_TEMP/tar" "$RUNNER_TEMP/zip"
    (
      unset GH_TOKEN
      cd "$RUNNER_TEMP/tar/$name"
      mvn -B -ntp verify
    )
    export GH_REPO="$GITHUB_REPOSITORY"
    draft_status=$(gh release view "$tag" --json isDraft --jq .isDraft)
    if [[ $draft_status == true ]]; then
      gh release edit "$tag" --draft=false
    fi
    out="$RUNNER_TEMP/public-after"
    verify_assets ;;
  *) fail "Unknown release step" ;;
esac
