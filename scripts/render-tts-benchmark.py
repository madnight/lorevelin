#!/usr/bin/env python3
"""Validate actual instrumentation records and render a repeatable README table."""
import argparse
import json
import math
from pathlib import Path
import statistics

LANGUAGES = {'en': 'English', 'de': 'German', 'es': 'Spanish', 'it': 'Italian',
             'pt': 'Portuguese (Brazil)', 'ru': 'Russian', 'hi': 'Hindi', 'fr': 'French'}
START = '<!-- tts-benchmark:start -->'
END = '<!-- tts-benchmark:end -->'


def positive(value):
    """Reject non-finite, zero, negative and non-numeric measurements."""
    if isinstance(value, bool) or not isinstance(value, (float, int)) or not math.isfinite(value) or value <= 0:
        raise ValueError(f'Invalid positive measurement: {value!r}')
    return value


def summarize(records, repetitions):
    """Require one complete run per language; compute audio time / generation time."""
    if len(records) != len(LANGUAGES) or {r['language'] for r in records} != set(LANGUAGES):
        raise ValueError('Expected exactly one result per supported language')
    rows = []
    by_language = {r['language']: r for r in records}
    for tag, language in LANGUAGES.items():
        record = by_language[tag]
        if len(record['samples']) != repetitions:
            raise ValueError(f'{tag}: wrong repetition count')
        audio = [positive(s['audio_ms']) for s in record['samples']]
        elapsed = [positive(s['elapsed_ms']) for s in record['samples']]
        multipliers = [a / t for a, t in zip(audio, elapsed)]
        baseline, peak = positive(record['baseline_pss_kib']), positive(record['peak_pss_kib'])
        if peak < baseline:
            raise ValueError(f'{tag}: peak memory below baseline')
        rows.append(dict(language=language, voice=record['voice'], segments=positive(record['segments']),
                         median_multiplier=statistics.median(multipliers),
                         min_multiplier=min(multipliers), max_multiplier=max(multipliers),
                         audio_seconds=statistics.median(audio) / 1000,
                         cold_ms=positive(record['cold_ms']),
                         cold_first_pcm_ms=positive(record['cold_first_pcm_ms']),
                         warm_first_pcm_ms=statistics.median(positive(s['first_pcm_ms']) for s in record['samples']),
                         baseline_pss_mib=baseline / 1024,
                         peak_pss_mib=peak / 1024))
    return rows


def render(rows, meta):
    """Render a dated result snapshot with workload and environment disclosed."""
    run_url = f"https://github.com/madnight/lorevelin/actions/runs/{meta['run_id']}"
    text = [f"Measured {meta['date_utc']} on [GitHub Actions]({run_url}), source `{meta['commit'][:12]}`.",
            f"Android {meta['android_version']} (API {meta['api']}, {meta['abi']}), {meta['cores']} virtual CPU cores, "
            f"{meta['ram_mib']} MiB configured RAM, acceleration `{meta['acceleration']}`. "
            f"Host CPU: {meta['host_cpu']}. {meta['repetitions']} warm repetitions per language.", '',
            '| Language | Voice | Audio (s) | Warm real-time multiplier (median; min–max) | Cold first segment (ms) | First non-silent PCM (cold/warm ms) | Baseline PSS (MiB) | Peak PSS (MiB) |',
            '| :-- | :-- | --: | --: | --: | --: | --: | --: |']
    for row in rows:
        text.append(f"| {row['language']} | {row['voice']} | {row['audio_seconds']:.1f} | "
                    f"{row['median_multiplier']:.2f}× ({row['min_multiplier']:.2f}–{row['max_multiplier']:.2f}×) | "
                    f"{row['cold_ms']:.0f} | {row['cold_first_pcm_ms']:.0f}/{row['warm_first_pcm_ms']:.0f} | {row['baseline_pss_mib']:.1f} | {row['peak_pss_mib']:.1f} |")
    text += ['', '**Interpretation:** real-time multiplier = actual generated PCM seconds / wall-clock synthesis seconds, including phonemization, WAV writing and finalization. '
             'Above 1× is faster than real time. Cold latency measures synthesis of the first playable segment after clearing app data, including model and frontend staging; '
             'First non-silent PCM measures the first generated callback with a sample above 200/32768 amplitude (cold and warm median); neither metric measures speaker output or UI delay. '
             'Peak PSS is the maximum sampled whole instrumented app-process proportional set size (including native allocations), not a guaranteed maximum. '
             'Emulator results are host-dependent, not physical Android phone performance.']
    return '\n'.join(text) + '\n'


def render_playback(record):
    """Report player-level observations without claiming acoustic latency."""
    startup = positive(record['request_to_playing_ms'])
    baseline = positive(record['baseline_pss_kib'])
    peak = positive(record['peak_pss_kib'])
    reached = positive(record['reached_segment'])
    metrics = [record[k] for k in ('rebuffer_count', 'rebuffer_ms', 'early_ended_count')]
    if peak < baseline or reached < 10 or any(isinstance(v, bool) or not isinstance(v, int) or v < 0 for v in metrics):
        raise ValueError('Invalid playback benchmark')
    return (f"\n**Media3 playback (synthetic long document):** {startup:.0f} ms from request to "
            f"isPlaying, {metrics[0]} post-start buffering events ({metrics[1]} ms), "
            f"{metrics[2]} premature end-of-queue events through segment {reached}. "
            f"Sampled PSS {baseline / 1024:.1f}–{peak / 1024:.1f} MiB. "
            "These are player-state metrics, not physical audible onset or hardware underruns; "
            "the observation covers the initial segments of a long document, not its entire duration.\n")


def replace_snapshot(path, markdown):
    """Only replace the explicitly marked README benchmark result block."""
    text = path.read_text()
    if text.count(START) != 1 or text.count(END) != 1 or text.index(START) >= text.index(END):
        raise ValueError('Expected one ordered benchmark block')
    before, after = text.split(START, 1)
    _, tail = after.split(END, 1)
    path.write_text(f'{before}{START}\n{markdown}{END}{tail}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('records', type=Path)
    parser.add_argument('environment', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--update-readme', type=Path)
    parser.add_argument('--playback', type=Path)
    args = parser.parse_args()
    meta = json.loads(args.environment.read_text())
    records = [json.loads(line) for line in args.records.read_text().splitlines() if line.strip()]
    result = render(summarize(records, meta['repetitions']), meta)
    if args.playback:
        result += render_playback(json.loads(args.playback.read_text()))
    args.output.write_text(result)
    if args.update_readme:
        replace_snapshot(args.update_readme, result)


if __name__ == '__main__':
    main()
