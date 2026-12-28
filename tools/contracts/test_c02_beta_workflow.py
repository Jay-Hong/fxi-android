"""Pure-stdlib check of c02-beta-measurement.yml's text: when it runs, what it runs on, and in what order (slice5_detail.r4 D).

Whether GitHub runs it as written stays unknown until its first run.
"""
import os
import re
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SHA = "${{ github.event.pull_request.head.sha }}"
RUNNER = "python3 tools/contracts/s64c_beta_run.py"
AFTER_PREPARE = "if: always() && steps.prepare.outcome == 'success'"


class C02BetaWorkflowTest(unittest.TestCase):
    def setUp(self):
        with open(os.path.join(ROOT, ".github/workflows/c02-beta-measurement.yml"), encoding="utf-8") as f:
            text = "".join(line for line in f if not line.lstrip().startswith("#"))
        self.head, jobs = text.split("\njobs:\n")
        parts = re.split(r"^  (\S+):\n", jobs, flags=re.M)
        self.assertEqual("", parts[0])
        self.jobs = dict(zip(parts[1::2], parts[2::2]))

    def test_only_a_label_on_a_pull_request_starts_it_and_nothing_else_is_allowed(self):
        self.assertEqual(f"""name: C02 Beta Measurement

on:
  pull_request:
    types: [labeled]

concurrency:
  group: c02-beta-{SHA}
  cancel-in-progress: false

permissions:
  contents: read

env:
  S64C_CANDIDATE_SHA: {SHA}
  S64C_RUN_KEY: ${{{{ github.run_id }}}}-${{{{ github.run_attempt }}}}
  PYTHONDONTWRITEBYTECODE: '1'
""", self.head)
        whole = self.head + "".join(self.jobs.values())
        for word in ("secrets", "continue-on-error", "pull_request_target", "github.sha"):
            self.assertNotIn(word, whole)
        # A step's own value would win over these three, on both sides alike.
        for key in ("S64C_CANDIDATE_SHA", "S64C_RUN_KEY", "PYTHONDONTWRITEBYTECODE"):
            for side, body in self.jobs.items():
                self.assertNotRegex(body, rf"""(?m)(?:^|[\s{{,])["']?{key}["']?\s*:""", side)

    def test_each_label_runs_its_own_side_of_this_repository_only(self):
        self.assertEqual(["beta-original", "beta-final"], list(self.jobs))
        for side, minutes in (("original", 30), ("final", 180)):
            self.assertTrue(self.jobs[f"beta-{side}"].startswith(f"""    if: >-
      github.event.label.name == 'krx-beta-{side}' &&
      github.event.pull_request.head.repo.full_name == github.repository
    runs-on: ubuntu-24.04
    timeout-minutes: {minutes}
    steps:
"""))

    def test_the_two_sides_differ_in_nothing_but_their_name_and_time(self):
        original = self.jobs["beta-original"].replace("original", "SIDE").replace("timeout-minutes: 30", "timeout-minutes: N")
        self.assertEqual(original.strip(), self.jobs["beta-final"].replace("final", "SIDE").replace("timeout-minutes: 180", "timeout-minutes: N").strip())

    def test_the_steps_come_in_order_and_after_what_they_need(self):
        steps = re.split(r"^      - ", self.jobs["beta-final"], flags=re.M)[1:]
        self.assertEqual(f"uses: actions/checkout@v5\n        with:\n          ref: {SHA}\n          persist-credentials: false\n\n", steps[0])
        self.assertEqual(["uses: actions/checkout@v5", "uses: actions/setup-java@v5", "uses: gradle/actions/setup-gradle@v5",
                          "name: Set CI Kotlin daemon heap", "name: Supply non-production google-services.json",
                          "name: The branch, the event and the checkout name one candidate", "name: Prepare", "name: Measure",
                          "name: Verify the case list", "name: Measurement table", "name: Collect", "name: Upload the evidence of this attempt"],
                         [step.split("\n", 1)[0] for step in steps])
        same, prepare, measure, verify, table, collect, upload = steps[5:]
        self.assertIn("          HEAD_BRANCH: ${{ github.event.pull_request.head.ref }}\n", same)
        script = same.split("        run: |\n")[1]
        self.assertNotIn("${{", script)
        self.assertEqual(["set -eu", "printf '%s\\n' \"$S64C_CANDIDATE_SHA\" | grep -Eqx '[0-9a-f]{40}'",
                          'test "$HEAD_BRANCH" = "ci/krx-beta-$S64C_CANDIDATE_SHA"', 'test "$(git rev-parse HEAD)" = "$S64C_CANDIDATE_SHA"'],
                         [line.strip() for line in script.strip().split("\n")])
        self.assertIn(f"id: prepare\n        run: {RUNNER} prepare\n", prepare)
        self.assertIn(f"id: measure\n        run: {RUNNER} measure final\n", measure)
        for step in steps[:8]:
            self.assertNotIn("if:", step)
        for step, name in ((verify, "verify"), (table, "table"), (collect, "collect")):
            self.assertIn(AFTER_PREPARE + "\n", step)
            self.assertIn(f"run: {RUNNER} {name} final\n", step)
        for step in (table, collect):
            self.assertIn("S64C_MEASURE_OUTCOME: ${{ steps.measure.outcome }}\n", step)
            self.assertIn("S64C_MEASURE_CONCLUSION: ${{ steps.measure.conclusion }}\n", step)
        self.assertIn("if: always()\n", upload)
        self.assertRegex(upload, r"(?m)^        uses: actions/upload-artifact@v6\n        with:\n")
        self.assertIn("name: c02-beta-final-${{ github.run_id }}-${{ github.run_attempt }}\n          path: evidence/c02-beta/\n          retention-days: 90\n", upload)


if __name__ == "__main__":
    unittest.main()
