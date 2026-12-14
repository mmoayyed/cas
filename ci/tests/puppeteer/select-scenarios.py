#!/usr/bin/env python3
"""
Selects the puppeteer scenarios a functional test run should execute, as a JSON array printed on standard output.

    select-scenarios.py [--regex REGEX] [--changed-files FILE] [--all] [--smoke FILE]

1. Scenarios are the folders under ci/tests/puppeteer/scenarios that hold a script.json and whose name matches the
   regular expression (whole name, ignoring case, as the puppeteerScenarios Gradle task does).
2. Scenarios run.sh would skip on a Linux CI runner anyway are left out, so they cost no job: a disabled scenario,
   one that needs an environment variable (a secret) that is not set, and one outside its conditions.runsOn window.
3. With --changed-files, the scenarios are narrowed to those the changed files can affect, plus the smoke scenarios.
   A change that may affect any scenario (core, api, webapp and build files, the puppeteer harness, or a support module
   every web application includes) selects every scenario. Unit tests, documentation (and its ci/docs tooling) and
   agent files affect none.
   A support module change selects the scenarios whose dependencies include that module or any module that depends on
   it. A change under ci/tests/<folder> selects the scenarios whose files refer to that folder, directly or through
   another ci/tests script. Anything the rules do not know selects every scenario.

What was selected and why is written to the GitHub step summary when GITHUB_STEP_SUMMARY is set, and to standard error.
"""
import argparse
import datetime
import json
import os
import re
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
SCENARIOS_DIR = os.path.join(ROOT, "ci", "tests", "puppeteer", "scenarios")
MODULE_GROUPS = ("api", "core", "support", "webapp")
DEPENDENCY_LINE = re.compile(
    r"^\s*(api|implementation|compileOnly|runtimeOnly|provided)\s*\(?\s*project\(\s*(?:path\s*:\s*)?[\"'](:[^\"']+)[\"']")
WEBAPP_CONVENTIONS = os.path.join(ROOT, "buildSrc", "src", "main", "groovy",
                                  "org.apereo.cas.webapp-dependencies-conventions.gradle")
# Web applications the functional tests never build; the native one includes modules dynamically for AOT.
EXCLUDED_WEBAPPS = {":webapp:cas-server-webapp-native"}

IGNORED_PREFIXES = ("docs/", "ci/docs/", ".claude/", ".idea/", ".well-known/", "style/", "etc/loadtests/", ".github/")
IGNORED_FILES = {".gitignore", ".gitattributes", ".codespellrc", "LICENSE", "NOTICE", "lombok.config"}
EVERYTHING_PATHS = (".github/workflows/functional-tests.yml",)


def log(message):
    print(message, file=sys.stderr)


def read_json(path):
    with open(path, encoding="utf-8") as stream:
        return json.load(stream)


def list_scenarios(regex):
    pattern = re.compile(regex, re.IGNORECASE)
    scenarios = []
    for name in sorted(os.listdir(SCENARIOS_DIR)):
        if os.path.isfile(os.path.join(SCENARIOS_DIR, name, "script.json")) and pattern.fullmatch(name):
            scenarios.append(name)
    return scenarios


def is_within_run_window(runs_on, now):
    """Mirrors the conditions.runsOn check of run.sh, such as 'MWF 3pm 3am', in UTC."""
    parts = runs_on.split()
    if len(parts) != 3:
        return True
    days, start, end = parts
    day_numbers = {"M": 1, "T": 2, "W": 3, "R": 4, "F": 5, "S": 6, "U": 7}
    allowed_days = {day_numbers[letter] for letter in days if letter in day_numbers}

    def to_24h(value):
        hour = int(re.sub(r"[^0-9]", "", value) or 0)
        if "pm" in value and hour != 12:
            hour += 12
        elif "am" in value and hour == 12:
            hour = 0
        return hour

    start_hour, end_hour = to_24h(start), to_24h(end)
    day, hour = now.isoweekday(), now.hour
    previous_day = 7 if day == 1 else day - 1
    if start_hour == end_hour:
        return day in allowed_days
    if start_hour < end_hour:
        return day in allowed_days and start_hour <= hour < end_hour
    return (hour >= start_hour and day in allowed_days) or (hour < end_hour and previous_day in allowed_days)


