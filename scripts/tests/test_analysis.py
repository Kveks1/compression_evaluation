import csv
import importlib.util
from pathlib import Path
import tempfile
import unittest


def module(name):
    spec = importlib.util.spec_from_file_location(name, Path(__file__).resolve().parents[1] / (name + ".py"))
    loaded = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(loaded)
    return loaded


analysis = module("analyze_results")
network = module("run_network_matrix")


class AnalysisTests(unittest.TestCase):
    def key(self, algorithm, run="run1", digest="abc", loss="0"):
        row = dict.fromkeys(analysis.GROUP, "1")
        row.update(run_id=run, algorithm=algorithm, configuration=algorithm,
                   sha256=digest, loss_percent=loss)
        return tuple(row[k] for k in analysis.GROUP)

    def test_faster_and_slower_are_based_on_baseline_in_same_run(self):
        groups = {self.key("none"): [100, 101, 99],
                  self.key("lz4"): [50, 51, 49],
                  self.key("brotli"): [200, 201, 199],
                  self.key("zstd", run="other"): [10, 11, 9]}
        summary, comparisons = analysis.summarize(groups, "end_to_end_ns")
        by_codec = {r["algorithm"]: r for r in comparisons}
        self.assertEqual("supported_faster", by_codec["lz4"]["outcome"])
        self.assertEqual(2, by_codec["lz4"]["speedup"])
        self.assertEqual("supported_slower", by_codec["brotli"]["outcome"])
        self.assertEqual("missing_baseline", by_codec["zstd"]["outcome"])
        self.assertEqual(4, len(summary))

    def test_one_repetition_has_no_interval_or_supported_claim(self):
        summary, comparisons = analysis.summarize(
            {self.key("none"): [100], self.key("lz4"): [50]}, "phase_total_ns")
        self.assertIsNone(summary[0]["stdev_ns"])
        self.assertIsNone(summary[0]["ci95_lower_ns"])
        self.assertEqual("insufficient_repetitions", comparisons[0]["outcome"])

    def test_distinct_file_hashes_cannot_share_baseline(self):
        _, comparisons = analysis.summarize(
            {self.key("none"): [100, 101], self.key("lz4", digest="other"): [20, 21]}, "end_to_end_ns")
        self.assertEqual("missing_baseline", comparisons[0]["outcome"])

    def test_thread_comparison_holds_codec_and_chunking_fixed(self):
        one = self.key("lz4")
        two = list(one)
        two[analysis.GROUP.index("threads")] = "2"
        groups = {one: [100, 100], tuple(two): [50, 50]}
        rows = analysis.compare_threads(groups, "end_to_end_ns")
        self.assertEqual(1, len(rows))
        self.assertEqual(2, rows[0]["speedup_vs_one_thread"])
        self.assertEqual("supported_faster", rows[0]["outcome"])
        two[analysis.GROUP.index("chunk_bytes")] = "different"
        groups = {one: [100, 100], tuple(two): [50, 50]}
        self.assertEqual("missing_single_thread_baseline", analysis.compare_threads(groups, "end_to_end_ns")[0]["outcome"])

    def test_no_monotonic_threshold_claim_when_win_reverses(self):
        groups = {self.key("none", loss="0"): [100, 100],
                  self.key("lz4", loss="0"): [50, 50],
                  self.key("none", loss="1"): [100, 100],
                  self.key("lz4", loss="1"): [200, 200]}
        _, comparisons = analysis.summarize(groups, "end_to_end_ns")
        self.assertIn("single threshold is not supported", analysis.observations(comparisons, "end_to_end_ns"))

    def test_reader_rejects_duplicate_and_nonfinite_measurements(self):
        fields = list(analysis.GROUP) + ["schema_version", "verified", "iteration", "end_to_end_ns"]
        row = dict(zip(analysis.GROUP, self.key("none")))
        row.update(schema_version="1", verified="true", iteration="1", end_to_end_ns="100")
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "results.csv"
            def write(rows):
                with path.open("w", newline="", encoding="utf-8") as f:
                    writer = csv.DictWriter(f, fields)
                    writer.writeheader()
                    writer.writerows(rows)
            write([row, row])
            with self.assertRaisesRegex(ValueError, "duplicate"):
                analysis.read_groups([path], "end_to_end_ns")
            row["end_to_end_ns"] = "nan"
            write([row])
            with self.assertRaisesRegex(ValueError, "finite"):
                analysis.read_groups([path], "end_to_end_ns")


class NetworkPlanTests(unittest.TestCase):
    def test_network_mutations_are_namespaced_and_router_shapes_both_directions(self):
        commands = network.topology_commands("test-s", "test-n", "test-r")
        self.assertEqual(3, sum(c[:3] == ["ip", "netns", "add"] for c in commands))
        self.assertTrue(all(c[0] == "ip" for c in commands))
        shaped = network.shape_commands("test-n", 10, 20, 1, 100000)
        self.assertEqual(2, len(shaped))
        self.assertTrue(all(c[:5] == ["ip", "netns", "exec", "test-n", "tc"] for c in shaped))
        self.assertEqual({"rs0", "rr0"}, {c[c.index("dev") + 1] for c in shaped})


if __name__ == "__main__":
    unittest.main()
