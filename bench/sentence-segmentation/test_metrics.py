"""Small self-checks for the benchmark scorer and gold offset representation."""
import unittest
from run import read_rows, score


class MetricsTest(unittest.TestCase):
    def test_false_splits_and_missed_boundaries_count_once(self):
        rows = [{"id": "test", "gold": {4, 8, 12}}]
        result = score(rows, {("test", "detector"): {4, 9, 12}}, "detector")
        self.assertEqual((2, 1, 1, 0), (result["tp"], result["fp"], result["fn"], result["exact"]))
        self.assertAlmostEqual(2 / 3, result["f1"])

    def test_single_sentence_exact_and_false_split(self):
        rows = [{"id": "test", "gold": set()}]
        self.assertEqual(1.0, score(rows, {("test", "detector"): set()}, "detector")["f1"])
        self.assertEqual(0.0, score(rows, {("test", "detector"): {4}}, "detector")["f1"])

    def test_fixture_gold_offsets_are_interior_utf16_positions(self):
        rows = read_rows()
        self.assertEqual(270, len(rows))
        self.assertEqual(423, sum(len(r["gold"]) for r in rows))
        for row in rows:
            text = row["text"].encode("utf-16-le")
            for boundary in row["gold"]:
                self.assertGreater(boundary, 0)
                self.assertLess(boundary * 2, len(text))
                self.assertEqual(" ", text[boundary*2:boundary*2+2].decode("utf-16-le"))


if __name__ == "__main__":
    unittest.main()