def skip_reason(config, now):
    if str(config.get("enabled", True)).lower() == "false":
        return "disabled"
    conditions = config.get("conditions") or {}
    required = [name.strip() for name in str(conditions.get("env") or "").split(",") if name.strip()]
    missing = [name for name in required if not os.environ.get(name)]
    if missing:
        return "missing environment variables " + ", ".join(missing)
    runs_on = conditions.get("runsOn")
    if runs_on and not is_within_run_window(str(runs_on), now):
        return "outside its run window " + str(runs_on)
    return None


def project_dependencies():
    graph = {}
    for group in MODULE_GROUPS:
        group_dir = os.path.join(ROOT, group)
        if not os.path.isdir(group_dir):
            continue
        for module in os.listdir(group_dir):
            build_file = os.path.join(group_dir, module, "build.gradle")
            if not os.path.isfile(build_file):
                continue
            dependencies = set()
            with open(build_file, encoding="utf-8") as stream:
                for line in stream:
                    match = DEPENDENCY_LINE.match(line)
                    if match and "configuration" not in line:
                        dependencies.add(match.group(2))
            graph[":%s:%s" % (group, module)] = dependencies
    return graph


def closure(roots, graph):
    seen, pending = set(), list(roots)
    while pending:
        project = pending.pop()
        if project not in seen:
            seen.add(project)
            pending.extend(graph.get(project, ()))
    return seen


def baseline_projects(graph):
    """Projects every web application the functional tests build includes, whatever the scenario asks for."""
    roots = {project for project in graph if project.startswith(":webapp:") and project not in EXCLUDED_WEBAPPS}
    if os.path.isfile(WEBAPP_CONVENTIONS):
        with open(WEBAPP_CONVENTIONS, encoding="utf-8") as stream:
            for line in stream:
                match = DEPENDENCY_LINE.match(line)
                if match:
                    roots.add(match.group(2))
    return closure(roots, graph)


def dependents_of(changed, graph):
    reverse = {}
    for project, dependencies in graph.items():
        for dependency in dependencies:
            reverse.setdefault(dependency, set()).add(project)
    return closure(changed, reverse)


def scenario_projects(config, all_projects):
    names = []
    for key, value in config.items():
        if (key == "dependencies" or re.fullmatch(r"instance\d+", key)) and value:
            dependencies = value if key == "dependencies" else (value or {}).get("dependencies", "")
            names.extend(name.strip() for name in str(dependencies or "").split(",") if name.strip())
    projects = set()
    for name in names:
        pattern = re.compile("cas-server-%s|cas-server-core-%s|cas-server-support-%s" % (name, name, name))
        projects.update(project for project in all_projects if pattern.fullmatch(project.split(":")[-1]))
    return projects


def ci_folder_references(folder):
    """Scenarios whose files refer to ci/tests/<folder>, directly or through scripts of other ci/tests folders."""
    tests_dir = os.path.join(ROOT, "ci", "tests")
    targets, pending, scenarios = set(), [folder], set()
    while pending:
        current = pending.pop()
        if current in targets:
            continue
        targets.add(current)
        needle = "ci/tests/%s/" % current
        for other in os.listdir(tests_dir):
            other_dir = os.path.join(tests_dir, other)
            if other in ("puppeteer", current) or not os.path.isdir(other_dir):
                continue
            if any(needle in text for text in read_texts(other_dir)):
                pending.append(other)
    for name in os.listdir(SCENARIOS_DIR):
        texts = read_texts(os.path.join(SCENARIOS_DIR, name))
        if any("ci/tests/%s/" % target in text for target in targets for text in texts):
            scenarios.add(name)
    return scenarios


TEXT_CACHE = {}


def read_texts(directory):
    if directory not in TEXT_CACHE:
        texts = []
        for current, _, files in os.walk(directory):
            for file_name in files:
                if file_name.endswith((".sh", ".json", ".js", ".yml", ".yaml", ".env", "Dockerfile")):
                    try:
                        with open(os.path.join(current, file_name), encoding="utf-8", errors="replace") as stream:
                            texts.append(stream.read())
                    except OSError:
                        pass
        TEXT_CACHE[directory] = texts
    return TEXT_CACHE[directory]


