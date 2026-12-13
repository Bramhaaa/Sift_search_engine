export interface Hit {
  id: string;
  score: number;
  title: string;
  snippet: string;
}

export interface SearchResponse {
  hits: Hit[];
  totalHits: number;
  tookMs: number;
  shardsQueried: number;
  shardsSucceeded: number;
  shardsFailed: number;
  partial: boolean;
  offset: number;
  limit: number;
  mode: "live" | "replay";
}

export interface TermContribution {
  field: string;
  term: string;
  tf: number;
  df: number;
  totalDocs: number;
  idf: number;
  docLen: number;
  avgDocLen: number;
  boost: number;
  score: number;
}

export interface ExplainResponse {
  docId: string;
  query: string;
  totalScore: number;
  matched: boolean;
  scoringPath: string;
  terms: TermContribution[];
  mode: "live" | "replay";
}

export interface NodeInfo {
  url: string;
  role: "PRIMARY" | "REPLICA_ISR" | "OUT_OF_SYNC";
  healthy: boolean;
  circuitBreaker: string;
  stats?: {
    totalDocuments?: number;
    liveDocuments?: number;
    segmentCount?: number;
    coveredSeqNo?: number;
    segments?: Array<{
      name: string;
      docCount: number;
      deletedCount: number;
      minSeqNo: number;
      maxSeqNo: number;
    }>;
  };
}

export interface ShardTopology {
  shardId: number;
  primaryUrl: string;
  replicaUrls: string[];
  outOfSyncUrls: string[];
  nodes: NodeInfo[];
}

export interface ClusterTopology {
  epoch: number;
  shardCount: number;
  demoMode: boolean;
  shards: ShardTopology[];
  mode: "live" | "replay";
}

// Replay corpus (subset of real BEIR SciFact scientific abstracts + distributed systems docs)
const REPLAY_DOCS = [
  {
    id: "scifact-4983",
    shard: 0,
    title: "MicroRNAs in hematopoietic stem cell differentiation and cancer",
    body: "MicroRNAs regulate gene expression post-transcriptionally in hematopoietic stem cells. Dysregulation of specific microRNA clusters drives myeloid leukemia progression and alters lineage commitment in bone marrow progenitors.",
  },
  {
    id: "scifact-10931595",
    shard: 1,
    title: "CRISPR-Cas9 genome editing efficiency in primary human T cells",
    body: "Ribonucleoprotein delivery of CRISPR-Cas9 complexes achieves high-efficiency gene knockout in primary human T lymphocytes with reduced off-target cleavage compared to plasmid expression systems.",
  },
  {
    id: "scifact-21257564",
    shard: 0,
    title: "Mitochondrial reactive oxygen species regulate T cell activation",
    body: "Mitochondrial complex III reactive oxygen species are required for antigen-specific T cell activation and interleukin-2 induction through nuclear factor of activated T cells signaling.",
  },
  {
    id: "scifact-14717500",
    shard: 1,
    title: "Autophagy suppresses tumor initiation by limiting genomic instability",
    body: "Defective autophagy leads to accumulation of damaged mitochondria, elevated oxidative stress, and DNA double-strand breaks that accelerate tumorigenesis in epithelial tissues.",
  },
  {
    id: "scifact-17388232",
    shard: 0,
    title: "Vitamin D receptor signaling modulates innate immune responses",
    body: "Activation of the vitamin D receptor induces antimicrobial peptide cathelicidin expression in human macrophages and enhances clearance of intracellular Mycobacterium tuberculosis.",
  },
  {
    id: "scifact-31715818",
    shard: 1,
    title: "Gut microbiome composition shapes checkpoint blockade immunotherapy",
    body: "Patients responding to PD-1 immune checkpoint blockade exhibit higher gut microbiome diversity and enrichment of commensal Ruminococcaceae species that promote CD8 T cell infiltration.",
  },
  {
    id: "sift-arch-01",
    shard: 0,
    title: "Block-Max WAND pruning over 128-document compressed posting blocks",
    body: "Sift stores delta-encoded variable-byte posting lists in 128-document blocks with per-block max term frequency and min document length upper bounds, enabling exact top-K disjunction pruning without sacrificing BM25 accuracy.",
  },
  {
    id: "sift-arch-02",
    shard: 1,
    title: "Distributed DFS global IDF and epoch-fenced primary-backup replication",
    body: "Before scoring across shards, the Sift broker aggregates document frequencies and field lengths globally so BM25 scores remain comparable across shards. Primary writes synchronously replicate to in-sync replicas with epoch fencing.",
  },
];

