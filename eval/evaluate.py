"""Retrieval evaluation: does the search find the file that answers a question?

Runs every question of a question set against GET /api/search, once with the vector search alone and once with the
hybrid search, and reports for each mode:

  hit@1  the first chunk is from an expected file
  hit@k  any of the retrieved chunks is from an expected file
  MRR    mean reciprocal rank of the first chunk from an expected file

Only the search is measured, not the answers, so no chat model is needed: only the embedding model and an indexed
repository. Uses the standard library only.

  python eval/evaluate.py --question-set eval/petclinic.json [--url http://localhost:8080] [--source-id 1]
                          [--min-hit-rate 0.8] [--markdown report.md]

Without --source-id, the repository is looked up by the "repository" location of the question set. With
--min-hit-rate, the script exits with status 1 when the hybrid hit@k is below it (for CI).
"""

import argparse
import json
import sys
import urllib.parse
import urllib.request

MODES = ("vector", "hybrid")


def get_json(url):
    with urllib.request.urlopen(url, timeout=120) as response:
        return json.load(response)


def find_source(base_url, location):
    for source in get_json(f"{base_url}/api/sources"):
        if source["location"] == location:
            if source["status"] != "READY":
                sys.exit(f"{location} is {source['status']}, not READY")
            return source["id"]
    sys.exit(f"{location} is not indexed; add it first or pass --source-id")


def first_hit_rank(paths, expected):
    """The 1-based rank of the first path that ends with an expected file, or None."""
    for rank, path in enumerate(paths, start=1):
        if any(path == file or path.endswith("/" + file) for file in expected):
            return rank
    return None


def summarize(ranks):
    """hit@1, hit@k and MRR of a list of ranks (None = not found)."""
    count = len(ranks)
    if count == 0:
        return {"hit@1": 0.0, "hit@k": 0.0, "mrr": 0.0}
    return {
        "hit@1": sum(1 for rank in ranks if rank == 1) / count,
        "hit@k": sum(1 for rank in ranks if rank is not None) / count,
        "mrr": sum(1 / rank for rank in ranks if rank is not None) / count,
    }


def evaluate(base_url, source_id, questions):
    results = []
    for item in questions:
        row = {"question": item["question"], "expected": item["expected"]}
        for mode in MODES:
            query = urllib.parse.urlencode({"q": item["question"], "sourceId": source_id, "mode": mode})
            hits = get_json(f"{base_url}/api/search?{query}")
            row[mode] = first_hit_rank([hit["path"] for hit in hits], item["expected"])
        results.append(row)
    return results


def report(results):
    lines = ["| Mode | hit@1 | hit@k | MRR |", "|---|---|---|---|"]
    for mode in MODES:
        scores = summarize([row[mode] for row in results])
        lines.append(f"| {mode} | {scores['hit@1']:.0%} | {scores['hit@k']:.0%} | {scores['mrr']:.2f} |")
    lines += ["", "| Question | vector | hybrid |", "|---|---|---|"]
    for row in results:
        cells = [str(row[mode]) if row[mode] else "-" for mode in MODES]
        lines.append(f"| {row['question']} | {cells[0]} | {cells[1]} |")
    lines.append("")
    lines.append(f"{len(results)} questions; the numbers per question are the rank of the first expected file.")
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--question-set", required=True)
    parser.add_argument("--url", default="http://localhost:8080")
    parser.add_argument("--source-id", type=int)
    parser.add_argument("--min-hit-rate", type=float)
    parser.add_argument("--markdown", help="also write the report to this file")
    args = parser.parse_args()

    with open(args.question_set, encoding="utf-8") as file:
        question_set = json.load(file)
    base_url = args.url.rstrip("/")
    source_id = args.source_id or find_source(base_url, question_set["repository"])

    results = evaluate(base_url, source_id, question_set["questions"])
    text = report(results)
    print(text)
    if args.markdown:
        with open(args.markdown, "w", encoding="utf-8") as file:
            file.write(text + "\n")

    if args.min_hit_rate is not None:
        hybrid = summarize([row["hybrid"] for row in results])["hit@k"]
        if hybrid < args.min_hit_rate:
            sys.exit(f"hybrid hit@k {hybrid:.0%} is below the minimum {args.min_hit_rate:.0%}")


if __name__ == "__main__":
    main()
