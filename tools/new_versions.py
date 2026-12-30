#!/usr/bin/env python3
"""Prepare the weekly issue and pull request for new Spring versions (.github/workflows/new-versions.yml).

    python3 tools/new_versions.py <output directory> [spring-boot-3.5.13]

Without a version it registers every new patch in the working tree, except those an earlier issue of the workflow names.
A given version skips that check. It writes to the output directory, and nothing when there is nothing to report:
  title.txt    title of the issue, commit and pull request
  issue.md     issue text
  markers.txt  what the issue reports; the workflow adds it to the issue last, so that a failed run is tried again
  pr.md        pull request text, only when a version was registered; #ISSUE stands for the issue number

It reads GitHub only. Needs the gh CLI and GITHUB_REPOSITORY.
"""

import datetime
import os
import re
import sys
from pathlib import Path

import register_version as tool

BOT = "github-actions[bot]"
MARKER = re.compile(r"<!-- ((?:new-version|new-line|support-ended):[\w.-]+) -->")
BRANCH = re.compile(r"\d+-feat-register-versions")


def reported(issues):
    """Markers of earlier issues. Anyone can open an issue in a public repository, so only the workflow's own count."""
    return {
        marker for issue in issues if issue["user"]["login"] == BOT for marker in MARKER.findall(issue["body"] or "")
    }


def pending(pulls):
    """Whether a pull request of the workflow is still open; a second one would change the same NOTICE lines."""
    return any(pull["user"]["login"] == BOT and BRANCH.fullmatch(pull["head"]["ref"]) for pull in pulls)


def notices(found):
    """{marker: text} of what a person has to look at."""
    result = {}
    for item in found["newLines"]:
        name = f"{tool.NAMES[item['project']]} {item['line']}"
        result[f"new-line:{item['project']}-{item['line']}"] = (
            f"{name} is a new line (newest release {item['version']}). Check the source layout and the parser profile, "
            "then register the first version by hand."
        )
    for item in found["withoutRule"]:
        result[f"new-version:{item['project']}-{item['version']}"] = (
            f"{tool.NAMES[item['project']]} {item['version']} has the older source layout, which the tool cannot read."
        )
    for item in found["supportEnded"]:
        result[f"support-ended:{item['project']}-{item['line']}"] = (
            f"Commercial support of {tool.NAMES[item['project']]} {item['line']} ended on {item['ended']}, "
            f"by the dates read on {tool.SUPPORT_CHECKED}. Decide what happens to its Packs."
        )
    return result


def register(root, versions):
    """Register (project, version) pairs, oldest first; return ({name: summary}, {name: reason it failed})."""
    done, failed = {}, {}
    for project, version in reversed(versions):
        name = f"{tool.NAMES[project]} {version}"
        try:
            done[name] = tool.add(root, project, version)
        except tool.Stop as stop:
            failed[name] = str(stop)
    return done, failed


def title(done, failed, notes):
    if len(done) > 4:
        # GitHub refuses long titles
        return f"feat: register {len(done)} Spring versions"
    if done:
        return "feat: register " + " and ".join(", ".join(done).rsplit(", ", 1))
    return f"chore: look at {len(failed) + len(notes)} new entries about Spring versions"


def issue(done, failed, notes):
    parts = ["## 💡 Summary", "", "The weekly check for new Spring releases found something new."]
    if done:
        parts += ["", "## ✅ Registered in the pull request", "", *(f"- [ ] {name}" for name in done)]
    if failed:
        parts += ["", "## ⚠️ Not registered", "", *(f"- {name}: {reason}" for name, reason in failed.items())]
    if notes:
        parts += ["", "## 🔎 To decide", "", *(f"- {text}" for text in notes)]
    return "\n".join(
        [
            *parts,
            "",
            "To reject what this issue names, close it and its pull request. The check does not report it again.",
            "While the pull request is open, later versions wait.",
            "To register a version anyway, run the workflow by hand with that version.",
            "",
        ]
    )


def pull_request(done):
    return "\n".join(
        [
            "## 🔗 Related Issue",
            "",
            "- Refs #ISSUE",
            "",
            "## 📝 Summary",
            "",
            f"- Registers {', '.join(done)}.",
            "- `tools/register_version.py` wrote every file from the commits behind the tags.",
            "",
            "## 🚀 Key Changes",
            "",
            "\n\n".join(done.values()),
            "",
            "## 💥 Breaking Changes",
            "",
            "- None. The processing configuration hash and the files of other versions stay as they are.",
            "",
            "## 🧪 Verification",
            "",
            "| Check | Command or evidence | Result |",
            "| --- | --- | --- |",
            "| CI | starts after a person approves the workflow run | Not run yet |",
            "| Parser conversion of the new pages | needs a collection | Not run |",
            "",
            "## ⚠️ Risks & Recovery",
            "",
            "- A page the parser cannot convert shows only in the Build, after a collection of about 900 requests.",
            "- Tags can move, and CI does not compare them. Open the tag links above and compare the commits.",
            "",
            "## ✅ Self-Check List",
            "",
            "- [ ] Tag, commit, added and removed pages, and `NOTICE` looked at by a person",
            "- [ ] CI approved and passed",
            "- [ ] After merge: merge report",
            "",
        ]
    )


def pages(path):
    return [item for page in tool.gh(path, "--paginate", "--slurp") for item in page]


def main(root, output, wanted=None):
    if wanted:
        match = re.fullmatch(rf"({'|'.join(tool.NAMES)})-(\d+\.\d+\.\d+)", wanted)
        if not match:
            raise tool.Stop("a version like spring-boot-3.5.13")
        versions, notes = [match.groups()], {}
    else:
        repository = f"repos/{os.environ['GITHUB_REPOSITORY']}"
        known = reported(pages(f"{repository}/issues?state=all&per_page=100"))
        today = datetime.date.today().isoformat()
        found = tool.classify(tool.released(), tool.registered(root), today)
        notes = {marker: text for marker, text in notices(found).items() if marker not in known}
        versions = [(item["project"], item["version"]) for item in found["register"]]
        versions = [item for item in versions if f"new-version:{'-'.join(item)}" not in known]
        if versions and pending(pages(f"{repository}/pulls?state=open&per_page=100")):
            print(f"left for the next run, a pull request is still open: {versions}")
            versions = []

    done, failed = register(root, versions)
    if wanted and failed:
        raise tool.Stop(*failed.values())
    if not done and not failed and not notes:
        print("nothing new")
        return
    markers = [f"new-version:{'-'.join(item)}" for item in versions] + list(notes)
    output.mkdir(parents=True, exist_ok=True)
    texts = {
        "title.txt": title(done, failed, notes) + "\n",
        "issue.md": issue(done, failed, notes.values()),
        "markers.txt": "".join(f"<!-- {marker} -->\n" for marker in markers),
    }
    if done:
        texts["pr.md"] = pull_request(done)
    for name, text in texts.items():
        (output / name).write_text(text, encoding="utf-8")
    print(texts["title.txt"], end="")


if __name__ == "__main__":
    if len(sys.argv) not in (2, 3):
        sys.exit(__doc__)
    try:
        main(tool.ROOT, Path(sys.argv[1]), *sys.argv[2:])
    except (tool.Stop, tool.GitHubError) as error:
        sys.exit(f"stopped: {error}")
