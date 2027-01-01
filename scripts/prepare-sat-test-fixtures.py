#!/usr/bin/env python3
"""Build a test-only Android corpus from the existing frozen benchmark."""
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'bench/sentence-segmentation'))
from run import read_rows

predictions = ROOT / 'docs/benchmarks/sentence-models/2027-01-01/sat-3l-sm-qembed4-predictions.json'
expected = {r['id']: r['offsets'] for r in json.loads(predictions.read_text())
            if r['method'] == 'sat-3l-sm-qembed4-candidate-max'}
rows = [{'id': r['id'], 'text': r['text'], 'language': r['language'], 'gold': sorted(r['gold']),
         'expected': expected[r['id']]} for r in read_rows()]
assert len(rows) == len(expected) == 270
target = ROOT / 'native-app/build/generated/document-test-assets/sat'
target.mkdir(parents=True, exist_ok=True)
(target / 'corpus.json').write_text(json.dumps(rows, ensure_ascii=False))
(target / 'holdout.json').write_text((ROOT / 'bench/sentence-models/holdout.json').read_text())
