#!/bin/bash
root="/tmp/cas-service-registry-git"
seed="${root}/seed"
echo -e "Creating the git repository that holds registered services at ${root}/remote.git"
rm -Rf "${root}"
mkdir -p "${root}"
git init --quiet --bare --initial-branch=production "${root}/remote.git" || exit 1
git clone --quiet "${root}/remote.git" "${seed}" 2>/dev/null || exit 1
git -C "${seed}" symbolic-ref HEAD refs/heads/production

function commitGitServiceRegistryChanges() {
  git -C "${seed}" add -A
  git -C "${seed}" -c user.name=CAS -c user.email=cas@apereo.org -c commit.gpgsign=false \
    commit --quiet -m "$1" || exit 1
}

function writeGitRegisteredService() {
  cat > "${seed}/production/$1-$2.json" <<JSON
{
  "@class": "org.apereo.cas.services.CasRegisteredService",
  "serviceId": "^https://localhost:9859/anything/$1",
  "name": "$1",
  "id": $2
}
JSON
}

mkdir -p "${seed}/production"
writeGitRegisteredService "GitTagged" 3003
commitGitServiceRegistryChanges "Service only the tag holds"
echo "Tagging the first commit as production, the name of the branch CAS reads"
git -C "${seed}" -c tag.gpgsign=false tag production || exit 1

rm -f "${seed}/production/GitTagged-3003.json"
writeGitRegisteredService "GitProductionOne" 3001
writeGitRegisteredService "GitProductionTwo" 3002
commitGitServiceRegistryChanges "Services of the production branch"
git -C "${seed}" push --quiet origin refs/heads/production:refs/heads/production refs/tags/production:refs/tags/production || exit 1
echo "Remote branch production: $(git --git-dir "${root}/remote.git" ls-tree -r --name-only refs/heads/production | tr '\n' ' ')"
echo "Remote tag production: $(git --git-dir "${root}/remote.git" ls-tree -r --name-only refs/tags/production | tr '\n' ' ')"
unset -f commitGitServiceRegistryChanges writeGitRegisteredService
