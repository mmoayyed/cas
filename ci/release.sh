#!/bin/bash

RED="\e[31m"
GREEN="\e[32m"
YELLOW="\e[33m"
ENDCOLOR="\e[0m"

casVersion=(`cat ./gradle.properties | grep "version" | cut -d= -f2`)
nextVersion="${casVersion}"
privateRelease="false"
splitRelease="false"
watchOnly="false"
publishingType="AUTOMATIC"

while (("$#")); do
  case "$1" in
  --release-version)
    casVersion=$2
    shift 2
    ;;
  --next-version)
    nextVersion=$2
    shift 2
    ;;
  --publishing-type)
    publishingType=$2
    shift 2
    ;;
  --private)
    privateRelease="true"
    shift 1
    ;;
  --watch)
    watchOnly="true"
    shift 1
    ;;
  --split)
    splitRelease="true"
    shift 1
    ;;
  *)
    echo "Unrecognized option: $1" >&2
    exit 1
    ;;
  esac
done

function sedi() {
  if sed --version >/dev/null 2>&1; then
    sed -i "$@"
  else
    sed -i '' "$@"
  fi
}

function printgreen() {
  printf "☘️  ${GREEN}$1${ENDCOLOR}\n"
}

function printyellow() {
  printf "⚠️  ${YELLOW}$1${ENDCOLOR}\n"
}

function printred() {
  printf "🚨  ${RED}$1${ENDCOLOR}\n"
}

PROGRESS_INTERVAL="${PROGRESS_INTERVAL:-15}"
PROGRESS_SPINNER=(⠋ ⠙ ⠹ ⠸ ⠼ ⠴ ⠦ ⠧ ⠇ ⠏)
PROGRESS_CACHE=""

function publishedModules {
  grep -E '^include "(api|core|support|webapp):' settings.gradle \
    | sed -E 's/.*:([^"]+)".*/\1/' | grep -v '^cas-server-support-shell$'
}

