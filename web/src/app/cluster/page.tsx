"use client";

import { useEffect, useState } from "react";
import { RefreshCw } from "lucide-react";
import { fetchClusterTopology, type ClusterTopology } from "@/lib/siftApi";

export default function ClusterPage() {
  const [topology, setTopology] = useState<ClusterTopology | null>(null);

  const load = async () => {
    const data = await fetchClusterTopology();
    setTopology(data);
  };

  useEffect(() => {
    load();
    const id = setInterval(load, 4000);
    return () => clearInterval(id);
  }, []);

  if (!topology) {
    return <div className="text-sm text-[var(--muted)]">Loading cluster topology...</div>;
  }

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-xl font-semibold">Cluster Topology</h1>
          <p className="text-sm text-[var(--muted)]">
            Live shard routing table, in-sync replicas, epochs, and per-node segment inventory.
          </p>
        </div>
        <div className="flex items-center gap-3">
          <span className="font-mono text-xs px-2.5 py-1 rounded border border-[var(--border)] bg-[var(--surface)]">
            epoch={topology.epoch} · shards={topology.shardCount} · {topology.mode}
          </span>
          <button
            type="button"
            onClick={load}
            className="inline-flex items-center gap-1.5 text-xs px-2.5 py-1.5 rounded border border-[var(--border)] bg-[var(--surface)] hover:border-blue-500"
          >
            <RefreshCw className="w-3.5 h-3.5" />
            Refresh
          </button>
        </div>
      </div>

      {/* Topology Diagram */}
      <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
        {topology.shards.map((shard) => (
          <section
            key={shard.shardId}
            className="rounded-lg border border-[var(--border)] bg-[var(--surface)] p-4 space-y-4"
          >
            <div className="flex items-center justify-between border-b border-[var(--border)] pb-2.5">
              <h2 className="font-semibold text-sm font-mono">Shard {shard.shardId}</h2>
              <span className="text-xs text-[var(--muted)] font-mono">
                ISR: {1 + shard.replicaUrls.length} / {shard.nodes.length}
              </span>
            </div>

            <div className="space-y-2.5">
              {shard.nodes.map((node) => (
                <div
                  key={node.url}
                  className="rounded-md border border-[var(--border)] p-3 space-y-2 text-xs"
                >
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex items-center gap-2 min-w-0">
                      <span
                        className={`w-2 h-2 rounded-full shrink-0 ${
                          node.healthy ? "bg-emerald-500" : "bg-red-500"
                        }`}
                      />
                      <span className="font-mono truncate">{node.url}</span>
                    </div>
                    <span
                      className={`font-mono px-1.5 py-0.5 rounded text-[11px] shrink-0 ${
                        node.role === "PRIMARY"
                          ? "bg-blue-600/15 text-blue-700 dark:text-blue-400"
                          : node.role === "REPLICA_ISR"
                          ? "bg-emerald-600/15 text-emerald-700 dark:text-emerald-400"
                          : "bg-amber-600/15 text-amber-700 dark:text-amber-400"
                      }`}
                    >
                      {node.role}
                    </span>
                  </div>

                  <div className="font-mono text-[11px] text-[var(--muted)] flex flex-wrap gap-x-4 gap-y-1">
                    <span>status={node.healthy ? "UP" : "DOWN"}</span>
                    <span>breaker={node.circuitBreaker}</span>
                    {node.stats && (
                      <>
                        <span>docs={(node.stats.liveDocuments ?? 0).toLocaleString()}</span>
                        <span>segments={node.stats.segmentCount ?? 0}</span>
                        <span>seq={node.stats.coveredSeqNo ?? 0}</span>
                      </>
                    )}
                  </div>

                  {node.stats?.segments && node.stats.segments.length > 0 && (
                    <div className="pt-1 flex flex-wrap gap-1.5">
                      {node.stats.segments.map((seg) => (
                        <span
                          key={seg.name}
                          className="font-mono text-[10px] px-1.5 py-0.5 rounded bg-black/5 dark:bg-white/10"
                        >
                          {seg.name} ({seg.docCount} docs, {seg.deletedCount} del)
                        </span>
                      ))}
                    </div>
                  )}
                </div>
              ))}
            </div>
          </section>
        ))}
      </div>
    </div>
  );
}
