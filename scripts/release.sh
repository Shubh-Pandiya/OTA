#!/usr/bin/env bash
set -euo pipefail

fail() { printf 'Release refused: %s\n' "$*" >&2; exit 1; }
usage() { printf 'Usage: %s phone|desktop X.Y.Z [--dry-run]\n' "$0" >&2; exit 2; }

[ "$#" -ge 2 ] && [ "$#" -le 3 ] || usage
platform=$1
version=$2
mode=${3:-}
[ "$#" -eq 2 ] || [ "$mode" = --dry-run ] || usage
[[ "$version" =~ ^(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})$ ]] || usage
cd -- "$(dirname -- "$0")/.."

tag="$platform-v$version"
case "$platform" in
    phone)
        properties=gradle.properties
        key=otaAndroidVersion
        bundled=app/src/main/assets/whats_new.txt
        notes="app/release-notes/$version.md"
        workflow=android.yml
        assets=("OTA-Business-$version.apk")
        IFS=. read -r major minor patch <<< "$version"
        (( minor < 100 && patch < 100 && major <= 214748 &&
           major * 10000 + minor * 100 + patch <= 2147483647 )) || fail "version cannot be encoded as an Android versionCode"
        ;;
    desktop)
        properties=desktop/gradle.properties
        key=otaDesktopVersion
        bundled=desktop/src/main/resources/whats_new.txt
        notes="desktop/release-notes/$version.md"
        workflow=desktop.yml
        assets=("OTA-Business-$version.msi" "OTA-Business-Setup-$version.exe" "OTA-Business-$version-mac-arm64.dmg")
        ;;
    *) usage ;;
esac
assets+=("SHA256SUMS.txt")

check_inputs() {
    [ -f "$notes" ] && grep -q '[^[:space:]]' "$notes" || fail "add nonempty $notes"
    awk -v version="$version" '
        { gsub(/^[[:space:]]+|[[:space:]]+$/, "") }
        /^[[:space:]]*($|#)/ { next }
        /^-/ { if (matching && $0 ~ /^-[[:space:]]*[^[:space:]]/) found = 1; next }
        { matching = ($0 == version) }
        END { exit !found }
    ' "$bundled" || fail "add $version and at least one nonempty bullet to $bundled"
    current=$(awk -F= -v key="$key" '$1 == key { print $2; count++ } END { if (count != 1) exit 1 }' "$properties") ||
        fail "expected one $key entry in $properties"
    awk -v old="$current" -v new="$version" 'BEGIN {
        if (old !~ /^[0-9]+\.[0-9]+\.[0-9]+$/) exit 1
        split(old, a, "."); split(new, b, ".")
        for (i = 1; i <= 3; i++) if (a[i]+0 != b[i]+0) exit !(b[i]+0 > a[i]+0)
        exit 1
    }' || fail "$version must be higher than $key=$current"
}

test_version() {
    case "$platform" in
        phone) ./gradlew ":app:testDebugUnitTest" "-P$key=$version" --console=plain ;;
        desktop) desktop/gradlew -p desktop test "-P$key=$version" --console=plain ;;
    esac
}

check_inputs
if [ "$mode" = --dry-run ]; then
    printf 'Dry run: %s: %s -> %s (%s)\n' "$properties" "$current" "$version" "$tag"
    test_version
    printf 'Would push main and %s, watch %s, and verify assets:\n' "$tag" "$workflow"
    printf '  %s\n' "${assets[@]}"
    exit 0
fi

repo=Shubh-Pandiya/OTA
author=Shubh-Pandiya
email=108149855+Shubh-Pandiya@users.noreply.github.com
case "$(git remote get-url --push origin)" in
    "https://github.com/$repo.git"|"https://github.com/$repo"|"git@github.com:$repo.git"|"git@github.com:$repo") ;;
    *) fail "origin must push to $repo" ;;
esac
[ "$(gh api --hostname github.com user --jq .login)" = "$author" ] || fail "sign in to gh as $author"
outside_notes=$(git status --porcelain --untracked-files=all -- . ":(exclude,top,literal)$notes" ":(exclude,top,literal)$bundled")
[ -z "$outside_notes" ] || fail "commit or move unrelated worktree changes first"
git pull --rebase --autostash origin main
[ "$(git rev-parse HEAD)" = "$(git rev-parse FETCH_HEAD)" ] || fail "start at origin/main; commit only release files with this script"
check_inputs
if git show-ref --verify --quiet "refs/tags/$tag"; then
    fail "local tag already exists: $tag"
fi
remote_tag=$(git ls-remote --tags origin "refs/tags/$tag")
[ -z "$remote_tag" ] || fail "remote tag already exists: $tag"
test_version

temp_properties=$(mktemp "$properties.XXXXXX")
trap 'rm -f -- "$temp_properties"' EXIT
sed "s/^$key=.*/$key=$version/" "$properties" > "$temp_properties"
cat "$temp_properties" > "$properties"
rm -- "$temp_properties"
trap - EXIT
git add -- "$properties" "$notes" "$bundled"
git -c user.name="$author" -c user.email="$email" commit -m "Release $platform $version" \
    -m 'Co-authored-by: Copilot App <223556219+Copilot@users.noreply.github.com>' -- "$properties" "$notes" "$bundled"
sha=$(git rev-parse HEAD)
git tag "$tag" "$sha"
git -c credential.helper= -c 'credential.helper=!gh auth git-credential' \
    push --atomic origin HEAD:refs/heads/main "refs/tags/$tag"

run_id=
for ((attempt=0; attempt<60; attempt++)); do
    run_id=$(gh run list --repo "$repo" --workflow "$workflow" --branch "$tag" --commit "$sha" \
        --event push --limit 1 --json databaseId --jq '.[0].databaseId // empty')
    [ -z "$run_id" ] || break
    sleep 5
done
[ -n "$run_id" ] || fail "tag pushed, but no CI run found for $tag ($sha)"
gh run watch "$run_id" --repo "$repo" --exit-status
published=$(gh release view "$tag" --repo "$repo" --json assets --jq '.assets[].name')
for asset in "${assets[@]}"; do
    grep -Fxq -- "$asset" <<< "$published" || fail "$tag is missing the expected asset $asset"
done
printf '%s\n' "$published"