function countSnapshotModules {
  local version="$1" cache="$2" skip="$3"
  local base="https://central.sonatype.com/repository/maven-snapshots/org/apereo/cas"
  local found count latest
  publishedModules | xargs -P 16 -I{} sh -c '
    file="$2/$1"
    if [ -n "$3" ] && [ -f "${file}" ] && [ "$(cat "${file}")" = "$3" ]; then exit 0; fi
    stamp=$(curl -s --max-time 15 "$4/$1/$5/maven-metadata.xml" | grep -o "<timestamp>[^<]*" | cut -d">" -f2)
    [ -n "${stamp}" ] && { echo "${stamp}" > "${file}"; } 2>/dev/null
    exit 0' _ {} "${cache}" "${skip}" "${base}" "${version}"
  found=$(ls "${cache}" | wc -l | tr -d ' ')
  latest=$(cat "${cache}"/* 2>/dev/null | sort | tail -1)
  count=0
  [ "${found}" -gt 0 ] && count=$(cat "${cache}"/* | grep -c "^${latest}$")
  echo "${found} ${count} ${latest:-none}"
}

function countReleaseModules {
  local version="$1" cache="$2"
  local base="https://repo.maven.apache.org/maven2/org/apereo/cas"
  local now
  now=$(date +%s)
  publishedModules | xargs -P 16 -I{} sh -c '
    file="$2/$1"
    [ -f "${file}" ] && exit 0
    code=$(curl -s -o /dev/null -I --max-time 15 -w "%{http_code}" "$3/$1/$4/$1-$4.pom?t=$5")
    [ "${code}" = "200" ] && touch "${file}" 2>/dev/null
    exit 0' _ {} "${cache}" "${base}" "${version}" "${now}"
  ls "${cache}" | wc -l | tr -d ' '
}

function formatDuration {
  local seconds=$1
  if [ "${seconds}" -ge 3600 ]; then
    printf "%d:%02d:%02d" $(( seconds / 3600 )) $(( seconds % 3600 / 60 )) $(( seconds % 60 ))
  else
    printf "%02d:%02d" $(( seconds / 60 )) $(( seconds % 60 ))
  fi
}

function progressBar {
  local count=$1 total=$2 width=${3:-44}
  local partials=("" "▏" "▎" "▍" "▌" "▋" "▊" "▉")
  local green="\e[32m" track="\e[38;5;238m"
  local steps=0 full part filled="" empty="" left right i
  [ "${total}" -gt 0 ] && steps=$(( count * width * 8 / total ))
  [ "${steps}" -gt $(( width * 8 )) ] && steps=$(( width * 8 ))
  full=$(( steps / 8 ))
  part=$(( steps % 8 ))
  for (( i = 0; i < full; i++ )); do filled+="█"; done
  for (( i = full + (part > 0 ? 1 : 0); i < width; i++ )); do empty+="█"; done
  left="${track}"
  right="${track}"
  [ "${steps}" -gt 0 ] && left="${green}"
  [ "${steps}" -ge $(( width * 8 )) ] && right="${green}"
  printf "%b%s\e[0m%b%s" "${left}" "" "${green}" "${filled}"
  [ "${part}" -gt 0 ] && printf "\e[32;48;5;238m%s\e[0m" "${partials[$part]}"
  printf "%b%s%b%s\e[0m" "${track}" "${empty}" "${right}" ""
}

function progressClear {
  printf "\r\e[2K\n\e[2K\n\e[2K\e[2A\r\e[?25h"
}

function followPublish {
  local mode="$1" version="$2" pid="$3"
  local total started now tick=0 frame poller="" pollFile pollTime=0 cache skip
  local found=0 count=0 latest="" baseline="" first="" firstTime=0 rate eta percent polled="" status shown
  total=$(publishedModules | wc -l | tr -d ' ')
  cache=$(mktemp -d "${TMPDIR:-/tmp}/cas-progress.XXXXXX")
  PROGRESS_CACHE="${cache}"
  pollFile="${cache}/.poll"
  started=$(date +%s)
  printf "\e[?25l\n"
  while true; do
    now=$(date +%s)
    if [ -n "${pid}" ] && ! kill -0 "${pid}" 2>/dev/null; then
      break
    fi
    if [ "${mode}" = "snapshot" ] || [ -z "${pid}" ]; then
      if [ -z "${poller}" ] || ! kill -0 "${poller}" 2>/dev/null; then
        if [ -s "${pollFile}" ]; then
          if [ "${mode}" = "snapshot" ]; then
            read -r found count latest < "${pollFile}"
            if [ -z "${polled}" ] && [ "${found}" -gt 0 ] && [ "${count}" -ge "${found}" ]; then
              baseline="${latest}"
            fi
          else
            read -r count < "${pollFile}"
          fi
          polled="yes"
          rm -f "${pollFile}"
          if [ -z "${first}" ] && [ "${latest}" != "${baseline}" -o "${mode}" = "release" ]; then
            first="${count}"
            firstTime="${now}"
          fi
        fi
        if [ $(( now - pollTime )) -ge "${PROGRESS_INTERVAL}" ]; then
          if [ "${mode}" = "snapshot" ]; then
            skip=""
            [ -n "${latest}" ] && [ "${latest}" != "none" ] && [ "${latest}" != "${baseline}" ] && skip="${latest}"
            ( countSnapshotModules "${version}" "${cache}" "${skip}" > "${pollFile}.tmp" && mv "${pollFile}.tmp" "${pollFile}" ) 2>/dev/null &
          else
            ( countReleaseModules "${version}" "${cache}" > "${pollFile}.tmp" && mv "${pollFile}.tmp" "${pollFile}" ) 2>/dev/null &
          fi
          poller=$!
          pollTime="${now}"
        fi
      fi
    fi

    frame="${PROGRESS_SPINNER[$(( tick % ${#PROGRESS_SPINNER[@]} ))]}"
    tick=$(( tick + 1 ))
    shown=0
    if [ -z "${polled}" ] && { [ "${mode}" = "snapshot" ] || [ -z "${pid}" ]; }; then
      status="\e[90mchecking Maven Central...\e[0m"
    elif [ "${mode}" = "release" ] && [ -n "${pid}" ]; then
      status="building and uploading the release bundle"
    elif [ "${mode}" = "snapshot" ] && [ "${found}" -eq 0 ] && [ -z "${pid}" ]; then
      status="no module of this version is on Maven Central yet"
    elif [ "${mode}" = "snapshot" ] && [ "${latest}" = "${baseline}" ] && [ -n "${pid}" ]; then
      status="building; no module uploaded yet"
    elif [ "${mode}" = "snapshot" ] && [ "${latest}" = "${baseline}" ]; then
      status="waiting for a new publish to upload its first module"
    else
      shown="${count}"
      rate=0
      [ $(( now - firstTime )) -gt 0 ] && rate=$(( (count - first) * 60 / (now - firstTime) ))
      eta="--"
      [ "${rate}" -gt 0 ] && eta="$(( (total - count + rate - 1) / rate ))m"
      percent=$(( count * 100 / total ))
      status=$(printf "\e[1m%d%%\e[0m  %d/%d modules  \e[90m%d/min  ETA %s\e[0m" "${percent}" "${count}" "${total}" "${rate}" "${eta}")
    fi
    printf "\r\e[2K  \e[36m%s\e[0m \e[1m%s\e[0m  %b  \e[90m%s\e[0m\n\e[2K  %s\n\e[2K\e[2A\r" \
      "${frame}" "${version}" "${status}" "$(formatDuration $(( now - started )))" "$(progressBar "${shown}" "${total}")"
    if [ -z "${pid}" ] && [ "${shown}" -gt 0 ] && { [ "${count}" -ge "${total}" ] || { [ -n "${baseline}" ] && [ "${count}" -ge "${found}" ]; }; }; then
      break
    fi
    sleep 0.25
  done
  if [ -n "${poller}" ]; then
    pkill -P "${poller}" 2>/dev/null
    kill "${poller}" 2>/dev/null
  fi
  rm -rf "${cache}" 2>/dev/null
  progressClear
  if [ -z "${pid}" ]; then
    printgreen "All ${count} modules of ${version} are on Maven Central ($(formatDuration $(( $(date +%s) - started ))))"
  fi
}

function runWithProgress {
  local mode="$1"
  shift
  if [ ! -t 1 ]; then
    "$@"
    return $?
  fi
  local log pid status started
  log=$(mktemp "${TMPDIR:-/tmp}/cas-${mode}.XXXXXX")
  started=$(date +%s)
  "$@" < /dev/null > "${log}" 2>&1 &
  pid=$!
  trap "kill ${pid} 2>/dev/null; rm -rf \"\${PROGRESS_CACHE}\"; progressClear; printred 'Interrupted; Gradle output is in ${log}'; exit 130" INT TERM HUP
  followPublish "${mode}" "${casVersion}" "${pid}"
  wait "${pid}"
  status=$?
  trap - INT TERM HUP
  if [ "${status}" -eq 0 ]; then
    printgreen "Gradle finished in $(formatDuration $(( $(date +%s) - started ))). Its output is in ${log}"
  else
    printred "Gradle failed after $(formatDuration $(( $(date +%s) - started ))). The last lines of its output follow; all of it is in ${log}"
    tail -n 60 "${log}"
  fi
  return "${status}"
}

function watchPublish {
  local mode="release"
  [[ "${casVersion}" == *-SNAPSHOT ]] && mode="snapshot"
  trap "rm -rf \"\${PROGRESS_CACHE}\"; progressClear; exit 130" INT TERM HUP
  followPublish "${mode}" "${casVersion}" ""
}

function clean {
  ./gradlew clean --parallel -quiet
  [ $? -ne 0 ] && { printred "Gradle clean task failed"; exit 1; }
}

function snapshot() {
  if [[ "${casVersion}" != *SNAPSHOT* ]] ;
  then
      printred "CAS version ${casVersion} MUST be a SNAPSHOT version"
      exit 1
  fi
  printgreen "Publishing CAS SNAPSHOT artifacts. This might take a while..."
  runWithProgress snapshot ./gradlew assemble publishAggregationToCentralSnapshots \
    -x test -x javadoc -x check --parallel --quiet \
    -DskipAot=true -DpublishSnapshots=true -DuploadSnapshotsParallelism="${SNAPSHOT_UPLOAD_PARALLELISM:-8}" --stacktrace \
     --configure-on-demand -DpublishingType="${publishingType}" \
    -DrepositoryUsername="$REPOSITORY_USER" \
    -DrepositoryPassword="$REPOSITORY_PWD"
  if [ $? -ne 0 ]; then
      printred "Publishing CAS SNAPSHOTs failed."
      exit 1
  fi
}

function uploadSplitRelease {
  local bundleDir="build/nmcp/zip"
  local stagingDir="${bundleDir}/staging"
  local maxBundleMb="${SPLIT_BUNDLE_MAX_MB:-100}"
  local maxBundleKb=$(( maxBundleMb * 1024 ))
  local part=0
  local partKb=0
  local artifactDir artifactKb listFile zipFile name token deploymentId

  rm -rf "${stagingDir}" "${bundleDir}"/cas-part-*.lst "${bundleDir}"/cas-part-*.zip
  mkdir -p "${stagingDir}"
  printgreen "Unzipping ${bundleDir}/aggregation.zip..."
  if ! unzip -q "${bundleDir}/aggregation.zip" -d "${stagingDir}"; then
    printred "Unable to unzip ${bundleDir}/aggregation.zip."
    exit 1
  fi

  printgreen "Splitting the release into bundles of at most ${maxBundleMb} MB..."
  while read -r artifactDir; do
    artifactKb=$(du -sk "${stagingDir}/${artifactDir}" | cut -f1)
    if [[ ${part} -eq 0 || ( $(( partKb + artifactKb )) -gt ${maxBundleKb} && ${partKb} -gt 0 ) ]]; then
      part=$(( part + 1 ))
      partKb=0
    fi
    listFile=$(printf "%s/cas-part-%02d.lst" "${bundleDir}" "${part}")
    echo "${artifactDir}" >> "${listFile}"
    partKb=$(( partKb + artifactKb ))
  done < <(cd "${stagingDir}" && find . -type f -name '*.pom' | sed -e 's#^\./##' -e 's#/[^/]*/[^/]*$##' | sort -u)

  for listFile in "${bundleDir}"/cas-part-*.lst; do
    zipFile="${listFile%.lst}.zip"
    if ! (cd "${stagingDir}" && xargs zip -rq "../$(basename "${zipFile}")" < "../$(basename "${listFile}")"); then
      printred "Unable to create ${zipFile}."
      exit 1
    fi
  done

  if ! diff -q \
      <(cd "${stagingDir}" && find . -type f | sed 's#^\./##' | sort) \
      <(for zipFile in "${bundleDir}"/cas-part-*.zip; do unzip -Z1 "${zipFile}"; done | grep -v '/$' | sort) >/dev/null; then
    printred "The split bundles do not hold exactly the files of ${bundleDir}/aggregation.zip."
    exit 1
  fi
  rm -rf "${stagingDir}" "${bundleDir}"/cas-part-*.lst
  ls -lh "${bundleDir}"/cas-part-*.zip

  if [[ "${publishingType}" == "AUTOMATIC" ]]; then
    printyellow "Each bundle is a separate deployment that publishes on its own once validated."
    printyellow "Use --publishing-type USER_MANAGED to publish all of them together from the Central Portal."
  fi

  token=$(printf "%s:%s" "${REPOSITORY_USER}" "${REPOSITORY_PWD}" | base64 | tr -d '\n')
  for zipFile in "${bundleDir}"/cas-part-*.zip; do
    name="Apereo-CAS-${casVersion}-$(basename "${zipFile}" .zip)"
    printgreen "Uploading ${zipFile} ($(du -h "${zipFile}" | cut -f1)) to Maven Central as ${name}..."
    deploymentId=$(curl --silent --show-error --fail-with-body --http1.1 \
      --retry 3 --retry-all-errors --retry-delay 30 \
      --request POST \
      --url "https://central.sonatype.com/api/v1/publisher/upload?publishingType=${publishingType}&name=${name}" \
      --header "Authorization: Bearer ${token}" \
      --form "bundle=@${zipFile}")
    if [ $? -ne 0 ]; then
      printred "Uploading ${zipFile} failed: ${deploymentId}"
      exit 1
    fi
    printgreen "Created deployment ${deploymentId} for ${name}"
  done
}

function publish {
    if [[ "${casVersion}" == *SNAPSHOT* ]]; then
        printred "CAS version ${casVersion} cannot be a SNAPSHOT version"
        exit 1
    fi

    printgreen "Verifying dependency versions for CAS release ${casVersion}..."
    ./gradlew verifyDependencyVersions -x test -x javadoc -x check --parallel
    if [ $? -ne 0 ]; then
        printred "Dependency version verification failed."
        exit 1
    fi
        
    printgreen "Assembling and publishing CAS release ${casVersion}. This might take a while..."
    printgreen "Publishing type is ${publishingType}"

    if [[ "${splitRelease}" == "true" ]]; then
      printgreen "The release is split into multiple bundles."
      task="nmcpZipAggregation"
    else
      task="publishAggregationToCentralPortal"
    fi
    runWithProgress release ./gradlew assemble $task \
      -Pversion="${casVersion}" -PnextVersion="${nextVersion}" \
      --parallel -x test -x check -DprivateRelease=${privateRelease} \
      -DpublishingType="${publishingType}" -DskipAot=true -DpublishReleases=true --stacktrace --quiet \
      -DrepositoryUsername="$REPOSITORY_USER" -DrepositoryPassword="$REPOSITORY_PWD"
    if [ $? -ne 0 ]; then
        printred "Publishing Apereo CAS failed."
        exit 1
    fi
    
    if [[ "${splitRelease}" == "true" ]]; then
      uploadSplitRelease
    fi
    printgreen "Uploaded CAS release ${casVersion} successfully."
    printgreen "Follow it until it is on Maven Central with: ci/release.sh --watch --release-version ${casVersion}"

    if [[ "${privateRelease}" == "true" ]]; then
        printgreen "This is a private release. Skipping Git tagging and GitHub Release creation."
        return 0
    fi
    
    if [[ "$CI" == "true" ]]; then
        git config --global user.email "cas@apereo.org"
        git config --global user.name "Apereo CAS"
    fi

    releaseTag="v${casVersion}"

    printgreen "Removing previous source tree tag ${releaseTag}, if any"
    git tag -d "${releaseTag}" 2>/dev/null
    git push --delete origin "${releaseTag}" 2>/dev/null

    printgreen "Deleting previous GitHub Release for ${releaseTag}, if any"
    gh release delete "${releaseTag}" --cleanup-tag -y --repo "apereo/cas" 2>/dev/null

    printgreen "Tagging the source tree for CAS version ${casVersion}"
    git tag "${releaseTag}" -m "Tagging CAS ${releaseTag} release" && git push origin "${releaseTag}"
    if [ $? -ne 0 ]; then
        printred "Tagging the source tree for CAS version ${casVersion} failed."
        exit 1
    fi

    printgreen "Creating GitHub Release for ${releaseTag}"
    releaseFlags=""
    if [[ "${casVersion}" == *-RC* ]]; then
        releaseFlags="--prerelease"
        printgreen "This is a release candidate, and will be marked as pre-release on GitHub."
    else
        releaseFlags="--latest"
        printgreen "This is a final release, and will be marked as latest on GitHub."
    fi

    currentBranch=$(git branch --show-current)
    if [[ ${currentBranch} == "master" ]]; then
        documentationBranch="development"
    else
        documentationBranch=${currentBranch}
    fi

    changelog=""
    if [[ $casVersion =~ -RC([0-9]+)$ ]]; then
      rc_max=${BASH_REMATCH[1]}

      links=()
      for (( i=1; i<=rc_max; i++ )); do
        links+=( "[RC$i](https://apereo.github.io/cas/${documentationBranch}/release_notes/RC$i.html)" )
      done
      changelog=$(printf '%s\n' "${links[*]// /,}")
      changelog="- Changelog: ${changelog}"
    fi

    currentCommit=$(git rev-parse HEAD)
    printgreen "Current commit is ${currentCommit}"

    printgreen "Checking release tag ${releaseTag} against the previous tag to identify contributors..."
    git fetch --force --tags origin
    git cat-file -t "$releaseTag"
    previousTag=$(git describe --tags --abbrev=0 "${releaseTag}^{}^" 2>/dev/null)
    if [[ -z $previousTag ]]; then
      previousTag=$(
        git tag --sort=-version:refname \
        | awk -v tag="$releaseTag" '
            found { print; exit }
            $0 == tag { found=1 }
          '
      )
    fi
    echo "Previous tag: ${previousTag}. Now looking at commits in range: $previousTag..$releaseTag"
      
    if [[ -n "${previousTag}" && -n "${releaseTag}" ]]; then
      contributors=$(gh api "repos/apereo/cas/compare/$previousTag...$releaseTag" \
        --jq '.commits[] | (.author.login // .commit.author.name)' \
        | sort -u \
        | sed 's/.*/- @&/')
      printgreen "Contributors: ${contributors}"
    else
      printyellow "Previous or current tag is missing; skipping contributor lookup."
    fi
    if [[ -z "${contributors}" ]]; then
      contributors="- No contributors found."
    fi
    
    releaseNotes=$(cat <<EOF
# :star: Release Notes

- [Documentation](https://apereo.github.io/cas/${documentationBranch})
- [Commit Log](https://github.com/apereo/cas/commits/${currentCommit})
- [Maintenance Policy](https://apereo.github.io/cas/developer/Maintenance-Policy.html)
- [Release Policy](https://apereo.github.io/cas/developer/Release-Policy.html)
- [Release Schedule](https://github.com/apereo/cas/milestones)
${changelog}

# :couple: Contributions

Special thanks to the following individuals for their excellent contributions:

${contributors}
EOF
    )
    echo -e "\nRelease Notes:\n${releaseNotes}\n"
    
    gh release create "${releaseTag}" --notes "${releaseNotes}" \
      --title "${releaseTag}" --draft --verify-tag --repo "apereo/cas" ${releaseFlags} \
      "./support/cas-server-support-shell/build/libs/cas-server-support-shell-${casVersion}.jar#CAS Command-line Shell" 
    if [ $? -ne 0 ]; then
        printred "Creating GitHub Release for CAS version ${casVersion} failed."
        exit 1
    fi
    printgreen "Release process for Apereo CAS ${casVersion} completed successfully!"

    echo "Closing milestone v${casVersion} on GitHub..."
    gh api /repos/apereo/cas/milestones \
      --jq ".[] | select(.title == \"${casVersion}\") | .number" |
    while read -r number; do
      gh api \
        --method PATCH \
        /repos/apereo/cas/milestones/${number} \
        -f state=closed
    done

    echo "Updating CAS with the next development version: ${nextVersion}"
    git reset --hard
    sedi "s/^version=.*/version=${nextVersion}/" ./gradle.properties
    if git diff --quiet -- ./gradle.properties; then
      printgreen "No changes detected. The next development version ${nextVersion} is already set."
    else
      git add ./gradle.properties
      git commit -m "Bumping version to ${nextVersion} after release of ${casVersion} [skip ci]"
      versionBranch="release/bump-${currentBranch//\//-}-to-${nextVersion}"
      git switch -c "${versionBranch}"
      if ! git push origin "${versionBranch}"; then
          printred "Pushing the next development version ${nextVersion} failed."
          exit 1
      fi
      if ! gh pr create \
          --base "${currentBranch}" \
          --head "${versionBranch}" \
          --title "Release: Bump version to ${nextVersion}" \
          --body "Bumps the development version to ${nextVersion} after release of ${casVersion}."; then
          printred "Creating the version bump pull request failed."
          exit 1
      fi
    fi
    
    printgreen "You should now publish the release for CAS v${casVersion} on GitHub!"
    exit 0
}

function finished {
    printgreen "Done! The release is now automatically published. There is nothing more for you to do!"
}

function init {
  case "$(uname -s)" in
      Darwin)
        printgreen "Upgrading gh using Homebrew on macOS..."
        brew update
        [ $? -ne 0 ] && { printred "Updating Homebrew failed"; exit 1; }
        brew upgrade gh
        [ $? -ne 0 ] && { printred "Updating gh failed"; exit 1; }
        ;;
      Linux)
        printgreen "Upgrading gh on Debian/Ubuntu-based Linux..."
        sudo apt update
        [ $? -ne 0 ] && { printred "Updating Linux packages failed"; exit 1; }
        sudo apt install --only-upgrade gh -y
        [ $? -ne 0 ] && { printred "Updating gh failed"; exit 1; }
        ;;
  esac
}


if [[ "${watchOnly}" == "true" ]]; then
  watchPublish
  exit $?
fi

if [[ "${casVersion}" == v* ]]; then
    printred "CAS version ${casVersion} is incorrect and likely a tag."
    exit 1
fi

currentCommit="$(git rev-parse HEAD)"

echo -e "\n"
echo "***************************************************************"
printgreen "Welcome to the release process for Apereo CAS ${casVersion}"
printgreen "Current commit: ${currentCommit}"
printgreen "Next development version: ${nextVersion}"
echo -n $(java -version)
echo -e "***************************************************************\n"

if [[ -z $REPOSITORY_USER || -z $REPOSITORY_PWD ]]; then
  printred "Repository username and password are missing."
  printred "Make sure the following environment variables are defined: REPOSITORY_USER and REPOSITORY_PWD"
  exit 1
fi

if [[ "${casVersion}" == *SNAPSHOT* ]]; then
  selection="2"
else
  selection="1"
fi

case "$selection" in
    1)
        clean
        init
        publish
        finished
        ;;
    2)
        snapshot
        finished
        ;;
    *)
        printred "Unable to recognize selection"
        exit 1
        ;;
esac
exit 0