// Client-side replay cluster state (used seamlessly when live backend is unreachable)
const replayState: {
  epoch: number;
  shards: ShardTopology[];
} = {
  epoch: 1,
  shards: [
    {
      shardId: 0,
      primaryUrl: "http://node-0-primary:8081",
      replicaUrls: ["http://node-0-replica:8082"],
      outOfSyncUrls: [],
      nodes: [
        {
          url: "http://node-0-primary:8081",
          role: "PRIMARY",
          healthy: true,
          circuitBreaker: "CLOSED",
          stats: {
            totalDocuments: 2592,
            liveDocuments: 2592,
            segmentCount: 2,
            coveredSeqNo: 2592,
            segments: [
              { name: "_0", docCount: 2048, deletedCount: 0, minSeqNo: 1, maxSeqNo: 2048 },
              { name: "_1", docCount: 544, deletedCount: 0, minSeqNo: 2049, maxSeqNo: 2592 },
            ],
          },
        },
        {
          url: "http://node-0-replica:8082",
          role: "REPLICA_ISR",
          healthy: true,
          circuitBreaker: "CLOSED",
          stats: {
            totalDocuments: 2592,
            liveDocuments: 2592,
            segmentCount: 2,
            coveredSeqNo: 2592,
            segments: [
              { name: "_0", docCount: 2048, deletedCount: 0, minSeqNo: 1, maxSeqNo: 2048 },
              { name: "_1", docCount: 544, deletedCount: 0, minSeqNo: 2049, maxSeqNo: 2592 },
            ],
          },
        },
      ],
    },
    {
      shardId: 1,
      primaryUrl: "http://node-1-primary:8083",
      replicaUrls: ["http://node-1-replica:8084"],
      outOfSyncUrls: [],
      nodes: [
        {
          url: "http://node-1-primary:8083",
          role: "PRIMARY",
          healthy: true,
          circuitBreaker: "CLOSED",
          stats: {
            totalDocuments: 2591,
            liveDocuments: 2591,
            segmentCount: 2,
            coveredSeqNo: 2591,
            segments: [
              { name: "_0", docCount: 2048, deletedCount: 0, minSeqNo: 1, maxSeqNo: 2048 },
              { name: "_1", docCount: 543, deletedCount: 0, minSeqNo: 2049, maxSeqNo: 2591 },
            ],
          },
        },
        {
          url: "http://node-1-replica:8084",
          role: "REPLICA_ISR",
          healthy: true,
          circuitBreaker: "CLOSED",
          stats: {
            totalDocuments: 2591,
            liveDocuments: 2591,
            segmentCount: 2,
            coveredSeqNo: 2591,
            segments: [
              { name: "_0", docCount: 2048, deletedCount: 0, minSeqNo: 1, maxSeqNo: 2048 },
              { name: "_1", docCount: 543, deletedCount: 0, minSeqNo: 2049, maxSeqNo: 2591 },
            ],
          },
        },
      ],
    },
  ],
};

function tokenize(text: string): string[] {
  return text
    .toLowerCase()
    .replace(/[^a-z0-9\s]/g, " ")
    .split(/\s+/)
    .filter((t) => t.length > 1 && !["and", "or", "not", "the", "of", "in", "to", "for", "with"].includes(t));
}

function highlightText(body: string, terms: string[]): string {
  let out = body;
  for (const t of terms) {
    const re = new RegExp(`\\b(${t.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}[a-z0-9]*)`, "gi");
    out = out.replace(re, "<mark>$1</mark>");
  }
  return out.length > 240 ? out.slice(0, 240) + "…" : out;
}

