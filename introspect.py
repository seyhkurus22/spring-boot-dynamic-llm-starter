"""
LLM Introspection Script — Fully Automatic
============================================
Reads ambiguity test cases directly from the Spring Boot project's YAML files
and finds the LLM-generated Java source in ./generated-classes/, then asks
Gemini to reflect on its own disambiguation choices.

API Key Resolution (in order of priority):
  1. Command-line argument:  python3 introspect.py YOUR_API_KEY
  2. Environment variable:   export GEMINI_API_KEY=YOUR_API_KEY
  3. application.yml:        gemini.api-key in src/main/resources/application.yml

Output: introspection_report.md in the project root
"""

import json
import os
import sys
import time
import glob
import re
import urllib.request
import urllib.error

try:
    import yaml
except ImportError:
    print("Installing PyYAML...")
    import subprocess
    subprocess.check_call([sys.executable, "-m", "pip", "install", "pyyaml", "--quiet"])
    import yaml


# ── Locate project root ────────────────────────────────────────────────────────
SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))


def find_project_root() -> str:
    """Walk up from script location to find pom.xml"""
    path = SCRIPT_DIR
    for _ in range(5):
        if os.path.exists(os.path.join(path, "pom.xml")):
            return path
        path = os.path.dirname(path)
    return SCRIPT_DIR


PROJECT_ROOT = find_project_root()


# ── API Key ────────────────────────────────────────────────────────────────────
def get_api_key() -> str:
    if len(sys.argv) > 1 and not sys.argv[1].startswith("-"):
        return sys.argv[1]
    key = os.environ.get("GEMINI_API_KEY", "")
    if key:
        return key
    # Try application.yml
    for candidate in [
        os.path.join(PROJECT_ROOT, "src", "main", "resources", "application.yml"),
        os.path.join(SCRIPT_DIR, "application.yml"),
    ]:
        if os.path.exists(candidate):
            with open(candidate, "r") as f:
                content = f.read()
            # Find gemini block and its api-key
            in_gemini = False
            for line in content.splitlines():
                stripped = line.strip()
                if stripped == "gemini:":
                    in_gemini = True
                elif in_gemini and stripped.startswith("api-key:"):
                    val = stripped.split("api-key:", 1)[1].strip()
                    if val and not val.startswith("${"):
                        return val
                elif in_gemini and stripped and not line.startswith(" ") and not line.startswith("\t"):
                    in_gemini = False
    print("ERROR: No Gemini API key found.")
    print("Provide it in one of three ways:")
    print("  1. python3 introspect.py YOUR_API_KEY")
    print("  2. export GEMINI_API_KEY=YOUR_API_KEY")
    print("  3. Set gemini.api-key in src/main/resources/application.yml (no ${} placeholder)")
    sys.exit(1)


GEMINI_API_KEY = get_api_key()
GEMINI_URL = (
    f"https://generativelanguage.googleapis.com/v1beta/models/"
    f"gemini-2.5-flash:generateContent?key={GEMINI_API_KEY}"
)


# ── Read testcases.dir from application.yml ────────────────────────────────────
def get_testcases_dir() -> str:
    yml_path = os.path.join(PROJECT_ROOT, "src", "main", "resources", "application.yml")
    if os.path.exists(yml_path):
        with open(yml_path, "r") as f:
            data = yaml.safe_load(f)
        tc = data.get("testcases", {}).get("dir", "src/main/resources/test-cases")
        return os.path.join(PROJECT_ROOT, tc)
    return os.path.join(PROJECT_ROOT, "src", "main", "resources", "test-cases")


