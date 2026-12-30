#!/bin/sh
# Opens the issue and the pull request that tools/new_versions.py prepared (.github/workflows/new-versions.yml).
#   sh tools/open_proposal.sh <directory>
# Runs in a checkout of the commit the proposal was made from. The markers go into the issue last: without them the next
# run reports the same versions again, so a failure here is never lost. The issue of a failed run is closed.
set -eu
dir=$1
title=$(cat "$dir/title.txt")

url=$(gh issue create --title "$title" --body-file "$dir/issue.md" --assignee KangWooJu --label feature)
number=${url##*/}
echo "$url"
trap '[ $? = 0 ] || gh issue close "$number" --reason "not planned" --comment "This run failed. The next run opens a new issue."' EXIT

if [ -f "$dir/pr.md" ]; then
  branch="$number-feat-register-versions"
  git switch -q -c "$branch"
  git apply --index "$dir/changes.patch"
  git -c user.name="github-actions[bot]" -c user.email="41898282+github-actions[bot]@users.noreply.github.com" \
    commit -q -m "$title"
  gh auth setup-git
  git push -q origin "$branch"
  sed "s/#ISSUE/#$number/" "$dir/pr.md" > "$dir/pr-final.md"
  gh pr create --base dev --head "$branch" --title "#$number $title" --body-file "$dir/pr-final.md" \
    --assignee KangWooJu --label feature
fi

cat "$dir/issue.md" "$dir/markers.txt" > "$dir/issue-final.md"
gh issue edit "$number" --body-file "$dir/issue-final.md"
