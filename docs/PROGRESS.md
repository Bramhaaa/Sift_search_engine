# Sift — Progress Log

## Phase 0: Audit (Completed 2026-12-13)
- Audited full repository at commit `b9b8fea` (~8.8k LOC Java across 4 Maven modules).
- Ran baseline `./mvnw test`: **139 tests, 0 failures** (75 stemmer vectors, 4 deterministic crash tests, 2 tiny in-memory differential tests).
- Reproduced 6 critical/high correctness & durability bugs empirically:
  1. WAL reopen truncates `wal.log` -> data loss on 2nd restart, `CorruptIndexException` on 3rd.
  2. WAL torn-tail repair deletes and rewrites `wal.log` (not crash-safe).
  3. Updates show 2 versions across segments.
  4. Deletes resurrect after refresh + restart.
  5. Delete + re-add shows 2 versions.
  6. Per-segment IDF + hardcoded `avgdl = 100.0` causes score to change from 1.157 to 0.223 depending on segment layout.
- Recorded full audit in [docs/AUDIT.md](AUDIT.md) and marked core engine packages `@human-owned` in `CODEOWNERS`.
- Next: Phase 1a (Durability fixes).
