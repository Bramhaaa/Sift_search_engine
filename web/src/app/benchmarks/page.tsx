"use client";

import { useEffect, useState } from "react";

interface BenchmarkReport {
  timestamp: string;
  gitSha: string;
  environment: { os: string; java: string; cores: number; maxHeapMb: number };
  beirRelevance: Array<{
    dataset: string;
    docs: number;
    judgedQueries: number;
    siftNdcg10: number;
    luceneNdcg10: number;
    ndcgRatioPct: number;
    siftRecall100: number;
    luceneRecall100: number;
    siftWandP50Ms: number;
    luceneP50Ms: number;
  }>;
  scaleBenchmark: {
    docs: number;
    siftDocsPerSec: number;
    luceneDocsPerSec: number;
    siftIndexMb: number;
    luceneIndexMb: number;
    indexSizeRatio: number;
    wandP50Ms: number;
    wandP95Ms: number;
    wandP99Ms: number;
    wandQps: number;
    exhaustiveP50Ms: number;
    exhaustiveP95Ms: number;
    exhaustiveP99Ms: number;
    luceneP50Ms: number;
    luceneP95Ms: number;
    luceneP99Ms: number;
    luceneQps: number;
  };
  shardScaling: Array<{
    shards: number;
    globalDfsP50Ms: number;
    globalDfsP99Ms: number;
    localIdfP50Ms: number;
    localIdfP99Ms: number;
    dfsOverheadMs: number;
  }>;
}

function BarPair({
  label,
  leftLabel,
  leftVal,
  rightLabel,
  rightVal,
  maxVal,
  unit = "",
}: {
  label: string;
  leftLabel: string;
  leftVal: number;
  rightLabel: string;
  rightVal: number;
  maxVal: number;
  unit?: string;
}) {
  return (
    <div className="space-y-1.5 text-xs">
      <div className="font-medium">{label}</div>
      <div className="space-y-1 font-mono">
        <div className="flex items-center gap-2">
          <span className="w-28 text-[var(--muted)]">{leftLabel}</span>
          <div className="flex-1 h-2.5 bg-[var(--border)] rounded overflow-hidden">
            <div className="h-full bg-blue-600 dark:bg-blue-400" style={{ width: `${Math.min(100, (leftVal / maxVal) * 100)}%` }} />
          </div>
          <span className="w-20 text-right">{leftVal}{unit}</span>
        </div>
        <div className="flex items-center gap-2">
          <span className="w-28 text-[var(--muted)]">{rightLabel}</span>
          <div className="flex-1 h-2.5 bg-[var(--border)] rounded overflow-hidden">
            <div className="h-full bg-slate-500" style={{ width: `${Math.min(100, (rightVal / maxVal) * 100)}%` }} />
          </div>
          <span className="w-20 text-right">{rightVal}{unit}</span>
        </div>
      </div>
    </div>
  );
}

