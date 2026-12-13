import { ImageResponse } from "next/og";

export const runtime = "edge";
export const alt = "Sift Distributed Search Engine";
export const size = { width: 1200, height: 630 };
export const contentType = "image/png";

export default function Image() {
  return new ImageResponse(
    (
      <div
        style={{
          height: "100%",
          width: "100%",
          display: "flex",
          flexDirection: "column",
          justifyContent: "space-between",
          backgroundColor: "#0d1117",
          color: "#e6edf3",
          padding: "64px",
          fontFamily: "sans-serif",
        }}
      >
        <div style={{ display: "flex", alignItems: "center", gap: "16px", fontSize: 28, color: "#58a6ff" }}>
          <div style={{ width: 20, height: 20, backgroundColor: "#58a6ff", borderRadius: 4 }} />
          <span>Sift</span>
        </div>
        <div style={{ display: "flex", flexDirection: "column", gap: "18px" }}>
          <div style={{ fontSize: 64, fontWeight: 700, lineHeight: 1.1 }}>
            Distributed Full-Text Search Engine
          </div>
          <div style={{ fontSize: 28, color: "#8b949e" }}>
            Immutable segments · Block-Max WAND · DFS Global BM25 · Epoch-fenced replication
          </div>
        </div>
        <div style={{ fontSize: 22, color: "#8b949e" }}>
          Java 21 · Benchmarked against Apache Lucene 9 on BEIR SciFact &amp; NFCorpus
        </div>
      </div>
    ),
    { ...size }
  );
}
