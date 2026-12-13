"use client";

import { useEffect, useState } from "react";
import { PowerOff, RotateCcw, ArrowUpCircle } from "lucide-react";
import {
  fetchClusterTopology,
  chaosAction,
  searchSift,
  type ClusterTopology,
  type SearchResponse,
} from "@/lib/siftApi";

export default function ChaosPage() {
  const [topology, setTopology] = useState<ClusterTopology | null>(null);
  const [probeResult, setProbeResult] = useState<SearchResponse | null>(null);
  const [events, setEvents] = useState<string[]>([]);

  const refreshAll = async () => {
    const [topo, probe] = await Promise.all([
      fetchClusterTopology(),
      searchSift("microRNA stem cell", "global"),
    ]);
    setTopology(topo);
    setProbeResult(probe);
  };

  useEffect(() => {
    refreshAll();
  }, []);

  const runAction = async (
    action: "kill" | "restart" | "promote",
    params: { url?: string; shardId?: number; replicaUrl?: string }
  ) => {
    const res = await chaosAction(action, params);
    const ts = new Date().toLocaleTimeString();
    setEvents((prev) => [`[${ts}] ${res.message}`, ...prev].slice(0, 12));
    await refreshAll();
  };

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-xl font-semibold">Chaos &amp; Failover Lab</h1>
        <p className="text-sm text-[var(--muted)]">
          Inject node failures, promote an in-sync replica (bumping the routing epoch to fence the stale primary),
          and restart nodes to observe WAL replay recovery.
        </p>
      </div>

      {/* Live Search Probe */}
      {probeResult && (
        <div className="rounded-lg border border-[var(--border)] bg-[var(--surface)] p-4 flex flex-wrap items-center justify-between gap-4">
          <div className="space-y-0.5">
            <div className="text-xs text-[var(--muted)]">Live query probe: &quot;microRNA stem cell&quot;</div>
            <div className="text-sm font-mono">
              hits={probeResult.totalHits} · latency={probeResult.tookMs}ms · shards={probeResult.shardsSucceeded}/
              {probeResult.shardsQueried}
            </div>
          </div>
          <span
            className={`font-mono text-xs px-2.5 py-1 rounded ${
              probeResult.partial
                ? "bg-amber-500/15 text-amber-700 dark:text-amber-300"
                : "bg-emerald-600/15 text-emerald-700 dark:text-emerald-400"
            }`}
          >
            {probeResult.partial ? `PARTIAL (${probeResult.shardsFailed} shard failed)` : "ALL SHARDS HEALTHY"}
          </span>
        </div>
      )}

      {/* Node Controls */}
      {topology && (
        <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
          {topology.shards.map((shard) => (
            <div
              key={shard.shardId}
              className="rounded-lg border border-[var(--border)] bg-[var(--surface)] p-4 space-y-3"
            >
              <div className="flex items-center justify-between">
                <h2 className="font-semibold text-sm font-mono">
                  Shard {shard.shardId} · epoch {topology.epoch}
                </h2>
              </div>

              {shard.nodes.map((node) => (
                <div
                  key={node.url}
                  className="rounded border border-[var(--border)] p-3 flex flex-col gap-2 text-xs"
                >
                  <div className="flex items-center justify-between gap-2">
                    <span className="font-mono truncate">
                      <span
                        className={`inline-block w-2 h-2 rounded-full mr-2 ${
                          node.healthy ? "bg-emerald-500" : "bg-red-500"
                        }`}
                      />
                      {node.url}
                    </span>
                    <span className="font-mono text-[11px] text-[var(--muted)]">{node.role}</span>
                  </div>
                  <div className="flex flex-wrap gap-2">
                    <button
                      type="button"
                      disabled={!node.healthy}
                      onClick={() => runAction("kill", { url: node.url })}
                      className="inline-flex items-center gap-1 px-2.5 py-1 rounded border border-red-500/40 text-red-700 dark:text-red-400 disabled:opacity-40 hover:bg-red-500/10"
                    >
                      <PowerOff className="w-3.5 h-3.5" />
                      Kill node
                    </button>
                    <button
                      type="button"
                      disabled={node.healthy}
                      onClick={() => runAction("restart", { url: node.url })}
                      className="inline-flex items-center gap-1 px-2.5 py-1 rounded border border-emerald-500/40 text-emerald-700 dark:text-emerald-400 disabled:opacity-40 hover:bg-emerald-500/10"
                    >
                      <RotateCcw className="w-3.5 h-3.5" />
                      Restart (WAL replay)
                    </button>
                    {node.role === "REPLICA_ISR" && node.healthy && (
                      <button
                        type="button"
                        onClick={() =>
                          runAction("promote", { shardId: shard.shardId, replicaUrl: node.url })
                        }
                        className="inline-flex items-center gap-1 px-2.5 py-1 rounded border border-blue-500/40 text-blue-700 dark:text-blue-400 hover:bg-blue-500/10"
                      >
                        <ArrowUpCircle className="w-3.5 h-3.5" />
                        Promote replica
                      </button>
                    )}
                  </div>
                </div>
              ))}
            </div>
          ))}
        </div>
      )}

      {/* Event Log */}
      <div className="rounded-lg border border-[var(--border)] bg-[var(--surface)] p-4 space-y-2">
        <h2 className="font-semibold text-sm">Chaos &amp; Recovery Log</h2>
        {events.length === 0 ? (
          <p className="text-xs text-[var(--muted)]">Click Kill, Promote, or Restart above to record cluster events.</p>
        ) : (
          <ul className="font-mono text-xs space-y-1">
            {events.map((ev, i) => (
              <li key={i} className="text-[var(--muted)]">
                {ev}
              </li>
            ))}
          </ul>
        )}
      </div>
    </div>
  );
}