export default function BenchmarksPage() {
  const [data, setData] = useState<BenchmarkReport | null>(null);

  useEffect(() => {
    fetch("/bench/latest.json")
      .then((r) => r.json())
      .then(setData)
      .catch(() => {});
  }, []);

  if (!data) {
    return <div className="text-sm text-[var(--muted)]">Loading committed benchmark results...</div>;
  }

  const sc = data.scaleBenchmark;
  const maxLat = Math.max(sc.exhaustiveP99Ms, sc.wandP99Ms, sc.luceneP99Ms, 1);

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-xl font-semibold">Measured Benchmarks vs. Apache Lucene 9.11.1</h1>
        <p className="text-sm text-[var(--muted)]">
          Rendered directly from committed <code className="font-mono">bench/results/latest.json</code> (commit{" "}
          <code className="font-mono">{data.gitSha}</code> · {data.environment.os} · Java {data.environment.java}).
        </p>
      </div>

      {/* 1. BEIR Relevance */}
      <section className="rounded-lg border border-[var(--border)] bg-[var(--surface)] p-5 space-y-4">
        <div>
          <h2 className="font-semibold text-base">1. Real-World Relevance (BEIR Official qrels)</h2>
          <p className="text-xs text-[var(--muted)]">
            Evaluated on human relevance judgments with identical BM25 parameters (k1=1.2, b=0.75, title boost 2.0).
          </p>
        </div>

        <div className="grid grid-cols-1 md:grid-cols-2 gap-6">
          {data.beirRelevance.map((row) => (
            <div key={row.dataset} className="space-y-3">
              <BarPair
                label={`${row.dataset} (${row.docs.toLocaleString()} docs, ${row.judgedQueries} queries) — nDCG@10`}
                leftLabel="Sift BM25"
                leftVal={row.siftNdcg10}
                rightLabel="Lucene 9.11"
                rightVal={row.luceneNdcg10}
                maxVal={1.0}
              />
              <div className="font-mono text-[11px] text-[var(--muted)]">
                Ratio: <strong>{row.ndcgRatioPct}%</strong> · Recall@100: Sift {row.siftRecall100} vs Lucene{" "}
                {row.luceneRecall100} · p50: {row.siftWandP50Ms}ms vs {row.luceneP50Ms}ms
              </div>
            </div>
          ))}
        </div>
      </section>

      {/* 2. Scale Latency & Footprint */}
      <section className="rounded-lg border border-[var(--border)] bg-[var(--surface)] p-5 space-y-4">
        <div>
          <h2 className="font-semibold text-base">
            2. Query Latency &amp; Index Size ({sc.docs.toLocaleString()} docs, warm cache)
          </h2>
          <p className="text-xs text-[var(--muted)]">
            Sift Block-Max WAND cuts p99 latency by {Math.round((1 - sc.wandP99Ms / sc.exhaustiveP99Ms) * 100)}% vs
            exhaustive scoring, while staying {sc.indexSizeRatio}× Lucene&apos;s on-disk index size.
          </p>
        </div>

        <div className="grid grid-cols-1 md:grid-cols-3 gap-4 font-mono text-xs">
          {[
            { name: "Sift (Block-Max WAND)", p50: sc.wandP50Ms, p95: sc.wandP95Ms, p99: sc.wandP99Ms, size: `${sc.siftIndexMb} MB`, color: "bg-blue-600 dark:bg-blue-400" },
            { name: "Sift (Exhaustive)", p50: sc.exhaustiveP50Ms, p95: sc.exhaustiveP95Ms, p99: sc.exhaustiveP99Ms, size: `${sc.siftIndexMb} MB`, color: "bg-amber-500" },
            { name: "Apache Lucene 9.11.1", p50: sc.luceneP50Ms, p95: sc.luceneP95Ms, p99: sc.luceneP99Ms, size: `${sc.luceneIndexMb} MB`, color: "bg-slate-500" },
          ].map((e) => (
            <div key={e.name} className="rounded border border-[var(--border)] p-3 space-y-2">
              <div className="font-sans font-semibold text-sm">{e.name}</div>
              <div>p50: <strong>{e.p50} ms</strong></div>
              <div>p95: <strong>{e.p95} ms</strong></div>
              <div>p99: <strong>{e.p99} ms</strong></div>
              <div className="w-full h-2 bg-[var(--border)] rounded overflow-hidden">
                <div className={`h-full ${e.color}`} style={{ width: `${Math.min(100, (e.p99 / maxLat) * 100)}%` }} />
              </div>
              <div className="text-[var(--muted)]">Index (no stored): {e.size}</div>
            </div>
          ))}
        </div>
      </section>

      {/* 3. Multi-Shard Scaling */}
      <section className="rounded-lg border border-[var(--border)] bg-[var(--surface)] p-5 space-y-3">
        <h2 className="font-semibold text-base">3. Multi-Shard Scaling &amp; Global DFS Overhead</h2>
        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs font-mono border-collapse">
            <thead>
              <tr className="border-b border-[var(--border)] text-[var(--muted)]">
                <th className="py-2 pr-4">Shards</th>
                <th className="py-2 pr-4">Global DFS p50</th>
                <th className="py-2 pr-4">Global DFS p99</th>
                <th className="py-2 pr-4">Local IDF p50</th>
                <th className="py-2">DFS Overhead (p50)</th>
              </tr>
            </thead>
            <tbody>
              {data.shardScaling.map((row) => (
                <tr key={row.shards} className="border-b border-[var(--border)]/60">
                  <td className="py-2 pr-4 font-semibold">{row.shards}</td>
                  <td className="py-2 pr-4">{row.globalDfsP50Ms} ms</td>
                  <td className="py-2 pr-4">{row.globalDfsP99Ms} ms</td>
                  <td className="py-2 pr-4">{row.localIdfP50Ms} ms</td>
                  <td className="py-2">+{row.dfsOverheadMs} ms</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>
    </div>
  );
}
