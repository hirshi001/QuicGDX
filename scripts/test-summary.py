#!/usr/bin/env python3
"""Sums up the JUnit results every module's tests leave behind, as Markdown.

Usage: scripts/test-summary.py [title]

Written to the file GITHUB_STEP_SUMMARY names, which GitHub shows on the run's page, or printed if there is none.
Each failed test is also reported in the form GitHub turns into an annotation on the pull request.
Always exits with 0: the tests' own step is what fails a build.
"""
import glob
import os
import sys
import xml.etree.ElementTree as ElementTree

title = sys.argv[1] if len(sys.argv) > 1 else "Tests"
modules = {}  # name -> [tests, failed, skipped, seconds]
failures = []  # (module, test, message)
skipped = []  # (module, test, reason)

for path in sorted(glob.glob("*/build/test-results/test/*.xml")):
    module = path.replace("\\", "/").split("/")[0]
    try:
        suite = ElementTree.parse(path).getroot()
    except ElementTree.ParseError:
        failures.append((module, os.path.basename(path), "the results file could not be read"))
        continue
    totals = modules.setdefault(module, [0, 0, 0, 0.0])
    for case in suite.iter("testcase"):
        name = case.get("classname", "").split(".")[-1] + "." + case.get("name", "").replace("()", "")
        totals[0] += 1
        totals[3] += float(case.get("time") or 0)
        problem = case.find("failure")
        if problem is None:
            problem = case.find("error")
        if problem is not None:
            totals[1] += 1
            message = (problem.get("message") or problem.text or "").strip().splitlines()
            failures.append((module, name, message[0][:300] if message else ""))
        elif case.find("skipped") is not None:
            totals[2] += 1
            reason = (case.find("skipped").get("message") or case.find("skipped").text or "").strip().splitlines()
            skipped.append((module, name, reason[0][:200] if reason else ""))


def cell(text):
    return text.replace("|", "\\|").replace("\n", " ")


lines = ["## " + title, ""]
if not modules:
    lines.append("No test results were found: the tests did not run.")
else:
    total = [sum(m[i] for m in modules.values()) for i in range(4)]
    verdict = "failed" if total[1] else "passed"
    lines.append("**%s:** %d tests, %d passed, %d failed, %d skipped, in %.0f seconds of test time."
                 % (verdict.capitalize(), total[0], total[0] - total[1] - total[2], total[1], total[2], total[3]))
    lines += ["", "| Module | Tests | Passed | Failed | Skipped | Seconds |", "|---|---:|---:|---:|---:|---:|"]
    for module, (tests, failed, skips, seconds) in sorted(modules.items()):
        lines.append("| %s | %d | %d | %d | %d | %.1f |" % (module, tests, tests - failed - skips, failed, skips, seconds))
if failures:
    lines += ["", "### Failed", "", "| Module | Test | Why |", "|---|---|---|"]
    lines += ["| %s | `%s` | %s |" % (m, t, cell(w)) for m, t, w in failures]
if skipped:
    lines += ["", "### Skipped", "", "| Module | Test | Why |", "|---|---|---|"]
    lines += ["| %s | `%s` | %s |" % (m, t, cell(w)) for m, t, w in skipped]
text = "\n".join(lines) + "\n"

target = os.environ.get("GITHUB_STEP_SUMMARY")
if target:
    with open(target, "a", encoding="utf-8") as out:
        out.write(text)
    # In the job's log as well, where it can be read without opening the run's page.
    sys.stdout.write(text)
    for module, test, why in failures:
        why = why.replace("%", "%25").replace("\r", "").replace("\n", "%0A")
        print("::error title=%s: %s %s::%s" % (title, module, test, why or "failed"))
else:
    sys.stdout.write(text)
