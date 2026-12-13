"use client";

import { useEffect, useState } from "react";
import { Search, HelpCircle, X, SlidersHorizontal } from "lucide-react";
import { searchSift, explainSift, type SearchResponse, type ExplainResponse } from "@/lib/siftApi";

const SAMPLE_QUERIES = [
  "microRNA stem cell",
  "CRISPR T cell",
  "mitochondrial reactive oxygen",
  "Block-Max WAND pruning",
  "global IDF replication",
];

export default function SearchPage() {
  const [query, setQuery] = useState("microRNA stem cell");
  const [statsMode, setStatsMode] = useState<"global" | "local">("global");
  const [result, setResult] = useState<SearchResponse | null>(null);
  const [loading, setLoading] = useState(false);
  const [showSyntax, setShowSyntax] = useState(false);
  const [explain, setExplain] = useState<ExplainResponse | null>(null);
  const [explainingId, setExplainingId] = useState<string | null>(null);

  useEffect(() => {
    const trimmed = query.trim();
    if (!trimmed) {
      setResult(null);
      return;
    }
    const timer = setTimeout(async () => {
      setLoading(true);
      const res = await searchSift(trimmed, statsMode);
      setResult(res);
      setLoading(false);
    }, 180);
    return () => clearTimeout(timer);
  }, [query, statsMode]);

  const handleExplain = async (docId: string) => {
    setExplainingId(docId);
    const data = await explainSift(query, docId);
    setExplain(data);
    setExplainingId(null);
  };

  return (
    <div className="space-y-6">
      {result?.mode === "replay" && (
        <div className="rounded-md border border-amber-500/40 bg-amber-500/10 px-3.5 py-2 text-xs text-amber-800 dark:text-amber-300 flex items-center justify-between">
          <span>Live cluster unreachable — running in instant Replay Mode with recorded SciFact &amp; architecture responses.</span>
          <span className="font-mono">replay</span>
        </div>
      )}

      <div className="space-y-3">
        <div className="flex flex-col sm:flex-row gap-2">
          <div className="relative flex-1">
            <Search className="w-4 h-4 absolute left-3.5 top-1/2 -translate-y-1/2 text-[var(--muted)]" />
            <input
              type="text"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Search documents (AND, OR, NOT, &quot;phrases&quot;, parentheses)..."
              aria-label="Search query"
              className="w-full pl-10 pr-10 py-2.5 rounded-lg border border-[var(--border)] bg-[var(--surface)] text-sm focus:outline-none focus:ring-2 focus:ring-blue-600/40"
            />
            <button
              type="button"
              onClick={() => setShowSyntax((s) => !s)}
              aria-label="Toggle query syntax help"
              className="absolute right-3 top-1/2 -translate-y-1/2 text-[var(--muted)] hover:text-[var(--ink)]"
            >
              <HelpCircle className="w-4 h-4" />
            </button>
          </div>

          <div className="inline-flex items-center rounded-lg border border-[var(--border)] bg-[var(--surface)] p-1 text-xs">
            <SlidersHorizontal className="w-3.5 h-3.5 mx-2 text-[var(--muted)]" />
            <button
              type="button"
              onClick={() => setStatsMode("global")}
              className={`px-2.5 py-1.5 rounded-md font-medium ${
                statsMode === "global" ? "bg-blue-600 text-white" : "text-[var(--muted)]"
              }`}
            >
              Global DFS IDF
            </button>
            <button
              type="button"
              onClick={() => setStatsMode("local")}
              className={`px-2.5 py-1.5 rounded-md font-medium ${
                statsMode === "local" ? "bg-blue-600 text-white" : "text-[var(--muted)]"
              }`}
            >
              Local IDF
            </button>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-1.5 text-xs">
          <span className="text-[var(--muted)] mr-1">Try:</span>
          {SAMPLE_QUERIES.map((sq) => (
            <button
              key={sq}
              type="button"
              onClick={() => setQuery(sq)}
              className="px-2 py-0.5 rounded border border-[var(--border)] bg-[var(--surface)] hover:border-blue-500 text-[var(--muted)] hover:text-[var(--ink)]"
            >
              {sq}
            </button>
          ))}
        </div>

        {showSyntax && (
          <div className="rounded-lg border border-[var(--border)] bg-[var(--surface)] p-4 text-xs space-y-1.5">
            <div className="font-medium text-sm">Query syntax</div>
            <p className="text-[var(--muted)]">
              Bare terms combine with <code className="font-mono">OR</code>. Operators:{" "}
              <code className="font-mono">AND</code>, <code className="font-mono">OR</code>,{" "}
              <code className="font-mono">NOT</code>, parentheses{" "}
              <code className="font-mono">(a OR b) AND c</code>, exact phrases{" "}
              <code className="font-mono">&quot;stem cell&quot;</code>, and field prefixes{" "}
              <code className="font-mono">title:crispr</code>.
            </p>
          </div>
        )}
      </div>

      {/* Status strip */}
      {result && (
        <div className="flex flex-wrap items-center justify-between gap-3 py-2 border-y border-[var(--border)] text-xs font-mono">
          <div className="flex items-center gap-4">
            <span>
              <strong>{result.totalHits}</strong> hits
            </span>
            <span>
              <strong>{result.tookMs} ms</strong>
            </span>
            <span className="text-[var(--muted)]">stats={statsMode}</span>
          </div>
          <div className="flex items-center gap-2">
            <span className="text-[var(--muted)]">Shards:</span>
            {Array.from({ length: result.shardsQueried }).map((_, idx) => {
              const ok = idx < result.shardsSucceeded;
              return (
                <span
                  key={idx}
                  className={`inline-flex items-center gap-1 px-2 py-0.5 rounded ${
                    ok
                      ? "bg-emerald-600/15 text-emerald-700 dark:text-emerald-400"
                      : "bg-red-600/15 text-red-700 dark:text-red-400"
                  }`}
                >
                  <span className={`w-1.5 h-1.5 rounded-full ${ok ? "bg-emerald-500" : "bg-red-500"}`} />
                  S{idx}
                </span>
              );
            })}
            {result.partial && (
              <span className="text-red-600 dark:text-red-400 font-semibold">
                partial ({result.shardsFailed} failed)
              </span>
            )}
          </div>
        </div>
      )}

      {/* Results list */}
      <div className="space-y-3">
        {loading && <div className="text-sm text-[var(--muted)]">Searching shards...</div>}
        {!loading && result && result.hits.length === 0 && (
          <div className="rounded-lg border border-[var(--border)] bg-[var(--surface)] p-6 text-sm text-[var(--muted)]">
            No matching documents for <span className="font-mono text-[var(--ink)]">{query}</span>.
          </div>
        )}
        {!loading &&
          result?.hits.map((hit, rank) => (
            <article
              key={hit.id}
              className="rounded-lg border border-[var(--border)] bg-[var(--surface)] p-4 space-y-1.5"
            >
              <div className="flex items-start justify-between gap-4">
                <h2 className="font-semibold text-sm sm:text-base leading-snug">
                  <span className="font-mono text-xs text-[var(--muted)] mr-2">#{rank + 1}</span>
                  {hit.title || hit.id}
                </h2>
                <div className="flex items-center gap-2 shrink-0">
                  <span className="font-mono text-xs px-2 py-0.5 rounded bg-blue-600/10 text-blue-700 dark:text-blue-400">
                    {hit.score.toFixed(4)}
                  </span>
                  <button
                    type="button"
                    onClick={() => handleExplain(hit.id)}
                    className="text-xs px-2 py-0.5 rounded border border-[var(--border)] hover:border-blue-500 text-[var(--muted)] hover:text-[var(--ink)]"
                  >
                    {explainingId === hit.id ? "Loading..." : "Explain"}
                  </button>
                </div>
              </div>
              <p
                className="snippet-highlight text-sm text-[var(--muted)] leading-relaxed max-w-prose"
                dangerouslySetInnerHTML={{ __html: hit.snippet }}
              />
              <div className="font-mono text-[11px] text-[var(--muted)]">id: {hit.id}</div>
            </article>
          ))}
      </div>

      {/* Explain side drawer */}
      {explain && (
        <div className="fixed inset-0 z-40 bg-black/40 flex justify-end" onClick={() => setExplain(null)}>
          <div
            className="w-full max-w-lg bg-[var(--surface)] h-full overflow-y-auto p-6 border-l border-[var(--border)] space-y-5"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="flex items-start justify-between gap-4">
              <div>
                <h3 className="font-semibold text-base">BM25 Score Explanation</h3>
                <p className="font-mono text-xs text-[var(--muted)] mt-0.5">
                  doc={explain.docId} · path={explain.scoringPath}
                </p>
              </div>
              <button
                type="button"
                onClick={() => setExplain(null)}
                aria-label="Close explanation"
                className="p-1 rounded hover:bg-black/5 dark:hover:bg-white/10"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            <div className="rounded-lg border border-[var(--border)] p-3 flex items-center justify-between">
              <span className="text-xs text-[var(--muted)]">Total BM25 Score</span>
              <span className="font-mono text-lg font-semibold text-blue-700 dark:text-blue-400">
                {explain.totalScore.toFixed(4)}
              </span>
            </div>

            <div className="space-y-3">
              <div className="text-xs font-medium text-[var(--muted)]">Per-term contributions</div>
              {explain.terms.map((t, i) => {
                const pct = explain.totalScore > 0 ? (t.score / explain.totalScore) * 100 : 0;
                return (
                  <div key={i} className="rounded-md border border-[var(--border)] p-3 space-y-1.5 text-xs">
                    <div className="flex items-center justify-between font-mono">
                      <span>
                        <span className="text-[var(--muted)]">{t.field}:</span>
                        <strong>{t.term}</strong>
                        {t.boost !== 1 && <span className="ml-1 text-blue-600 dark:text-blue-400">×{t.boost}</span>}
                      </span>
                      <strong>{t.score.toFixed(4)}</strong>
                    </div>
                    <div className="w-full h-1.5 bg-[var(--border)] rounded overflow-hidden">
                      <div className="h-full bg-blue-600 dark:bg-blue-400" style={{ width: `${Math.min(100, pct)}%` }} />
                    </div>
                    <div className="font-mono text-[11px] text-[var(--muted)] flex flex-wrap gap-x-3 gap-y-0.5">
                      <span>tf={t.tf}</span>
                      <span>df={t.df}/{t.totalDocs}</span>
                      <span>idf={t.idf.toFixed(3)}</span>
                      <span>dl={t.docLen} (avg {t.avgDocLen.toFixed(1)})</span>
                    </div>
                  </div>
                );
              })}
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