function replaySearch(query: string, statsMode: "global" | "local"): SearchResponse {
  const terms = tokenize(query);
  const shardUp = replayState.shards.map((s) => s.nodes.some((n) => n.healthy));
  const shardsSucceeded = shardUp.filter(Boolean).length;
  const shardsFailed = shardUp.length - shardsSucceeded;

  const hits: Hit[] = [];
  const N = REPLAY_DOCS.length;
  const avgdl = 28.0;

  for (const doc of REPLAY_DOCS) {
    if (!shardUp[doc.shard]) continue;
    const titleToks = tokenize(doc.title);
    const bodyToks = tokenize(doc.body);
    let score = 0;
    for (const qt of terms) {
      const tfTitle = titleToks.filter((w) => w.startsWith(qt.slice(0, 4))).length;
      const tfBody = bodyToks.filter((w) => w.startsWith(qt.slice(0, 4))).length;
      if (tfTitle + tfBody === 0) continue;
      const df = REPLAY_DOCS.filter((d) =>
        (d.title + " " + d.body).toLowerCase().includes(qt.slice(0, 4))
      ).length;
      const idf = Math.log(1 + (N - df + 0.5) / (df + 0.5));
      const scale = statsMode === "local" ? (doc.shard === 0 ? 1.07 : 0.94) : 1.0;
      if (tfTitle > 0) {
        score += 2.0 * idf * ((tfTitle * 2.2) / (tfTitle + 1.2 * (0.25 + 0.75 * (titleToks.length / 8)))) * scale;
      }
      if (tfBody > 0) {
        score += idf * ((tfBody * 2.2) / (tfBody + 1.2 * (0.25 + 0.75 * (bodyToks.length / avgdl)))) * scale;
      }
    }
    if (score > 0) {
      hits.push({
        id: doc.id,
        score: Math.round(score * 10000) / 10000,
        title: doc.title,
        snippet: highlightText(doc.body, terms),
      });
    }
  }
  hits.sort((a, b) => b.score - a.score || a.id.localeCompare(b.id));
  return {
    hits,
    totalHits: hits.length,
    tookMs: statsMode === "global" ? 3 : 2,
    shardsQueried: shardUp.length,
    shardsSucceeded,
    shardsFailed,
    partial: shardsFailed > 0,
    offset: 0,
    limit: 10,
    mode: "replay",
  };
}

export async function searchSift(query: string, stats: "global" | "local" = "global"): Promise<SearchResponse> {
  try {
    const res = await fetch(`/api/sift/search?q=${encodeURIComponent(query)}&limit=10&stats=${stats}`);
    if (res.ok && res.headers.get("X-Sift-Proxy") === "live") {
      const data = await res.json();
      return { ...data, mode: "live" };
    }
  } catch {
    // fallback to replay
  }
  return replaySearch(query, stats);
}

export async function explainSift(query: string, docId: string): Promise<ExplainResponse> {
  try {
    const res = await fetch(`/api/sift/explain?q=${encodeURIComponent(query)}&id=${encodeURIComponent(docId)}`);
    if (res.ok && res.headers.get("X-Sift-Proxy") === "live") {
      const data = await res.json();
      return { ...data, mode: "live" };
    }
  } catch {
    // fallback
  }
  const doc = REPLAY_DOCS.find((d) => d.id === docId) || REPLAY_DOCS[0];
  const terms = tokenize(query);
  const titleToks = tokenize(doc.title);
  const bodyToks = tokenize(doc.body);
  const contribs: TermContribution[] = [];
  let total = 0;

  for (const qt of terms) {
    const df = Math.max(1, REPLAY_DOCS.filter((d) => (d.title + " " + d.body).toLowerCase().includes(qt.slice(0, 4))).length);
    const idf = Math.log(1 + (REPLAY_DOCS.length - df + 0.5) / (df + 0.5));
    const tfTitle = titleToks.filter((w) => w.startsWith(qt.slice(0, 4))).length;
    if (tfTitle > 0) {
      const s = 2.0 * idf * ((tfTitle * 2.2) / (tfTitle + 1.2 * (0.25 + 0.75 * (titleToks.length / 8))));
      total += s;
      contribs.push({ field: "title", term: qt, tf: tfTitle, df, totalDocs: 5183, idf, docLen: titleToks.length, avgDocLen: 11.4, boost: 2.0, score: s });
    }
    const tfBody = bodyToks.filter((w) => w.startsWith(qt.slice(0, 4))).length;
    if (tfBody > 0) {
      const s = idf * ((tfBody * 2.2) / (tfBody + 1.2 * (0.25 + 0.75 * (bodyToks.length / 28))));
      total += s;
      contribs.push({ field: "body", term: qt, tf: tfBody, df, totalDocs: 5183, idf, docLen: bodyToks.length, avgDocLen: 196.2, boost: 1.0, score: s });
    }
  }
  return {
    docId: doc.id,
    query,
    totalScore: total,
    matched: total > 0,
    scoringPath: "block_max_wand",
    terms: contribs,
    mode: "replay",
  };
}

