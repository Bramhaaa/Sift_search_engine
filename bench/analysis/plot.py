#!/usr/bin/env python3
"""Generate publication-quality charts from bench/results/latest.json."""
import json
import pathlib
import sys
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

ROOT = pathlib.Path(__file__).resolve().parent.parent
RESULTS_JSON = ROOT / "results" / "latest.json"
OUT_DIR = ROOT / "results" / "charts"
OUT_DIR.mkdir(parents=True, exist_ok=True)

if not RESULTS_JSON.exists():
    print(f"Missing {RESULTS_JSON}", file=sys.stderr)
    sys.exit(1)

data = json.loads(RESULTS_JSON.read_text())

# 1. BEIR nDCG@10 & Recall@100 Comparison
beir = data.get("beirRelevance", [])
if beir:
    names = [r["dataset"] for r in beir]
    sift_ndcg = [r["siftNdcg10"] for r in beir]
    luc_ndcg = [r["luceneNdcg10"] for r in beir]
    x = range(len(names))
    fig, ax = plt.subplots(figsize=(6.5, 4))
    w = 0.35
    ax.bar([i - w/2 for i in x], sift_ndcg, w, label="Sift BM25", color="#2563eb")
    ax.bar([i + w/2 for i in x], luc_ndcg, w, label="Apache Lucene 9.11.1 BM25", color="#64748b")
    ax.set_ylabel("nDCG@10 (official BEIR qrels)")
    ax.set_title("Real-World Relevance: Sift vs. Lucene on BEIR")
    ax.set_xticks(list(x))
    ax.set_xticklabels(names)
    ax.set_ylim(0, 1.0)
    ax.legend()
    ax.grid(axis="y", linestyle="--", alpha=0.4)
    fig.tight_layout()
    fig.savefig(OUT_DIR / "beir_ndcg.png", dpi=150)
    plt.close(fig)

# 2. Latency: Sift WAND vs Sift Exhaustive vs Lucene
sc = data.get("scaleBenchmark", {})
if sc:
    labels = ["p50", "p95", "p99"]
    wand = [sc["wandP50Ms"], sc["wandP95Ms"], sc["wandP99Ms"]]
    exh = [sc["exhaustiveP50Ms"], sc["exhaustiveP95Ms"], sc["exhaustiveP99Ms"]]
    luc = [sc["luceneP50Ms"], sc["luceneP95Ms"], sc["luceneP99Ms"]]
    x = range(len(labels))
    fig, ax = plt.subplots(figsize=(7, 4))
    w = 0.25
    ax.bar([i - w for i in x], wand, w, label="Sift (Block-Max WAND)", color="#2563eb")
    ax.bar(list(x), exh, w, label="Sift (Exhaustive)", color="#f59e0b")
    ax.bar([i + w for i in x], luc, w, label="Apache Lucene 9.11.1", color="#64748b")
    ax.set_ylabel("Latency (ms)")
    ax.set_title(f"Query Latency ({sc['docs']:,} docs, warm cache)")
    ax.set_xticks(list(x))
    ax.set_xticklabels(labels)
    ax.legend()
    ax.grid(axis="y", linestyle="--", alpha=0.4)
    fig.tight_layout()
    fig.savefig(OUT_DIR / "latency_comparison.png", dpi=150)
    plt.close(fig)

# 3. Multi-Shard Scaling (Global DFS vs Local IDF)
scaling = data.get("shardScaling", [])
if scaling:
    shards = [r["shards"] for r in scaling]
    g_p50 = [r["globalDfsP50Ms"] for r in scaling]
    l_p50 = [r["localIdfP50Ms"] for r in scaling]
    fig, ax = plt.subplots(figsize=(6.5, 4))
    ax.plot(shards, g_p50, marker="o", linewidth=2, label="Global DFS IDF (p50)", color="#2563eb")
    ax.plot(shards, l_p50, marker="s", linewidth=2, label="Local IDF (p50)", color="#10b981")
    ax.set_xlabel("Shard Count")
    ax.set_ylabel("Median Latency (ms)")
    ax.set_title("Multi-Shard Query Latency: Global DFS vs. Local IDF")
    ax.set_xticks(shards)
    ax.legend()
    ax.grid(True, linestyle="--", alpha=0.4)
    fig.tight_layout()
    fig.savefig(OUT_DIR / "shard_scaling.png", dpi=150)
    plt.close(fig)

print(f"Charts written to {OUT_DIR}")
