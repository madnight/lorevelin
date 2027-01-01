#!/usr/bin/env python3
"""Offline-after-download benchmark of ICU4J, Lorevelin rules and OpenNLP.
Only test dependencies are fetched; no Android runtime or app changes.
"""
from pathlib import Path
import argparse
import base64
import csv
import hashlib
import json
import statistics
import subprocess
import urllib.request

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
SOURCE = REPO / "native-app/src/main/kotlin/org/beuke/localreader"
MAVEN = "https://repo.maven.apache.org/maven2/"
METHODS = ("icu", "icu-standard", "lorevelin", "opennlp", "opennlp-rules")


def read_rows():
    """Each labeled sentence is joined by exactly one space; original offsets remain UTF-16."""
    rows = []
    for line in (HERE / "synthetic.tsv").read_text().splitlines():
        if not line or line.startswith("#"):
            continue
        lang, category, gold = line.split("\t")
        rows.append(dict(id=f"synthetic-{len(rows)+1:03d}", language=lang,
                         category=category, group="synthetic", sentences=gold.split("|||")))
    for line in (HERE / "wiki.jsonl").read_text().splitlines():
        row = json.loads(line)
        row["category"] = "encyclopedic"
        rows.append(row)
    assert len({r["id"] for r in rows}) == len(rows)
    for row in rows:
        sentences = row["sentences"]
        assert sentences and all(s and s.strip() == s for s in sentences), row["id"]
        row["text"] = " ".join(sentences)
        offsets = []
        end = 0
        for sentence in sentences[:-1]:
            end += len(sentence.encode("utf-16-le")) // 2
            offsets.append(end)
            end += 1
        row["gold"] = set(offsets)
    return rows


def fetch_deps(cache):
    """Pinned artifacts retrieved from Maven Central, verified before use."""
    cache.mkdir(parents=True, exist_ok=True)
    jars = []
    for line in (HERE / "deps.tsv").read_text().splitlines():
        if not line or line.startswith("#"):
            continue
        digest, path = line.split("\t")
        dest = cache / Path(path).name
        if not dest.exists():
            temp = dest.with_suffix(".part")
            urllib.request.urlretrieve(MAVEN + path, temp)
            if hashlib.sha256(temp.read_bytes()).hexdigest() != digest:
                temp.unlink()
                raise ValueError(f"Checksum mismatch: {path}")
            temp.rename(dest)
        if hashlib.sha256(dest.read_bytes()).hexdigest() != digest:
            raise ValueError(f"Checksum mismatch: {dest}")
        jars.append(dest)
    return jars


def run_jvm(rows, jars, out):
    """Compile the real Kotlin segmentation code. Exclude only the Android-dependent disk adapter."""
    out.mkdir(parents=True, exist_ok=True)
    inp = out / "input.tsv"
    inp.write_text("".join(
        f"{r['id']}\t{r['language']}\t{base64.b64encode(r['text'].encode()).decode()}\n"
        for r in rows
    ))
    compiler = jars[-1]
    classpath = ":".join(map(str, jars))
    # ReaderModel type definitions refer to the production disk types, while the subsequent
    # storage adapter uses Android library IO. Compile those types unchanged, not test doubles.
    disk = (SOURCE / "DiskReadingPlan.kt").read_text()
    marker = "/** Build compact metadata"
    assert marker in disk
    disk_types = out / "DiskTypes.kt"
    disk_types.write_text(disk.split(marker, 1)[0])
    names = ("ReaderModel.kt", "TextSegmentation.kt", "SentencePunctuation.kt",
             "SpokenText.kt", "GermanOrdinalSpeech.kt")
    compiled = out / "benchmark.jar"
    subprocess.run(["java", "-cp", str(compiler), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                    "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath,
                    "-d", str(compiled), *[str(SOURCE/n) for n in names], str(disk_types),
                    str(HERE/"SbdBenchmark.kt")], check=True)
    prediction = out / "predictions.tsv"
    timing = out / "timing.tsv"
    subprocess.run(["java", "-Xmx512m", "-cp", f"{compiled}:{classpath}",
                    "org.beuke.localreader.SbdBenchmarkKt",
                    str(inp), str(prediction), str(timing)], check=True)
    values = {}
    for line in prediction.read_text().splitlines():
        ident, method, offsets = line.split("\t")
        values[(ident, method)] = set(map(int, offsets.split(","))) if offsets else set()
    assert len(values) == len(rows)*len(METHODS)
    times = dict((line.split("\t")[0], list(map(float, line.split("\t")[1].split(","))))
                 for line in timing.read_text().splitlines())
    return values, times