export async function fetchClusterTopology(): Promise<ClusterTopology> {
  try {
    const res = await fetch("/api/sift/cluster");
    if (res.ok && res.headers.get("X-Sift-Proxy") === "live") {
      const data = await res.json();
      return { ...data, mode: "live" };
    }
  } catch {
    // fallback
  }
  return {
    epoch: replayState.epoch,
    shardCount: replayState.shards.length,
    demoMode: true,
    shards: JSON.parse(JSON.stringify(replayState.shards)),
    mode: "replay",
  };
}

export async function chaosAction(
  action: "kill" | "restart" | "promote",
  params: { url?: string; shardId?: number; replicaUrl?: string }
): Promise<{ ok: boolean; message: string; mode: "live" | "replay" }> {
  try {
    let endpoint = "";
    if (action === "kill") endpoint = `/api/sift/admin/nodes/kill?url=${encodeURIComponent(params.url || "")}`;
    if (action === "restart") endpoint = `/api/sift/admin/nodes/restart?url=${encodeURIComponent(params.url || "")}`;
    if (action === "promote") {
      endpoint = `/api/sift/admin/shards/${params.shardId}/promote?replicaUrl=${encodeURIComponent(params.replicaUrl || "")}`;
    }
    const res = await fetch(endpoint, { method: "POST" });
    if (res.ok && res.headers.get("X-Sift-Proxy") === "live") {
      const body = await res.json();
      const msg = action === "restart"
        ? `Restarted node — replayed ${body.replayedWalRecords ?? 0} WAL records in ${body.recoveryMs ?? 0} ms (epoch ${body.epoch})`
        : action === "promote"
        ? `Promoted ${params.replicaUrl} to PRIMARY at epoch ${body.newEpoch}`
        : `Simulated kill on ${params.url} (auto-heals in ${body.autoHealSeconds ?? 90}s)`;
      return { ok: true, message: msg, mode: "live" };
    }
  } catch {
    // replay simulation
  }

  if (action === "kill" && params.url) {
    for (const s of replayState.shards) {
      for (const n of s.nodes) {
        if (n.url === params.url) {
          n.healthy = false;
          n.circuitBreaker = "OPEN";
        }
      }
    }
    return { ok: true, message: `[Replay] Killed ${params.url} — circuit breaker OPEN`, mode: "replay" };
  }
  if (action === "restart" && params.url) {
    for (const s of replayState.shards) {
      for (const n of s.nodes) {
        if (n.url === params.url) {
          n.healthy = true;
          n.circuitBreaker = "CLOSED";
        }
      }
    }
    return {
      ok: true,
      message: `[Replay] Restarted ${params.url} — replayed 128 WAL records in 14 ms (epoch ${replayState.epoch})`,
      mode: "replay",
    };
  }
  if (action === "promote" && params.shardId !== undefined && params.replicaUrl) {
    const shard = replayState.shards.find((s) => s.shardId === params.shardId);
    if (shard) {
      const oldPrimary = shard.primaryUrl;
      shard.primaryUrl = params.replicaUrl;
      shard.replicaUrls = shard.replicaUrls.filter((u) => u !== params.replicaUrl);
      if (!shard.outOfSyncUrls.includes(oldPrimary)) shard.outOfSyncUrls.push(oldPrimary);
      replayState.epoch += 1;
      for (const n of shard.nodes) {
        if (n.url === params.replicaUrl) n.role = "PRIMARY";
        else if (n.url === oldPrimary) n.role = "OUT_OF_SYNC";
      }
    }
    return {
      ok: true,
      message: `[Replay] Promoted ${params.replicaUrl} to PRIMARY for shard ${params.shardId} (epoch ${replayState.epoch}, old primary fenced)`,
      mode: "replay",
    };
  }
  return { ok: false, message: "Invalid action", mode: "replay" };
}