# ── Load YAML test cases ───────────────────────────────────────────────────────
def load_yaml_tests(testcases_dir: str, prefix: str = "ambiguity") -> list:
    """Load all ambiguity-*.yaml files.
    Searches the configured dir first, then all sibling dirs under resources/."""
    resources_root = os.path.join(PROJECT_ROOT, "src", "main", "resources")

    # Collect all candidate directories
    search_dirs = [testcases_dir]
    if os.path.exists(resources_root):
        for entry in sorted(os.listdir(resources_root)):
            full = os.path.join(resources_root, entry)
            if os.path.isdir(full) and full not in search_dirs:
                search_dirs.append(full)

    files = []
    for d in search_dirs:
        matches = sorted(glob.glob(os.path.join(d, f"{prefix}*.yaml")))
        if matches:
            files = matches
            if d != testcases_dir:
                print(f"  (found in {os.path.relpath(d, PROJECT_ROOT)} "
                      f"instead of configured dir)")
            break

    if not files:
        print(f"No {prefix}*.yaml files found in any of:")
        for d in search_dirs:
            print(f"  {d}")
        print("Make sure the ambiguity test YAML files exist under src/main/resources/")
        sys.exit(1)

    tests = []
    for filepath in files:
        with open(filepath, "r", encoding="utf-8") as f:
            data = yaml.safe_load(f)

        name = os.path.splitext(os.path.basename(filepath))[0]
        full_class = data.get("fullClassName", "")
        class_simple = full_class.split(".")[-1] if full_class else name

        # Build test scenario summary
        scenarios = []
        for t in data.get("tests", []):
            method = t.get("methodName", "")
            args = t.get("args", [])
            expected = t.get("expectedResult", None)
            scenarios.append({
                "method": method,
                "args": args,
                "expected": expected,
            })

        tests.append({
            "name": name,
            "filepath": filepath,
            "prompt": data.get("prompt", ""),
            "fullClassName": full_class,
            "classSimpleName": class_simple,
            "scenarios": scenarios,
        })

    return tests


# ── Find generated Java source ─────────────────────────────────────────────────
def find_generated_java(class_simple_name: str):
    """
    Search ./generated-classes/**/ClassName.java
    Returns the content of the most recently modified match.
    """
    generated_root = os.path.join(PROJECT_ROOT, "generated-classes")
    if not os.path.exists(generated_root):
        return None

    pattern = os.path.join(generated_root, "**", f"{class_simple_name}.java")
    matches = glob.glob(pattern, recursive=True)

    if not matches:
        return None

    # Pick the most recently modified file
    latest = max(matches, key=os.path.getmtime)
    with open(latest, "r", encoding="utf-8", errors="replace") as f:
        return f.read()


# ── Format test results for the prompt ────────────────────────────────────────
def format_scenarios(scenarios: list[dict]) -> str:
    lines = []
    for s in scenarios:
        lines.append(
            f"  - {s['method']}({s['args']}) -> expected: {s['expected']}"
        )
    return "\n".join(lines)


