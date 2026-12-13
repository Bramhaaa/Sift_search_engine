# Key Decisions

Full ADRs live in `docs/adr/0001-design-decisions.md`. Summary:

1. **Format v2 (breaking):** 128-doc delta+VByte blocks, inline skip tables `(lastDocId, blockOffset, maxTf, minDocLen)`, lazy `.pos`, sorted `.dict`, `.ids` map; rejects v1 with `CorruptIndexException`.
2. **Persistent `LiveDocs` bitmaps:** Versioned `<seg>_del_<gen>.bits` referenced in `manifest_<gen>` v2 so deletes/updates survive refresh and restart without mutating segments.
3. **Generational WAL + atomic in-place truncate:** `openAppend` prevents wipe-on-reopen; `FileChannel.truncate` + `force(true)` repairs torn tails safely.
4. **Block-Max WAND + 12-decimal canonicalization:** Prunes strictly `< threshold` with ordinal tie-breaking and 12-decimal rounding in `TopKCollector` to eliminate 1-ULP IEEE-754 summation-order drift on ties.
5. **DFS Global IDF as default:** Pre-query `/stats` phase sums `N`, `fieldTotalLengths`, and term `df` across shards; `?stats=local` available for ablation.
6. **Sync primary-backup + single broker-controller (no consensus):** Documented honestly in `docs/GUARANTEES.md`; no Raft/Paxos claimed.
7. **Safe demo chaos:** In-process `simulatedDown` flag with 90 s auto-heal; `restart` genuinely closes and reopens `DiskShardEngine` to run real WAL replay.
8. **Zero-dollar hosting:** Azure for Students VM + `.nip.io` (Caddy TLS) + Vercel Hobby (`web/` with automatic Replay Mode fallback).
