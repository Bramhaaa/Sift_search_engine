"use client";

import { useState } from "react";

const WRITE_STEPS = [
  {
    title: "1. Murmur3 Partitioning",
    detail: "Broker hashes the external document ID via Murmur3-32 mod shardCount and attaches the current cluster routing epoch.",
  },
  {
    title: "2. Epoch Check & WAL fsync",
    detail: "Shard primary verifies requestEpoch >= nodeEpoch (409 EPOCH_FENCED if stale), appends a CRC32-checksummed record to wal_<gen>.log, and fsyncs.",
  },
  {
    title: "3. Synchronous Replica Ack",
    detail: "Broker forwards the ReplicationBatch to every in-sync replica in parallel; returns 200 OK only after all in-sync copies fsync. Failed replicas are dropped at epoch+1.",
  },
  {
    title: "4. Refresh -> Immutable Segment v2",
    detail: "Write buffer flushes to a new immutable segment (128-doc delta+VByte blocks, skip tables, lazy positions, sorted dict, .ids map) and persists updated LiveDocs deletion bitmaps.",
  },
  {
    title: "5. Atomic Manifest Swap & WAL Roll",
    detail: "manifest.tmp is fsynced, atomically renamed to manifest_<gen>, and directory-fsynced. Covered WAL files are deleted and tiered background merges reclaim tombstones.",
  },
];

const READ_STEPS = [
  {
    title: "1. Parse & Rate-Limit",
    detail: "Broker validates query syntax (AND/OR/NOT, phrases, parentheses) once and checks per-IP token bucket and paging caps.",
  },
  {
    title: "2. Global DFS Statistics Phase",
    detail: "Broker scatters /internal/shards/{id}/stats to collect totalDocs, fieldTotalLengths, and term docFreqs, summing them so BM25 IDF is identical across all shards.",
  },
  {
    title: "3. Scatter Query + Block-Max WAND",
    detail: "Each shard captures a reference-counted segment + LiveDocs snapshot and scores pure top-K disjunctions via Block-Max WAND over 128-doc skip blocks.",
  },
  {
    title: "4. Top-K Merge & Fetch Snippets",
    detail: "Broker merges shard top-K lists in a bounded min-heap (deterministic tie-break by externalId), then fetches titles & highlighted snippets only for the final page.",
  },
];

const GUARANTEES = [
  ["Single-node durability", "0 acknowledged writes lost across 87 structural + 4,076 byte-level crash points and 200 randomized power-loss trials."],
  ["Atomic metadata", "Readers never observe half-flushed segments or partial merges (tmp -> fsync -> atomic rename -> dir fsync)."],
  ["Cross-shard BM25 parity", "DFS global IDF matches single-shard top-10 IDs and scores within 1e-9 across 200 randomized queries on 3 skewed shards."],
  ["WAND exactness", "Block-Max WAND matches exhaustive scoring identically across 2,000 randomized queries."],
  ["Sync RF=2 failover", "0 acknowledged writes lost across 50 primary-kill failover trials; stale primaries fenced with 409 EPOCH_FENCED."],
];

const NON_GOALS = [
  ["No Raft / Paxos consensus", "Single broker/controller; automatic promotions pause if the broker is down."],
  ["No automatic replica catch-up", "Fenced or dropped replicas require re-seeding or manual segment copy to rejoin ISR."],
  ["No cross-shard atomic snapshots", "Each shard serves its own latest refresh generation (per-shard snapshot isolation)."],
  ["Fixed shard count", "Partition count is fixed at index creation; resharding requires reindexing."],
];

export default function ArchitecturePage() {
  const [pathMode, setPathMode] = useState<"write" | "read">("write");
  const [activeStep, setActiveStep] = useState(0);
  const steps = pathMode === "write" ? WRITE_STEPS : READ_STEPS;

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-xl font-semibold">Architecture &amp; Guarantees</h1>
        <p className="text-sm text-[var(--muted)]">
          Interactive walkthrough of Sift&apos;s write and read paths, plus an explicit statement of guarantees and non-goals.
        </p>
      </div>

      {/* Interactive Path Walkthrough */}
      <section className="rounded-lg border border-[var(--border)] bg-[var(--surface)] p-5 space-y-4">
        <div className="flex items-center justify-between flex-wrap gap-3">
          <h2 className="font-semibold text-base">Interactive Execution Path</h2>
          <div className="inline-flex rounded-md border border-[var(--border)] p-1 text-xs">
            <button
              type="button"
              onClick={() => { setPathMode("write"); setActiveStep(0); }}
              className={`px-3 py-1 rounded ${pathMode === "write" ? "bg-blue-600 text-white" : "text-[var(--muted)]"}`}
            >
              Write Path
            </button>
            <button
              type="button"
              onClick={() => { setPathMode("read"); setActiveStep(0); }}
              className={`px-3 py-1 rounded ${pathMode === "read" ? "bg-blue-600 text-white" : "text-[var(--muted)]"}`}
            >
              Read Path (DFS + WAND)
            </button>
          </div>
        </div>

        <div className="grid grid-cols-1 sm:grid-cols-5 gap-2">
          {steps.map((step, idx) => (
            <button
              key={step.title}
              type="button"
              onClick={() => setActiveStep(idx)}
              className={`text-left p-3 rounded-md border text-xs transition-colors ${
                activeStep === idx
                  ? "border-blue-600 bg-blue-600/10 font-medium"
                  : "border-[var(--border)] hover:border-blue-500/50 text-[var(--muted)]"
              }`}
            >
              {step.title}
            </button>
          ))}
        </div>

        <div className="rounded-md border border-[var(--border)] bg-[var(--bg)] p-4 text-sm leading-relaxed">
          <div className="font-semibold mb-1">{steps[activeStep].title}</div>
          <p className="text-[var(--muted)]">{steps[activeStep].detail}</p>
        </div>
      </section>

      {/* Guarantees & Non-Goals */}
      <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
        <section className="rounded-lg border border-[var(--border)] bg-[var(--surface)] p-5 space-y-3">
          <h2 className="font-semibold text-base text-emerald-700 dark:text-emerald-400">Guarantees (Test-Enforced)</h2>
          <ul className="space-y-2.5 text-xs">
            {GUARANTEES.map(([title, desc]) => (
              <li key={title} className="space-y-0.5">
                <div className="font-semibold text-[var(--ink)]">{title}</div>
                <div className="text-[var(--muted)]">{desc}</div>
              </li>
            ))}
          </ul>
        </section>

        <section className="rounded-lg border border-[var(--border)] bg-[var(--surface)] p-5 space-y-3">
          <h2 className="font-semibold text-base text-amber-700 dark:text-amber-400">Explicit Non-Goals</h2>
          <ul className="space-y-2.5 text-xs">
            {NON_GOALS.map(([title, desc]) => (
              <li key={title} className="space-y-0.5">
                <div className="font-semibold text-[var(--ink)]">{title}</div>
                <div className="text-[var(--muted)]">{desc}</div>
              </li>
            ))}
          </ul>
        </section>
      </div>
    </div>
  );
}
