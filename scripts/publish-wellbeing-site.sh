#!/usr/bin/env bash
# Builds My Digital Well Being's website (wellbeing/site) and publishes wellbeing/site/dist to the public GitHub Pages
# repo onelifestack/mydigitalwellbeing-site (main branch), as My Battery and Pocketful do.
# The owner's call, at launch: never run it from a worker. The -site repo, Pages and DNS are set up by the owner first
# (wellbeing/site/README.md).
set -euo pipefail
cd "$(dirname "$0")/.."
site_repo="onelifestack/mydigitalwellbeing-site"
# The site makes promises (the privacy policy) that must match the released apps: only from main or a release/X.Y.
branch=$(git rev-parse --abbrev-ref HEAD)
case "$branch" in
  main|release/*) ;;
  *) if [ "${PUBLISH_FROM_BRANCH:-}" != "yes" ]; then
       echo "Publish from main or a release/X.Y branch only (now on $branch; set PUBLISH_FROM_BRANCH=yes if you are sure)." >&2
       exit 1
     fi ;;
esac
# The copy is written for the release and leans on work that may not be merged yet: the owner ticks the list first.
if [ "${LAUNCH_CHECKLIST:-}" != "done" ]; then
  echo "Tick 'Before publishing' in wellbeing/site/README.md first, then run with LAUNCH_CHECKLIST=done." >&2
  exit 1
fi
python3 wellbeing/site/build.py
work=wellbeing/site/.publish
if [ ! -d "$work/.git" ]; then
  git clone -q -c credential.helper='!gh auth git-credential' "https://github.com/$site_repo.git" "$work"
  git -C "$work" config credential.helper '!gh auth git-credential'
fi
git -C "$work" pull -q --ff-only || true
find "$work" -mindepth 1 -maxdepth 1 ! -name .git -exec rm -rf {} +
cp -a wellbeing/site/dist/. "$work"/
src=$(git rev-parse --short HEAD)
cd "$work"
git add -A
if git diff --cached --quiet; then echo "site already up to date"; exit 0; fi
# the commit identity is the one git already has for this folder (the workspace's per-folder identity), none set here
git commit -q -m "Publish site from onelifestack-android $src"
git push -q origin HEAD:main
echo "published"