# ── Gemini API ─────────────────────────────────────────────────────────────────
def call_gemini(prompt_text: str, max_tokens: int = 4000, retries: int = 3) -> str:
    body = {
        "contents": [{"parts": [{"text": prompt_text}]}],
        "generationConfig": {"temperature": 0.3, "maxOutputTokens": max_tokens},
    }
    data = json.dumps(body).encode("utf-8")
    req = urllib.request.Request(
        GEMINI_URL,
        data=data,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    for attempt in range(retries):
        try:
            with urllib.request.urlopen(req, timeout=40) as resp:
                result = json.loads(resp.read().decode("utf-8"))
                return result["candidates"][0]["content"]["parts"][0]["text"]
        except urllib.error.HTTPError as e:
            err_body = e.read().decode()
            if e.code == 429:
                wait = 30
                print(f"\n  Rate limited (429). Waiting {wait}s...", end="", flush=True)
                time.sleep(wait)
            else:
                print(f"\n  HTTP error {e.code}: {err_body[:300]}")
                raise
        except Exception as e:
            print(f"\n  Error: {e}")
            if attempt < retries - 1:
                time.sleep(10)
            else:
                raise
    return "ERROR: Could not get a response after retries."


# ── Per-test introspection prompt ──────────────────────────────────────────────
def build_per_test_prompt(test: dict, java_source) -> str:
    scenarios_text = format_scenarios(test["scenarios"])

    java_section = ""
    if java_source:
        # Trim very long files to the most relevant part
        trimmed = java_source[:3000] + ("\n... [truncated]" if len(java_source) > 3000 else "")
        java_section = f"""
The following Java code was actually generated by an LLM for this prompt:

```java
{trimmed}
```
"""
    else:
        java_section = "\n(No generated Java source was found for this test.)\n"

    return f"""You are being asked to reflect on LLM code generation behavior.

A developer gave an LLM the following prompt to implement a Java method:

--- ORIGINAL PROMPT ---
{test['prompt']}
--- END PROMPT ---

The test cases were:
{scenarios_text}
{java_section}
Please answer these three questions clearly and concisely:

1. WHY would an LLM choose the implementation shown (or a plausible simpler interpretation \
if no source is available)? What specific words or phrases in the prompt lead to that choice?

2. What is the KEY AMBIGUITY in the prompt — what information was missing or unclear that \
forced the LLM to make an assumption?

3. How should the prompt have been written to unambiguously lead to the correct implementation? \
Write a concrete improved version of the requirement text.

Be honest and specific. Point to the exact words that caused the ambiguity."""


# ── Synthesis prompt ───────────────────────────────────────────────────────────
def build_synthesis_prompt(tests: list[dict]) -> str:
    summary = ""
    for t in tests:
        summary += f"\n### {t['classSimpleName']} ({t['name']})\n"
        summary += f"Prompt (first 300 chars): {t['prompt'][:300]}...\n"
        summary += f"Test scenarios:\n{format_scenarios(t['scenarios'])}\n"

    return f"""You have analyzed {len(tests)} ambiguous Java method prompts where an LLM \
produced syntactically correct but mathematically incorrect implementations.

Here is a summary of all cases:
{summary}

Now answer these questions for a research paper:

1. What PATTERNS do you see across these failures? Group them by type.

2. What does this reveal about how LLMs interpret natural language descriptions \
of numerical/mathematical methods?

3. What are the GENERAL RULES a developer should follow when writing prompts for \
numerical Java methods? Give at least 5 concrete rules with examples.

4. Is there a fundamental limitation — i.e., are there cases where no prompt \
engineering can disambiguate, and the only solution is to provide the formula explicitly?

Be specific, structured, and honest."""


# ── Main ───────────────────────────────────────────────────────────────────────
def main():
    print("=" * 60)
    print("LLM Introspection Script — Fully Automatic")
    print(f"Project root: {PROJECT_ROOT}")
    print("=" * 60)

    # 1. Find test cases directory
    testcases_dir = get_testcases_dir()
    print(f"Test cases dir: {testcases_dir}")

    # 2. Load all ambiguity YAML files
    tests = load_yaml_tests(testcases_dir, prefix="ambiguity")
    print(f"Found {len(tests)} ambiguity test file(s):\n")
    for t in tests:
        java = find_generated_java(t["classSimpleName"])
        status = "✓ java found" if java else "✗ no java"
        print(f"  {t['name']} ({t['classSimpleName']}) — {status}")

    print()

    # 3. Query Gemini for each test
    results = []
    for i, test in enumerate(tests):
        print(f"[{i+1}/{len(tests)}] {test['name']}")
        java_source = find_generated_java(test["classSimpleName"])
        prompt = build_per_test_prompt(test, java_source)
        print("  Calling Gemini...", end=" ", flush=True)
        response = call_gemini(prompt)
        print("done.")
        results.append({"test": test, "java_source": java_source, "response": response})
        if i < len(tests) - 1:
            time.sleep(4)

    # 4. Synthesis
    print(f"\n[Synthesis] Asking Gemini for cross-case patterns...")
    synthesis = call_gemini(build_synthesis_prompt(tests), max_tokens=5000)
    print("done.")

    # 5. Write report
    report_lines = [
        "# LLM Introspection Report",
        "",
        f"Gemini 2.5 Flash was asked to reflect on its disambiguation choices",
        f"for **{len(tests)} ambiguity test case(s)** found in `{os.path.relpath(testcases_dir, PROJECT_ROOT)}`.",
        "",
        "---",
        "",
    ]

    for r in results:
        t = r["test"]
        report_lines += [
            f"## {t['classSimpleName']} (`{t['name']}`)",
            "",
            "### Original Prompt",
            "```",
            t["prompt"],
            "```",
            "",
            "### Test Scenarios",
            "```",
            format_scenarios(t["scenarios"]),
            "```",
            "",
        ]
        if r["java_source"]:
            trimmed = r["java_source"][:2000] + ("\n... [truncated for brevity]" if len(r["java_source"]) > 2000 else "")
            report_lines += [
                "### Generated Java Source (trimmed)",
                "```java",
                trimmed,
                "```",
                "",
            ]
        report_lines += [
            "### Gemini's Self-Reflection",
            "",
            r["response"],
            "",
            "---",
            "",
        ]

    report_lines += [
        "## Cross-Case Synthesis",
        "",
        synthesis,
        "",
    ]

    report = "\n".join(report_lines)
    out_path = os.path.join(PROJECT_ROOT, "introspection_report.md")
    with open(out_path, "w", encoding="utf-8") as f:
        f.write(report)

    print(f"\n✓ Report saved to: {os.path.relpath(out_path)}")
    print(f"  {len(tests)} test cases analyzed, {len(report)} chars written.")


if __name__ == "__main__":
    main()