def score(rows, values, method):
    """Boundary-level micro metrics excluding final document boundary; no true-negative inflation."""
    tp = fp = fn = exact = 0
    for row in rows:
        gold = row["gold"]
        found = values[row["id"], method]
        tp += len(gold & found)
        fp += len(found - gold)
        fn += len(gold - found)
        exact += found == gold
    precision = tp / (tp + fp) if tp + fp else float(not fn)
    recall = tp / (tp + fn) if tp + fn else 1.0
    return dict(cases=len(rows), gold=tp+fn, tp=tp, fp=fp, fn=fn, exact=exact,
                precision=precision, recall=recall, f1=2*tp/(2*tp+fp+fn) if 2*tp+fp+fn else 1.0)


def metrics(rows, values, times, out):
    cohorts = {"all": rows}
    for lang in ("de", "en"):
        for group in ("wikipedia", "synthetic"):
            cohorts[f"{lang}-{group}"] = [r for r in rows if r["language"] == lang and r["group"] == group]
        cohorts[f"{lang}-all"] = [r for r in rows if r["language"] == lang]
        for batch in ("initial", "extension"):
            cohorts[f"{lang}-wikipedia-{batch}"] = [
                r for r in cohorts[f"{lang}-wikipedia"] if r.get("batch") == batch
            ]
        for category in sorted({r["category"] for r in rows if r["language"] == lang and r["group"]=="synthetic"}):
            cohorts[f"{lang}-{category}"] = [r for r in rows if r["language"] == lang and r["category"] == category]
    result = {k:{m:score(v,values,m) for m in METHODS} for k,v in cohorts.items()}
    result["timing_ms_per_corpus"] = {m: {"runs":v, "median":statistics.median(v)} for m,v in times.items()}
    (out/"metrics.json").write_text(json.dumps(result,indent=2)+"\n")
    with (out/"errors.tsv").open("w") as f:
        writer=csv.writer(f, delimiter="\t")
        writer.writerow(["case","language","group","category","method","extra_boundaries","missed_boundaries"])
        for row in rows:
            for m in METHODS:
                found=values[row["id"],m]
                extra=sorted(found-row["gold"]); missed=sorted(row["gold"]-found)
                if extra or missed:
                    writer.writerow([row["id"],row["language"],row["group"],row["category"],m,
                                     ",".join(map(str,extra)),",".join(map(str,missed))])
    print(f"Inputs: {len(rows)}, gold interior boundaries: {sum(len(r['gold']) for r in rows)}")
    print("| Corpus | Method | Gold | FP | FN | Precision | Recall | F1 | Exact |")
    print("|---|---|---:|---:|---:|---:|---:|---:|---:|")
    for cohort in ("de-wikipedia","de-synthetic","en-wikipedia","en-synthetic","all"):
        for m in METHODS:
            d=result[cohort][m]
            print(f"| {cohort} | {m} | {d['gold']} | {d['fp']} | {d['fn']} | {d['precision']:.3%} | "
                  f"{d['recall']:.3%} | {d['f1']:.3%} | {d['exact']}/{d['cases']} |")
    print("Warm median ms per full corpus:", result["timing_ms_per_corpus"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, default=REPO/"build/sbd-benchmark/deps")
    parser.add_argument("--out", type=Path, default=REPO/"build/sbd-benchmark/results")
    args = parser.parse_args()
    rows=read_rows()
    values,times=run_jvm(rows,fetch_deps(args.cache.resolve()),args.out.resolve())
    metrics(rows,values,times,args.out.resolve())


if __name__ == "__main__":
    main()
