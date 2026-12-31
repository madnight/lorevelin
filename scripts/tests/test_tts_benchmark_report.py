"""Regression tests for the benchmark report, independent of Android hardware."""
import importlib.util
import pathlib
import unittest

MODULE = pathlib.Path(__file__).parents[1] / 'render-tts-benchmark.py'
spec = importlib.util.spec_from_file_location('report', MODULE)
report = importlib.util.module_from_spec(spec)
spec.loader.exec_module(report)


def records():
    return [dict(language=tag, voice='Speaker', segments=3, cold_ms=400, cold_first_pcm_ms=100,
                 baseline_pss_kib=102400, peak_pss_kib=256000,
                 samples=[dict(audio_ms=10000, elapsed_ms=2000, first_pcm_ms=100),
                          dict(audio_ms=10000, elapsed_ms=4000, first_pcm_ms=200),
                          dict(audio_ms=10000, elapsed_ms=5000, first_pcm_ms=300)])
            for tag in report.LANGUAGES]


class BenchmarkReportTest(unittest.TestCase):
    def test_actual_audio_divided_by_elapsed_median(self):
        rows = report.summarize(records(), 3)
        self.assertEqual(len(rows), 8)
        self.assertEqual(rows[0]['median_multiplier'], 2.5)
        self.assertEqual(rows[0]['min_multiplier'], 2.0)
        self.assertEqual(rows[0]['max_multiplier'], 5.0)
        self.assertEqual(rows[0]['peak_pss_mib'], 250.0)
        self.assertEqual(rows[0]['warm_first_pcm_ms'], 200.0)

    def test_player_metrics_and_scope(self):
        value = dict(request_to_playing_ms=500, baseline_pss_kib=10000, peak_pss_kib=20000,
                     reached_segment=10, rebuffer_count=0, rebuffer_ms=0, early_ended_count=0)
        self.assertIn('500 ms', report.render_playback(value))
        self.assertIn('not physical audible onset', report.render_playback(value))
        value['early_ended_count'] = -1
        with self.assertRaises(ValueError):
            report.render_playback(value)

    def test_rejects_missing_duplicate_or_invalid_metrics(self):
        for bad in (records()[:-1], records() + records()[:1]):
            with self.assertRaises(ValueError):
                report.summarize(bad, 3)
        bad = records()
        bad[0]['samples'][0]['elapsed_ms'] = 0
        with self.assertRaises(ValueError):
            report.summarize(bad, 3)
        bad = records()
        bad[0]['peak_pss_kib'] = 0
        with self.assertRaises(ValueError):
            report.summarize(bad, 3)


if __name__ == '__main__':
    unittest.main()