def affected_scenarios(changed_files, scenarios, configs):
    """Returns (scenarios, reasons), or (None, reason) when every scenario is affected."""
    graph = project_dependencies()
    baseline = baseline_projects(graph)
    changed_modules, selected, reasons = set(), set(), []
    for path in changed_files:
        parts = path.split("/")
        if path in EVERYTHING_PATHS:
            return None, "%s changed" % path
        if path in IGNORED_FILES or path.endswith(".md") or path.startswith(IGNORED_PREFIXES) or "/src/test/" in path:
            continue
        if path.startswith("ci/tests/puppeteer/scenarios/") and len(parts) > 5:
            selected.add(parts[4])
            continue
        if path.startswith("ci/tests/puppeteer/"):
            return None, "the puppeteer harness changed (%s)" % path
        if path.startswith("ci/tests/") and len(parts) > 3:
            referring = ci_folder_references(parts[2])
            selected.update(referring)
            reasons.append("%s is used by %d scenario(s)" % (path, len(referring)))
            continue
        if parts[0] in MODULE_GROUPS and len(parts) > 2:
            project = ":%s:%s" % (parts[0], parts[1])
            if project not in graph or parts[0] != "support" or project in baseline:
                return None, "%s changed, which every web application includes" % project
            changed_modules.add(project)
            continue
        return None, "%s changed" % path
    if changed_modules:
        affected = dependents_of(changed_modules, graph)
        if affected & baseline:
            return None, "a module every web application includes depends on %s" % ", ".join(sorted(changed_modules))
        for name in scenarios:
            if scenario_projects(configs[name], graph.keys()) & affected:
                selected.add(name)
        reasons.append("support modules changed: %s" % ", ".join(sorted(changed_modules)))
    return selected, reasons


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--regex", default=os.environ.get("SCENARIO_REGEX") or ".*")
    parser.add_argument("--changed-files", help="file listing the changed paths, one per line")
    parser.add_argument("--smoke", default=os.path.join(os.path.dirname(__file__), "smoke-scenarios.txt"))
    arguments = parser.parse_args()

    now = datetime.datetime.now(datetime.timezone.utc)
    scenarios = list_scenarios(arguments.regex)
    configs, runnable, skipped = {}, [], []
    for name in scenarios:
        configs[name] = read_json(os.path.join(SCENARIOS_DIR, name, "script.json"))
        reason = skip_reason(configs[name], now)
        if reason:
            skipped.append((name, reason))
        else:
            runnable.append(name)

    summary = ["### Puppeteer scenarios", "",
               "%d scenario(s) match `%s`; %d would be skipped by run.sh." % (len(scenarios), arguments.regex, len(skipped))]
    selection = runnable
    if arguments.changed_files:
        with open(arguments.changed_files, encoding="utf-8") as stream:
            changed = [line.strip() for line in stream if line.strip()]
        affected, reasons = affected_scenarios(changed, runnable, configs)
        if affected is None:
            summary.append("Running every scenario: %s." % reasons)
        else:
            smoke = []
            if os.path.isfile(arguments.smoke):
                with open(arguments.smoke, encoding="utf-8") as stream:
                    smoke = [line.strip() for line in stream if line.strip() and not line.startswith("#")]
            selection = sorted(name for name in runnable if name in affected or name in smoke)
            summary.append("Running %d scenario(s) for %d changed file(s), smoke scenarios included." % (len(selection), len(changed)))
            summary.extend("- %s" % reason for reason in reasons)
    else:
        summary.append("Running every scenario.")
    if skipped:
        summary.extend(["", "<details><summary>Skipped scenarios</summary>", ""])
        summary.extend("- %s: %s" % (name, reason) for name, reason in skipped)
        summary.extend(["", "</details>"])

    text = "\n".join(summary) + "\n"
    log(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as stream:
            stream.write(text)
    print(json.dumps(selection))


if __name__ == "__main__":
    main()
