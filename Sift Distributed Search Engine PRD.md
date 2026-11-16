# Sift: Distributed Search Engine PRD

Oct 31, 2026 and @Bramha

## 1. Overview

Sift is a distributed full-text search engine written in Java 21. It indexes documents into immutable on-disk segments, ranks results with BM25, and answers queries across sharded, replicated nodes. One engineer builds it in about nine weeks, and its credibility rests on measured benchmarks against Apache Lucene on the same corpus.

**Problem.** Full-text search sits under product catalogues, log tools, document stores and code search, yet most engineers use it as a black box (Lucene, Elasticsearch, OpenSearch). Few can explain how an index is laid out on disk, why segment merges exist, or what happens when one query spans several shards. Sift makes those internals explicit, measurable and testable.

**Product statement.** A developer sends documents to Sift over HTTP, then sends keyword, boolean or phrase queries and gets ranked results with highlighted snippets in milliseconds. An operator can add shards, kill nodes, and watch the cluster keep answering. A reviewer can read the benchmark report and reproduce every number from one command.

**Positioning.** Sift is a general-purpose index and storage engine, not a vertical product. It has no crawler, no web-scale ranking signals and no domain-specific features, so the same skills apply to any backend, infrastructure or platform team.

**Why this project.**

- **Depth:** it combines a storage engine (segments, compression, merging, crash recovery) with distributed query execution (sharding, scatter-gather, replication).
- **Measurability:** every claim has a number: indexing throughput, p50/p99 latency, index size, nDCG@10 against Lucene, recovery time.
- **Transferability:** the same ideas appear in databases, caches, log systems and analytics engines.
- **Honest scale story:** it is designed to scale horizontally and tested at small scale, with extrapolation clearly labelled as extrapolation.

**Working name.** Sift. It is a placeholder and does not change any requirement below.

## 2. Goals, non-goals and success metrics

Sift succeeds if it matches Lucene's ranking quality, stays within a small factor of its speed, never loses an acknowledged write, and keeps answering when a node dies. Every target below is a pass/fail line in the final benchmark report. Targets are proposals to be confirmed after the first baseline run, and they are relative to Lucene wherever an absolute number would depend on hardware.

### 2.1 Goals

1. Build a correct inverted index with BM25 ranking, written from scratch (no Lucene code in the engine path).
2. Store the index as immutable segments with a background merge policy, so writes never block reads.
3. Make indexing crash-safe with a write-ahead log and an atomic manifest.
4. Shard the index across nodes and answer queries through a broker that fans out and merges top-K results.
5. Replicate each shard so a single node failure does not stop queries or lose data.
6. Publish a reproducible benchmark and relevance evaluation against Lucene.
7. Ship a documented design with the trade-offs explained, usable as interview material.

### 2.2 Non-goals

- No web crawler, no link analysis, no machine-learned ranking.
- No languages beyond English in v1 (the analyzer interface stays pluggable).
- No consensus protocol (Raft or Paxos) in v1; replication is primary-backup with documented limits. It is a stretch goal.
- No in-place document updates: an update is a delete plus a new insert.
- No multi-tenant security model, no per-user access control.
- No claim of beating Lucene on speed, and no sub-millisecond latency claims.
- No Kubernetes, service mesh or managed-cloud dependencies.

### 2.3 Success metrics

| Area | Metric | Target | How it is measured |
| --- | --- | --- | --- |
| Relevance | nDCG@10 versus Lucene BM25 on the labelled query set | Within 2% (relative) | Evaluation harness, 50+ judged queries, same corpus and analyzer settings |
| Query latency | p50 / p99 for top-10 two-term OR queries, 1M documents, one shard, warm | 10 ms / 50 ms or better | Load generator, fixed query log, reference machine recorded |
| Query throughput | Queries per second at p99 under 100 ms, one shard | At least 50% of Lucene on the same machine | Same query log and concurrency for both engines |
| Indexing | Documents per second, one shard, bulk load | At least 50% of Lucene | Same corpus, same analyzer, same commit interval |
| Index size | Postings plus dictionary size | At most 1.5x Lucene's | On-disk size after final merge, stored fields excluded for both |
| Durability | Acknowledged writes lost across crash trials | 0 in 100 randomised kill trials | Failure-injection harness with a verifier |
| Recovery | Time from process start to serving queries after a crash, 1M-document shard | 10 s or less | Timed restart after kill -9 |
| Scale-out | Throughput efficiency from 1 to 4 shards at constant per-shard data | 0.7 or better, where 1.0 is linear | Same load profile, cores per shard recorded |
| Availability | Error rate during one-node failure with replication factor 2 | Under 1% of queries, recovery under 15 s | Failure-injection run with live query load |
| Quality gate | Line coverage in the engine modules | 80% or better, plus property tests for core invariants | CI report |
| Reproducibility | One command regenerates the benchmark report | Yes | Documented script, pinned dataset checksum |

## 3. Users, personas and use cases

Sift has four kinds of user, and the benchmark reviewer matters as much as the application developer, because the project's value is proven by what a stranger can verify. Each requirement in sections 5 to 8 traces back to one of the stories below.

### 3.1 Personas

| Persona | Who they are | What they need from Sift |
| --- | --- | --- |
| Application developer | Builds an app that needs search over articles, product text, notes or documentation | A simple HTTP API to index and query, predictable latency, clear query syntax, snippets |
| Operator | Runs a small cluster, watches it, and is on call for it | Health and metrics endpoints, safe node add and remove, predictable recovery, clear logs |
| Reviewer | A hiring engineer or peer who reads the repository and report | A short design doc, a reproducible benchmark, honest limits, tests that prove the hard claims |
| Maintainer | The builder, months later | A modular codebase, a decisions log, fast tests, a failure-injection harness |

### 3.2 User stories

| ID | Persona | Story | Acceptance criterion |
| --- | --- | --- | --- |
| U1 | Application developer | I send a batch of documents and get back a confirmation per batch | Batch acknowledged only after it is durable; partial failures reported per document |
| U2 | Application developer | I search with plain keywords and get ranked results | Results sorted by BM25 score, stable for equal scores, top-K configurable up to 100 |
| U3 | Application developer | I use AND, OR, NOT, parentheses and quoted phrases | Parser rejects malformed queries with a position-specific error |
| U4 | Application developer | I see which words matched, in context | Snippets with highlighted terms, length-capped, safe to render as escaped text |
| U5 | Application developer | I delete or replace a document by its ID | Deleted documents never appear after the next refresh; replacement shows only the newest version |
| U6 | Application developer | I page through results | Offset and limit supported, with a documented cost for deep pages |
| U7 | Operator | I add a shard or a replica while the cluster is serving | No query errors attributable to the change beyond the documented window |
| U8 | Operator | I kill a node and the cluster keeps answering | Queries succeed through replicas; a degraded flag is visible in health output |
| U9 | Operator | I see latency, queue depth, merge activity and index size | Metrics endpoint with the series listed in section 8.6 |
| U10 | Reviewer | I run one command and regenerate the benchmark report | Report includes hardware, dataset checksum, Sift and Lucene numbers side by side |
| U11 | Reviewer | I read what the system does not guarantee | Design doc has an explicit limits and guarantees section |
| U12 | Maintainer | I change the merge policy without touching the query path | Merge policy behind an interface with its own tests |

### 3.3 Primary use cases

1. **Bulk-load and search a document corpus:** load a Wikipedia subset, search it, compare with Lucene.
2. **Live ingestion while serving:** documents arrive continuously, appear in search after the refresh interval, and queries never block.
3. **Cluster failure drill:** kill a shard replica during a query load test and show the error rate and recovery time.
4. **Cluster growth drill:** add a shard, rebalance, and show the change in per-shard data and latency.

## 4. Scope and release plan

The build ships in four releases over nine weeks, from Monday 2 November to Sunday 3 January, with a working single-node engine by 29 November and the distributed layer after it. A usable single-node engine with honest benchmarks is worth more than an unfinished cluster, so the plan protects release R1 and cuts distributed features first if time runs short.

### 4.1 Hard constraints

| Constraint | Detail | Consequence for the design |
| --- | --- | --- |
| Time | About 9 weeks before the builder joins a full-time internship on 4 January | Fixed deadline; scope is the variable |
| Budget | Zero spend | Free-tier hosting only; benchmarks run locally |
| Language | Java 21, Maven; the builder is still learning Java | Plain Java with minimal frameworks, so the engine is understood line by line |
| Team | One engineer | No parallel workstreams; strict release gates |
| Hardware | Personal laptop for builds and benchmarks | Reference machine recorded in every report; cluster tests run as processes on one machine |
| Hosting | Free tier with 512 MB memory and ephemeral disk is the likely target | Hosted demo is a small corpus; the full benchmark is local |
| Independence | No team-specific features | General-purpose engine and naming |

### 4.2 Releases

| Release | Target date | Content | Exit criterion |
| --- | --- | --- | --- |
| R0 Walking skeleton | Sun 8 Nov | Analyzer, in-memory inverted index, BM25, command-line search over 10k documents | Correct results on a hand-checked query set; unit tests green |
| R1 Single-node engine | Sun 29 Nov | Immutable on-disk segments, posting compression, write-ahead log, manifest, background merge, query parser, HTTP API, snippets, Lucene baseline harness | Passes crash tests; 1M-document benchmark and nDCG comparison produced |
| R2 Distributed engine | Sun 20 Dec | Shards, broker with scatter-gather, replication, rebalancing on shard add, metrics, failure-injection harness, deployed demo | Availability and scale-out targets measured |
| R3 Release | Sun 3 Jan | Final benchmark report, design doc, demo recording, README, resume write-up | Reviewer can regenerate the report from one command |

### 4.3 Capability scope by tier

| Capability | Required (R1 and R2) | Stretch |
| --- | --- | --- |
| Analysis | Lowercase, tokenize, stop words, Porter-style stemming | Pluggable analyzers, a second language |
| Index | Segments, delta plus variable-byte compression, skip pointers, positions for phrases | Block-packed integer compression |
| Ranking | BM25 with tunable k1 and b, top-K heap | Dynamic pruning (WAND or MaxScore) if not already in R1 |
| Queries | Terms, AND, OR, NOT, parentheses, quoted phrases | Fuzzy match, field boosts, prefix queries |
| Durability | WAL, atomic manifest, crash recovery | Configurable fsync policies compared in the report |
| Cluster | Hash sharding, scatter-gather broker, primary-backup replicas, static membership | Dynamic membership, automatic failover with consensus |
| Ops | Health, metrics, structured logs | Dashboard, tracing |
| Interface | HTTP JSON API and one minimal search page | Client library |

### 4.4 Cut order if the schedule slips

1. Stretch items first, in the order listed above.
2. Automatic rebalancing on shard add (keep a documented manual reshard).
3. Replication (keep sharding, document the single-copy limit, and keep the crash-recovery tests).
4. Dynamic pruning (keep exhaustive scoring with a documented latency cost).
5. Never cut: correctness tests, crash recovery, the Lucene baseline, the benchmark report.

## 5. Functional requirements

This section lists 54 testable requirements in eight groups, each with a priority and a target release. Priority P0 means the release fails without it, P1 means it should ship and is the first thing cut if the schedule slips, and P2 is a stretch. Each requirement is written so a test can pass or fail it.

### 5.1 Ingestion

| ID | Requirement | Pri | Rel |
| --- | --- | --- | --- |
| FR-ING-1 | Accept documents as JSON with a client-supplied string ID, a title field and a body field; reject documents over 1 MB with a specific error | P0 | R1 |
| FR-ING-2 | Bulk endpoint accepts up to 1,000 documents or 10 MB per request, whichever is reached first, and reports a result per document | P0 | R1 |
| FR-ING-3 | A write is acknowledged only after it is appended to the write-ahead log and synced according to the configured policy (default: sync every request) | P0 | R1 |
| FR-ING-4 | New documents become searchable after the next refresh (default 1 second); an explicit refresh call exists for tests | P0 | R1 |
| FR-ING-5 | Deleting by ID marks the document deleted in a per-segment deletion bitmap; space is reclaimed at merge | P0 | R1 |
| FR-ING-6 | Indexing an existing ID replaces the old version; no refresh ever shows both versions | P0 | R1 |
| FR-ING-7 | Repeating a write with the same ID and the same content hash is a no-op, so client retries are safe | P1 | R1 |
| FR-ING-8 | When the write buffer or merge backlog exceeds configured limits, return 429 with a retry hint instead of growing memory | P0 | R1 |
| FR-ING-9 | A loader tool converts a Wikipedia dump to line-delimited JSON and verifies the dataset checksum | P1 | R1 |

### 5.2 Text analysis

| ID | Requirement | Pri | Rel |
| --- | --- | --- | --- |
| FR-ANA-1 | Pipeline: Unicode normalisation, lowercasing, splitting on non-alphanumeric boundaries; handling of apostrophes, hyphens and digits is documented and tested | P0 | R0 |
| FR-ANA-2 | Stop words are configurable, default to a short English list, and still count toward document length | P0 | R0 |
| FR-ANA-3 | A Porter-style stemmer is implemented from scratch and tested against a published sample vocabulary | P0 | R0 |
| FR-ANA-4 | The same analyzer runs at index time and query time; its name and version are stored in segment metadata, and a mismatch refuses to open the segment | P0 | R1 |
| FR-ANA-5 | Tokens longer than 255 characters are dropped and counted in a metric | P0 | R0 |
| FR-ANA-6 | Token positions are recorded, with a documented rule for position gaps left by removed stop words | P0 | R0 |
| FR-ANA-7 | Analyzers sit behind an interface so another can be added without touching the index code | P2 | R2 |

### 5.3 Index structure and maintenance

| ID | Requirement | Pri | Rel |
| --- | --- | --- | --- |
| FR-IDX-1 | An in-memory buffer builds the inverted index (term to document IDs, frequencies, positions) and flushes to a new immutable segment when it reaches 32 MB or the refresh timer fires with data pending | P0 | R1 |
| FR-IDX-2 | A segment holds a sorted term dictionary, postings, a stored-fields area, a per-document length table, a deletion bitmap and metadata | P0 | R1 |
| FR-IDX-3 | Document IDs in postings are delta-encoded; numbers use variable-byte encoding; skip pointers appear every 128 entries | P0 | R1 |
| FR-IDX-4 | The term dictionary supports exact lookup and ordered scan, using a block index plus binary search | P0 | R1 |
| FR-IDX-5 | Segments are immutable once written; every file carries a checksum that is verified when the segment opens | P0 | R1 |
| FR-IDX-6 | A manifest names the live segments and a generation number; it is replaced by writing a temporary file, syncing it, renaming atomically and syncing the directory | P0 | R1 |
| FR-IDX-7 | A tiered merge policy merges groups of similar-sized segments in background threads, throttled by an I/O budget, dropping deleted documents | P0 | R1 |
| FR-IDX-8 | Each query runs on a consistent snapshot of segments; a segment file is deleted only after its last reader releases it (reference counting) | P0 | R1 |
| FR-IDX-9 | Segment-local document numbers map to external IDs; the mapping is stored in the segment | P0 | R1 |
| FR-IDX-10 | A force-merge call merges down to a requested segment count, used to make benchmarks comparable | P1 | R1 |

### 5.4 Query language

| ID | Requirement | Pri | Rel |
| --- | --- | --- | --- |
| FR-QRY-1 | Bare terms combine with OR by default; a per-request option switches the default to AND | P0 | R1 |
| FR-QRY-2 | Operators AND, OR, NOT and parentheses are supported; precedence is NOT, then AND, then OR | P0 | R1 |
| FR-QRY-3 | A quoted phrase matches only documents containing the analysed terms adjacent and in order | P0 | R1 |
| FR-QRY-4 | A malformed query returns HTTP 400 with the error position and a message; nothing is executed | P0 | R1 |
| FR-QRY-5 | A query made only of NOT clauses is rejected with an explanation | P0 | R1 |
| FR-QRY-6 | A per-query timeout (default 2 s) returns partial results with a timed-out flag, never a hang | P0 | R1 |
| FR-QRY-7 | Prefix, fuzzy and field-boost queries | P2 | R2 |

### 5.5 Ranking

| ID | Requirement | Pri | Rel |
| --- | --- | --- | --- |
| FR-RNK-1 | BM25 with k1 = 1.2 and b = 0.75 by default, both overridable per request; the IDF variant used is documented and never negative | P0 | R0 |
| FR-RNK-2 | Collection statistics (document count, average length, document frequency) are computed per shard; ranking differences from Lucene's statistics handling are documented | P0 | R1 |
| FR-RNK-3 | Top-K selection uses a bounded min-heap, K up to 100, with deterministic tie-breaking (higher score, then lower external ID) | P0 | R1 |
| FR-RNK-4 | Dynamic pruning (MaxScore or WAND) with per-term score upper bounds; a test proves identical top-K to exhaustive scoring on random queries | P1 | R1 |
| FR-RNK-5 | Optional global statistics: before scoring, the broker gathers document frequencies from all shards so scores are comparable across shards | P1 | R2 |
| FR-RNK-6 | A title field weighted above body (simple field weighting) | P1 | R1 |

### 5.6 Results

| ID | Requirement | Pri | Rel |
| --- | --- | --- | --- |
| FR-RES-1 | Each hit returns external ID, score, title and a snippet | P0 | R1 |
| FR-RES-2 | The snippet is the best window of at most 200 characters, chosen by the number of distinct query terms it contains, with matches marked and all other text escaped | P0 | R1 |
| FR-RES-3 | The response reports total matches as exact when scoring was exhaustive and as a lower bound when pruning skipped documents | P0 | R1 |
| FR-RES-4 | The response reports elapsed time and, in cluster mode, shards queried, succeeded and failed | P0 | R2 |
| FR-RES-5 | Offset and limit paging with offset plus limit capped at 1,000 | P1 | R1 |

### 5.7 API surface

| ID | Requirement | Pri | Rel |
| --- | --- | --- | --- |
| FR-API-1 | HTTP and JSON with a version prefix; operations: bulk index, put and delete by ID, search, refresh, health, metrics and index statistics | P0 | R1 |
| FR-API-2 | One error format everywhere: machine-readable code, human message and request ID | P0 | R1 |
| FR-API-3 | The request ID travels from the broker to every shard and appears in all related log lines | P0 | R2 |
| FR-API-4 | Write and admin operations require a static bearer token; the public demo exposes search only | P0 | R1 |
| FR-API-5 | A per-client token-bucket rate limit protects the hosted demo | P1 | R2 |

### 5.8 Administration and tooling

| ID | Requirement | Pri | Rel |
| --- | --- | --- | --- |
| FR-ADM-1 | Configuration comes from a file with environment overrides; the effective configuration is logged at start-up with secrets redacted | P0 | R1 |
| FR-ADM-2 | Graceful shutdown stops accepting requests, flushes the buffer, syncs the log and closes segments | P0 | R1 |
| FR-ADM-3 | A segment-inspection command lists segments with sizes, document counts and deleted ratio | P1 | R1 |
| FR-ADM-4 | A verification command checks every checksum and cross-checks statistics against postings | P0 | R1 |
| FR-ADM-5 | A benchmark command runs the full evaluation and writes the report | P0 | R3 |

## 6. System architecture

Sift has three layers. A single-shard engine owns a directory of immutable segments and a write-ahead log. A shard server exposes that engine over an internal protocol. A stateless broker fans queries out to shards and merges the answers, while a small controller holds the routing table that says which node owns which shard.

### 6.1 Components

| Component | Responsibility | Holds state | If it fails |
| --- | --- | --- | --- |
| Broker | Public HTTP API; parses and validates queries once; routes writes to the owning shard's primary by hash of the document ID; for reads, picks one in-sync copy of every shard, merges their top-K lists, then fetches snippets for the final page only; enforces timeouts and retries a second copy | No (caches the routing table with its epoch) | Another broker serves; clients retry |
| Shard server | Hosts one or more shard engines; serves internal query, fetch, write, replication and health calls | Yes: one data directory per shard | Controller promotes an in-sync replica |
| Engine | One shard's write-ahead log, write buffer, segment set, merge scheduler, searcher and analyzer | Yes: log, segments, manifest | Recovers from manifest plus log on restart |
| Controller | Routing table (shard to primary, replicas and epoch); heartbeats; replica promotion; shard moves | A small table persisted to disk | Cluster keeps serving with the last known table; no promotions until it returns (documented limit) |
| Metrics | Every process exposes counters, gauges and latency histograms | No | A monitoring gap only |

### 6.2 Write path

1. The client posts a bulk request to any broker with the bearer token.
2. The broker assigns each document to a shard: hash of the external ID modulo the shard count, which is fixed when the index is created.
3. The broker sends each sub-batch to that shard's primary, tagged with the routing epoch it used.
4. The primary refuses the request if its own epoch is newer (fencing against stale routing), otherwise appends the records to its write-ahead log and gives each a sequence number.
5. The primary forwards the records to every in-sync replica, and each replica appends them to its own log and acknowledges.
6. The primary syncs its log according to the configured policy and replies success only after every in-sync replica has acknowledged.
7. Records enter the in-memory buffer. On refresh (default every second) the buffer becomes a new segment that is synced to disk and added to the manifest, which makes the documents searchable and lets the covered log entries be truncated.

### 6.3 Read path

1. The client sends a search to any broker.
2. The broker parses and validates the query once and rejects malformed queries.
3. Optional statistics phase (FR-RNK-5): the broker asks each shard for document counts and document frequencies of the query terms and sums them.
4. Query phase: the broker sends the parsed query and K = offset plus limit to one in-sync copy of every shard. Each shard scores on a snapshot of its segments with a bounded heap and returns document references and scores.
5. The broker merges the shard lists with a heap into the global top-K.
6. Fetch phase: the broker asks the owning shards for titles and snippets of the final page only.
7. The broker returns hits plus elapsed time, shard counts and the timed-out flag. A shard that fails or is slow is retried once on another copy inside the timeout budget; otherwise it is counted as failed and the response is marked partial.

### 6.4 Segment lifecycle

A segment is written once and never modified. Deletions are recorded in a separate, versioned deletion-bitmap file referenced from the manifest, so the segment itself stays immutable. A merge reads several segments, writes one new segment without deleted documents, and swaps the manifest atomically. Old files are removed only when the last query reading them finishes (reference counting). On start-up the engine lists the directory, compares it with the manifest, and removes orphan files left by a crash during a flush or merge.

### 6.5 Cluster coordination

- **Routing table:** for each shard, its primary, its replicas, which replicas are in sync, and an epoch number that increases on every primary change.
- **Failure detection:** the controller heartbeats every node each second and declares a node failed after three missed beats.
- **Promotion:** the controller promotes the in-sync replica with the highest sequence number, bumps the epoch and publishes the table. The old primary, if it returns, is fenced by the epoch check and must resynchronise as a replica.
- **Stale routing:** a node that receives a request with an old epoch answers with a specific error, and the broker refreshes its table and retries once.
- **Shard move (adding a node):** copy segments and the log tail to the new node while the old copy keeps serving, catch up, then switch the routing table at a new epoch and delete the old copy.
- **Known limit:** there is one controller and no consensus protocol, so promotions pause while it is down. Making the controller a Raft group is a stretch goal.

### 6.6 Key design decisions

| Decision | Choice | Alternatives considered | Why |
| --- | --- | --- | --- |
| Storage model | Immutable segments with background merge | In-place B-tree updates; memtable-only LSM | Readers need no locks, crash recovery is simple, writes are sequential; the cost is write amplification during merges |
| Partitioning | Fixed shard count, documents placed by hash of ID | Consistent hashing; range partitioning | Even spread and simple routing; the cost is that the shard count cannot change without a rebuild, so the default leaves headroom (8 shards) |
| Query partitioning | Document-partitioned: each shard indexes a subset of documents | Term-partitioned: each shard owns a subset of terms | Simple scatter-gather and independent shards; the cost is that every query touches every shard |
| Replication | Primary-backup, synchronous to the in-sync set, with epoch fencing | Asynchronous replication; Raft per shard | Gives zero acknowledged-write loss on single failures without a consensus implementation; the cost is the controller's single point of failure |
| Scoring statistics | Per-shard by default, optional global-statistics phase | Always global | Per-shard is cheaper and close enough on evenly hashed data; the global phase is measured against it in the report |
| Result retrieval | Query then fetch | Return snippets with scores | Avoids fetching snippets that paging will discard |
| Integer compression | Delta plus variable-byte | Block bit-packing with SIMD | Easier to implement and verify in the time available; faster decoding is a stretch |
| Concurrency | Java 21 virtual threads for request handling; a dedicated bounded pool for flush and merge | One shared pool | Keeps merges from starving queries and makes the limit explicit |
| Frameworks | Engine in plain Java with no framework; broker and shard servers on Spring Boot | Spring everywhere; no framework | The engine is understood line by line, while Spring Boot provides configuration, health and metrics for the services |
| Internal protocol | HTTP and JSON | gRPC with Protocol Buffers | Fewer moving parts in a nine-week build; serialisation cost is measured and gRPC is a stretch |

## 7. Scalability model

All numbers in this section are planning estimates. Each one has a matching measurement in the benchmark report (section 10), and the report, not this section, is the source of truth once it exists.

### 7.1 Workload assumptions

| Parameter | Planning value | Reason |
| --- | --- | --- |
| Corpus | English Wikipedia plain-text extract | Public, large, has natural term-frequency skew |
| Documents | 1M (headline run), 5M (scale run), 10M (stretch) | 1M fits one laptop shard; 5M and 10M need several shards |
| Average document | About 5 KB raw text, roughly 700 tokens after analysis | Typical for article bodies |
| Raw corpus size | About 5 GB at 1M documents | 1M x 5 KB |
| Index size | 25 to 35 percent of raw text with positions; the hard limit is 1.5x Lucene's size on the same corpus | Delta plus variable-byte compression |
| Query mix | 70 percent one to three terms, 20 percent phrase, 10 percent boolean or filtered | Approximates web-style short queries |
| Query terms | Sampled by frequency from a public query log if one is licensed, otherwise generated from the corpus with the same skew | Keeps posting-list lengths realistic |
| Write rate during mixed tests | 100 to 500 documents per second | Enough to force flushes and merges while querying |

### 7.2 Capacity model for one shard

Query cost is dominated by how many postings are read and scored. For a query with terms t1..tn, the work is roughly the sum of their posting-list lengths. Dynamic pruning lowers the number of postings scored but not the number of lists opened.

| Quantity | Estimate | How it is validated |
| --- | --- | --- |
| Index on disk at 1M documents | 1.2 to 1.8 GB | Measured after the final merge |
| Working set that must stay in the page cache for the p99 target | Dictionary plus the posting lists of the 10,000 most-queried terms, about 300 to 600 MB | Run with the cache cold and warm; report both |
| Heap needed | 512 MB to 1 GB at 1M documents (dictionary, skip data, buffers) | Run under a fixed heap limit and watch for pressure |
| Single-term query on a rare term | Under 1 ms of engine time | Micro-benchmark |
| Single-term query on a very common term, without pruning | 10 to 30 ms (scans millions of postings) | Reported next to the pruned figure |
| Mixed query, with pruning | p50 about 3 to 8 ms, p99 under 50 ms on 1M documents | This is the success metric from section 2 |
| Throughput on one shard with 8 cores | A few hundred to about 1,500 queries per second | Closed-loop and open-loop load tests |

### 7.3 Scaling dimensions

| Dimension | How Sift scales it | Limit and what is reported |
| --- | --- | --- |
| Corpus size | Add shards; each holds a fixed fraction of the documents | Shard count is fixed at index creation (6.6), so the default of 8 shards allows growth to 8 nodes. Beyond that needs a reindex |
| Query latency | Shards work in parallel, so latency tracks the slowest shard plus the merge | Tail latency rises with shard count (more chances for one slow shard); reported as p99 against shard count |
| Query throughput | Add replicas; the broker spreads reads across in-sync copies | Each replica adds roughly one shard's worth of read capacity; writes do not speed up |
| Write throughput | Add shards (each primary takes a fraction of writes) | Bound by log sync policy and merge bandwidth; reported as documents per second per shard and total |
| Availability | Replication factor 2 tolerates one failure per shard | Two simultaneous failures of the same shard make it unavailable; documented |

### 7.4 Scale-out experiment design

The scale-out efficiency metric from section 2 is defined here. Run the same total corpus at 1, 2 and 4 shards on one machine (each shard server limited to an equal share of cores and heap so the comparison is fair), drive it with an open-loop load generator at a fixed arrival rate, and record sustained throughput at the point where p99 first exceeds 50 ms.

- Efficiency at N shards is throughput at N divided by (N times throughput at 1).
- The target is 0.7 or better from 1 to 4 shards. A result below that is still published, with the profile showing where the time went (merge cost, broker fan-out, garbage collection or network serialisation).
- A caveat is written into the report: all shards share one machine's memory bandwidth and disk, so this measures the software's overhead, not true multi-machine scaling. A free-tier multi-VM run is attempted only if credits allow (section 12).

### 7.5 Hot spots and skew

| Hot spot | Cause | Mitigation in scope | Out of scope |
| --- | --- | --- | --- |
| Hot shard on writes | Hash of document ID is even, so unlikely | Per-shard write metrics exposed (8.6) | Dynamic shard splitting |
| Hot term | A very common term (for example a common noun) has a posting list in millions of entries on every shard | Stop words, dynamic pruning, skip pointers, caching of decoded blocks | Term-level result caching |
| Hot query | A popular query repeated many times | Optional small result cache keyed by query, shard epoch and refresh generation | Cache warming and distributed cache |
| Slow shard (straggler) | Garbage collection pause, merge, cold cache | Per-shard timeout, retry on another replica, hedged request after the shard's p95 latency | Adaptive replica selection |
| Merge storm | Many segments reach the same tier at once | Merge scheduler limit on concurrent merges and on merge I/O rate | Priority-based merge scheduling |

### 7.6 What breaks at 10x and 100x

The point of this table is that the design has known limits and that the author can name them. It is a talking point in interviews as much as a planning tool.

| Scale | First thing to break | Why | What a production system would change |
| --- | --- | --- | --- |
| 10x (10M documents, 8 shards, 4 nodes) | Merge bandwidth and write amplification | Large merges compete with queries for disk and page cache | Throttle merges; use tiered policy with larger max-segment size; separate disks |
| 10x | Global statistics phase | Extra round trip on every query | Cache the statistics at the broker and refresh them periodically instead of per query |
| 10x | Broker merge cost | Merging K results from many shards is cheap but serialising them is not | Binary protocol instead of JSON |
| 100x (about 100M documents, many nodes) | Fixed shard count | Shards grow too large to rebuild or move quickly | Many small shards per node with consistent placement, or splitting shards online |
| 100x | Single controller | One process holds the routing table and failure detection | Replace with a Raft group (or a managed coordination service) |
| 100x | Per-query fan-out to every shard | Tail latency and total work per query grow with shard count | Two-level index (tier-one documents first), selective shard routing, or term-partitioned indexes for the head of the query distribution |
| 100x | Single-region synchronous replication | Cross-region latency | Asynchronous cross-region replicas with explicit staleness bounds |

## 8. Non-functional requirements

Each requirement has an ID (NFR-area-number), a measurable target and the way it is verified. Targets marked "report" are measured and published whatever the result; targets marked "gate" fail the build or block the release if missed.

### 8.1 Performance

| ID | Requirement | Target | Check | Type |
| --- | --- | --- | --- | --- |
| NFR-PERF-1 | Query latency, single shard, 1M documents, mixed query set | p50 at most 10 ms, p99 at most 50 ms | Open-loop load test at 50 percent of peak throughput | Gate for R2 |
| NFR-PERF-2 | Query throughput versus Lucene on the same corpus, hardware and query set | At least 50 percent | Same harness runs both engines | Report |
| NFR-PERF-3 | Indexing throughput, single shard | At least 5,000 documents per second sustained during bulk load | Bulk load of the 1M corpus | Report |
| NFR-PERF-4 | Refresh latency (write acknowledged to searchable) | At most 2 seconds at the default refresh interval | Timestamped write-then-search probe | Gate for R1 |
| NFR-PERF-5 | Broker overhead | Added p50 latency at most 5 ms over the slowest shard | Compare broker latency with shard latency in traces | Report |
| NFR-PERF-6 | Index size versus Lucene | At most 1.5x | Same corpus, same fields | Gate for R2 |
| NFR-PERF-7 | Start-up time on a clean shutdown | At most 5 seconds for a 1M-document shard | Timed restart | Report |

### 8.2 Durability and consistency

| ID | Requirement | Target | Check |
| --- | --- | --- | --- |
| NFR-DUR-1 | No acknowledged write is lost across a process kill or power-style crash (kill -9, and sudden loss of un-synced file data simulated by the test file system layer) | 0 losses in 100 kill trials per release | Crash-test harness (section 11) |
| NFR-DUR-2 | A write acknowledged under the "synced" policy survives loss of the primary when a replica is in sync | 0 losses in 50 primary-kill trials | Failure-injection suite |
| NFR-DUR-3 | The index is never left in a state that fails to open after a crash at any point in flush, merge or manifest update | 100 percent of 500 injected crash points recover | Fault-injection at every file operation |
| NFR-DUR-4 | Corruption is detected, never silently served | Every file read verifies its checksum; corrupted segments are quarantined and reported | Bit-flip tests |
| NFR-CON-1 | Read-your-writes on the same shard after an explicit refresh call | Always | Property test |
| NFR-CON-2 | A query sees one consistent snapshot of a shard (no half-applied flush or merge) | Always | Concurrent query-during-merge test |
| NFR-CON-3 | Documented consistency model across shards | Per-shard snapshot isolation; a query may see different refresh generations on different shards | Stated in the API documentation; tested to confirm that this is the only anomaly |

### 8.3 Availability and recovery

| ID | Requirement | Target |
| --- | --- | --- |
| NFR-AVL-1 | One shard-server failure with replication factor 2 | Error rate under 1 percent of queries during the event, full recovery in at most 15 seconds |
| NFR-AVL-2 | Broker failure | No data impact; clients retry; no state lost |
| NFR-AVL-3 | Recovery of one shard from its log and manifest after a crash | At most 10 seconds for a 1M-document shard |
| NFR-AVL-4 | A shard with no live copy | The broker returns partial results marked as partial, never an error for the whole query, unless the caller asks for strict mode |
| NFR-AVL-5 | Controller outage | Reads and writes continue on the last known routing; promotions pause; the dashboard shows the condition |
| NFR-AVL-6 | Graceful shutdown | In-flight queries finish, writes are flushed, the node leaves the in-sync set cleanly |

### 8.4 Security

Sift is a portfolio system, not a hardened product, but it is built with the basics a reviewer will ask about.

| ID | Requirement |
| --- | --- |
| NFR-SEC-1 | All write and admin endpoints need a bearer token; the public demo has a separate read-only token and a rate limit per client |
| NFR-SEC-2 | Request size limits (body, query length, number of terms, page depth) prevent resource exhaustion; each limit returns a clear error |
| NFR-SEC-3 | A query timeout and a per-query memory bound stop pathological queries (for example a very long boolean expression) from taking down a shard |
| NFR-SEC-4 | Internal shard-to-shard and broker-to-shard endpoints are not reachable from the public network; on the public demo only the broker is exposed |
| NFR-SEC-5 | Secrets come from environment variables, never from the repository; the build fails if a secret scanner finds one |
| NFR-SEC-6 | Dependencies are scanned in CI; the engine has no third-party runtime dependency beyond the JDK, which keeps its supply chain small |
| NFR-SEC-7 | Input is treated as untrusted: the parser never executes input, and logs escape user-supplied text |
| NFR-SEC-8 | Non-goal: encryption at rest, multi-tenant isolation and fine-grained authorisation. Stated plainly so the scope is honest |

### 8.5 Maintainability and quality

| ID | Requirement | Target |
| --- | --- | --- |
| NFR-MNT-1 | Test coverage on the engine module | At least 80 percent line coverage, with the index-format and recovery code at 90 percent |
| NFR-MNT-2 | Static analysis and formatting | Build fails on formatter violations and on analyser errors |
| NFR-MNT-3 | Module boundaries | The engine module has no dependency on Spring or on the network layer; checked by an architecture test |
| NFR-MNT-4 | Reproducibility | A clean checkout builds and runs the test suite with one command; the benchmark report is reproducible with one command from a pinned corpus hash |
| NFR-MNT-5 | Documentation | A design document, an on-disk format specification, an operations runbook and an architecture decision record for each decision in 6.6 |
| NFR-MNT-6 | Compatibility | The on-disk format carries a version number; a newer reader rejects an unknown version with a clear message |

### 8.6 Observability

Every process exposes a metrics endpoint in the Prometheus text format and writes structured JSON logs with a request ID that follows a query from the broker to every shard it touched.

| Group | Metrics |
| --- | --- |
| Query | Request count, error count, timeouts and partial results; latency histograms for broker end-to-end, per-shard query phase and fetch phase; postings scored per query; documents returned |
| Indexing | Documents indexed, bytes indexed, write-ahead log append and sync latency, buffer size, refresh duration, flush size |
| Segments and merges | Segment count per shard, size distribution, merges running and queued, merge duration, merge bytes read and written (write amplification), deletion ratio |
| Storage | Disk used, page-cache hit ratio if measurable, open file count, checksum failures |
| JVM | Heap used and committed, garbage-collection pause time and count, thread counts |
| Cluster | Heartbeat age per node, routing epoch, in-sync replica count per shard, replication lag in sequence numbers, promotions, retries and hedged requests |

Alerts are written as rules in the repository even though no pager is connected: shard unavailable, p99 above 100 ms for five minutes, replication lag above a threshold, merge backlog, disk above 80 percent.

### 8.7 Compatibility and portability

- **Runtime:** Java 21 or later, on Linux, macOS and Windows.
- **Distribution:** a single runnable archive and a container image; no external database or message broker required.
- **API:** versioned under a path prefix, so a later incompatible change would be a new prefix, not a silent break.

## 9. Data model and on-disk formats

This section specifies what is stored and how, in words and tables. The exact byte layouts live in a separate format specification in the repository (NFR-MNT-5); here the goal is to fix the design decisions so that the build and the tests have a clear target.

### 9.1 Logical data model

| Concept | Description |
| --- | --- |
| Index | A named collection with a schema, a shard count, a replication factor and an analyzer configuration. Created once; the shard count cannot change afterwards |
| Document | A set of named fields plus an external ID (a string chosen by the client). Putting a document with an existing ID replaces the old version |
| Field | Has a name and a type: text (analysed and searchable), keyword (stored and matched exactly, usable for filters), number (range filters, optional sorting) and stored-only (returned but not searchable) |
| Internal document ID | A 32-bit number, unique within one segment, assigned in order of arrival. It is never exposed outside the engine and never reused within a segment |
| Global reference | Shard number, segment number and internal ID. Used by the broker between the query and fetch phases |
| Sequence number | A 64-bit counter per shard, increased by one for every write record; orders the log and decides which replica is most up to date |
| Term | A token produced by the analyser, together with its field |
| Posting | For one term and one document: the document ID, the term frequency and, for text fields, the list of positions |

### 9.2 Directory layout of one shard

| Item | Purpose |
| --- | --- |
| Lock file | Held by the owning process; stops two processes opening the same shard |
| Manifest files (a numbered series, newest wins) | The list of live segments, their deletion-bitmap versions, the highest sequence number covered, the index schema version and the format version |
| Segment directories | One per segment, each holding the files described in 9.4 |
| Write-ahead log files | A series of numbered log files; old ones are removed once every record in them is covered by flushed segments |
| Temporary directory | Files being written; a rename into place makes them live. Anything found here at start-up is deleted |
| Quarantine directory | Segments that failed a checksum, kept for inspection and never read |

### 9.3 Write-ahead log record format

The log is a sequence of records. Each record carries a length, a type, a sequence number, a payload and a checksum over all of them.

| Record type | Payload |
| --- | --- |
| Put | External ID and the field values of the document |
| Delete | External ID |
| Schema change marker | New schema version (used only if schema changes are implemented) |
| Checkpoint | Highest sequence number covered by the current manifest |

- **Torn writes:** if the last record in the newest log file has a bad length or checksum, it was not acknowledged, so recovery truncates the log at that point. A bad record in the middle of the log, followed by valid records, is treated as corruption and stops start-up with a clear error.
- **Sync policy:** the default syncs the log before acknowledging; a relaxed option syncs on an interval and is documented as able to lose the last interval of writes.
- **Replay:** recovery replays every record after the manifest's covered sequence number into the buffer, in order.

### 9.4 Segment files

Each segment is a small set of files, each starting with a header (magic number, format version) and ending with a footer (checksum of the file).

| File | Contents | Key design points |
| --- | --- | --- |
| Term dictionary | Sorted terms per field, each with its document frequency, total term frequency, and offsets into the postings and positions files | Front-coded blocks with a sparse index of block start terms held in memory; a lookup is one binary search over the sparse index, then a scan inside one block |
| Postings | For each term, a sequence of blocks of 128 document IDs and frequencies | Document IDs stored as gaps and compressed with variable-byte; each block has a skip entry holding its last document ID and its maximum possible score for pruning |
| Positions | For each posting, the positions of the term in the document | Gap-encoded; read only for phrase and proximity queries, so it is kept in a separate file to keep ordinary queries fast |
| Stored fields | The original field values for result display | Grouped in compressed blocks of several documents; a small offset table finds the block for an internal ID |
| Field norms | One byte per document and field holding the quantised field length | Used by the BM25 length normalisation; small and read sequentially during scoring |
| Numeric and keyword doc values | A column of values per field, indexed by internal ID | Used for filters and for sorting; avoids loading stored fields |
| ID map | External ID to internal ID within the segment | Lets a delete or replace find the old version quickly; a per-segment bloom filter avoids lookups in segments that cannot contain the ID |
| Deletion bitmap | A bitmap of deleted internal IDs, written as a new versioned file whenever deletions change | Separate from the segment so that the segment stays immutable; referenced by the manifest |
| Segment info | Document count, deleted count, field list, smallest and largest sequence number, creation time and the merge generation | Used by the merge policy and for debugging |

### 9.5 Manifest and atomic updates

The manifest is the single source of truth for what is live. It is replaced, never edited: write the new manifest to a temporary file, sync it, rename it to the next number, then sync the directory. After the rename, the new set of segments is live; before it, the old set is live. There is no state in between, which is what makes flush, merge and deletion updates crash-safe.

| Step in a flush or merge | State on disk if the process dies here | Recovery action |
| --- | --- | --- |
| New segment files being written | Partial files in the temporary directory | Delete them; replay the log |
| New segment files synced, not yet referenced | Complete but unreferenced segment | Delete it as an orphan (or reuse it if its sequence range is complete and newer than the manifest) |
| New manifest written but not renamed | Temporary manifest | Delete it; the old manifest is still valid |
| New manifest renamed, directory not yet synced | Either manifest may be visible after power loss | Both are valid, so the one that is visible is used; the log is not truncated until the directory sync completes |
| Manifest updated, old segments not yet deleted | Old segment files still present | Delete as orphans on start-up |

### 9.6 In-memory structures

| Structure | Purpose |
| --- | --- |
| Write buffer | A map from term to a growing posting list, plus the stored fields of buffered documents; frozen and written out as a segment at refresh |
| Segment readers | One per live segment, memory-mapped files plus the sparse dictionary index and the deletion bitmap |
| Searcher snapshot | An immutable list of segment readers (each with its deletion bitmap version) that a query holds from start to finish; reference-counted so files are released when the last holder finishes |
| Result heap | A bounded min-heap of K entries per query per shard, ordered by score then by a deterministic tie-break |
| Decoded-block cache | A bounded cache of decompressed posting blocks for hot terms, with size reported in metrics |

### 9.7 Wire formats

- **Public API:** JSON over HTTP, with the request and response shapes from section 5 (API group).
- **Internal calls:** JSON over HTTP in the first release; the query-phase response carries only global references, scores and the shard's elapsed time. A binary protocol is a stretch item.
- **Replication stream:** a batch of log records with their sequence numbers, plus the primary's epoch and its highest synced sequence number so the replica can confirm it is not behind.
- **Format evolution:** every file and every message carries a version. Readers reject versions they do not know; a migration tool for older indexes is not in scope.

### 9.8 Invariants the format must preserve

These are checked by the property tests in section 11.

1. Within a posting list, document IDs strictly increase.
2. The sum of the block counts equals the term's document frequency stored in the dictionary.
3. Every document in a segment has exactly one entry in the field-norms file for each text field.
4. A segment's file checksums match, and its smallest and largest sequence numbers are inside the manifest's covered range.
5. A document's external ID appears live in at most one segment at any snapshot (older versions are masked by deletions).
6. The manifest's covered sequence number is never greater than the highest sequence number durably in the log or a flushed segment.
7. Merging a set of segments and then searching returns exactly the results of searching the originals with the deletions applied.

## 10. Evaluation and benchmarking plan

The benchmark report is a deliverable, not an afterthought. Its job is to give every number on the resume a source that anyone can reproduce. The principle is to compare against a trusted engine on the same data and hardware, publish negative results, and never report a number that the harness did not produce.

### 10.1 Datasets

| Dataset | Use | Size | Notes |
| --- | --- | --- | --- |
| Small fixture corpus (hand-built) | Unit and property tests, golden-file tests | Under 1,000 documents | Checked into the repository; covers Unicode, empty fields, very long documents, repeated terms |
| English Wikipedia plain-text extract, 100k sample | Development and relevance checks | 100,000 documents | Fast enough to rebuild many times a day |
| English Wikipedia plain-text extract, 1M | Headline latency, throughput and size numbers | 1,000,000 documents | Pinned by dump date and file hash so that anyone gets the same corpus |
| English Wikipedia plain-text extract, 5M to 10M | Scale-out run | 5,000,000 to 10,000,000 documents | Run only if disk and time allow; reported as a stretch result |
| A public relevance test collection with judged queries | Cross-check of the hand-labelled set | Small | Used only if the licence permits redistribution of results; otherwise referenced, not bundled |

The corpus licence (Wikipedia text is under a share-alike licence) is recorded in the repository; the project publishes numbers and scripts, not a redistributed copy of the corpus.

### 10.2 Baseline: Lucene

Apache Lucene is the reference engine, because it is the engine behind most production Java search systems and an interviewer will recognise it. The harness builds a Lucene index on the same corpus with the same analysis settings (same tokenisation, same stop list, same stemming behaviour as closely as possible) and runs the same queries.

- **Fairness rules:** same machine, same JVM version and heap, same page-cache state (cold and warm runs both reported), same number of query threads, results verified to be equivalent before timing starts.
- **Analyser differences:** where Sift's from-scratch stemmer differs from Lucene's, the report lists the differing words and measures how much of the nDCG difference they explain.
- **What is not claimed:** Sift is not claimed to beat Lucene. The claim is that it reaches a stated fraction of Lucene's speed and relevance with a far smaller code base, and the report shows exactly where the gap is.

### 10.3 Relevance evaluation

| Item | Plan |
| --- | --- |
| Query set | At least 50 hand-labelled queries drawn from three types: navigational (looking for one known page), informational (a topic with several good pages) and long-tail (rare terms or phrases) |
| Judgments | Each query has up to 20 candidate documents, graded 0 to 3 by the author (not relevant, somewhat, relevant, ideal). Candidates are the union of the top results from Sift, Lucene and one other ranking variant, so the pool is not biased toward one engine |
| Metric | nDCG@10 per query and mean; precision@10 and mean reciprocal rank as secondary metrics |
| Significance | A paired comparison across queries with a confidence interval, so that a 1 percent difference is not presented as a win or a loss when it is noise |
| Success threshold | Mean nDCG@10 within 2 percent of Lucene (section 2) |
| Ablations | Report nDCG with and without stemming, with and without stop words, with per-shard versus global statistics, and with different BM25 parameters; each is a short table and a sentence |
| Honest limits | Fifty queries judged by one person is a small, biased sample. The report says so and states how the judgments were made |

### 10.4 Performance benchmarks

| Benchmark | What it measures | Method |
| --- | --- | --- |
| Indexing | Documents per second, bytes per second, index size, peak memory, write amplification | Bulk load of the pinned corpus into an empty index, with and without merges running at full speed |
| Single-shard query latency | p50, p90, p99 and p99.9 for each query type | Open-loop load at fixed arrival rates from 10 to 100 percent of measured peak; warm-up phase discarded; each rate held long enough to give at least 10,000 samples |
| Peak throughput | Queries per second where p99 crosses the target | Step the rate up until p99 exceeds 50 ms |
| Mixed read and write | Query latency while indexing at 100 to 500 documents per second | Measures the effect of refreshes and merges on tail latency |
| Pruning effect | Postings scored and latency with and without dynamic pruning | Same queries, toggle the feature, verify identical top-K results |
| Compression effect | Index size and decode time with and without compression | Toggle the codec |
| Scale-out | Throughput and p99 at 1, 2, 4 shards | Design in 7.4 |
| Replication cost | Write latency with replication factor 1 versus 2 | Same load |
| Failure impact | Latency and error rate during a node kill and recovery | Failure-injection scenario with the load generator running (section 11) |

### 10.5 Methodology rules

1. Use an open-loop load generator that sends requests on a schedule regardless of responses. A closed-loop generator that waits for each reply hides queuing and underestimates tail latency (coordinated omission). A closed-loop test is also run, but it is labelled as such.
2. Record the full latency distribution with a high-resolution histogram, not just averages.
3. Run each configuration at least five times; report the median run and the spread.
4. Record the environment automatically: processor model, core count, memory, operating system, JVM version and flags, disk type, git commit of Sift and of the harness, corpus hash.
5. Disclose when the machine is a laptop, and keep other workloads off it during runs. Control for thermal throttling by checking that clock speeds stay flat during a run.
6. Separate startup, warm-up and steady-state phases in every result.
7. Verify correctness before timing: the harness fails the run if Sift's results differ from the expected results on a verification query set.

### 10.6 The report

One command builds the index, runs every benchmark, and produces a self-contained report. Its structure:

| Part | Content |
| --- | --- |
| Summary | A single table of headline numbers against the success targets in section 2, each with a pass or miss mark |
| Method | Hardware, software, corpus, query sets and rules from 10.5 |
| Relevance | nDCG tables, per-query-type breakdown and ablations |
| Performance | Latency-versus-load curves, throughput, index size, indexing speed, pruning and compression effects |
| Scale-out | Efficiency curve and a profile of where time goes |
| Reliability | Crash-test and failure-injection results with trial counts |
| Misses and surprises | Every target that was missed, and what was learned. This part is what makes the rest credible |
| Reproduction | The exact commands, expected run time and expected disk use |

The report is generated from raw result files that are kept in the repository, so a reviewer can regenerate the charts. A short version with the headline table and two charts is placed at the top of the README.

### 10.7 Continuous benchmark checks

A reduced benchmark (100k documents, a few minutes) runs in continuous integration on every merge to the main branch and compares against the last recorded result. A regression of more than 15 percent in latency or index size fails the check with a clear message. CI machines are noisy, so this is a smoke alarm for large regressions, and the full benchmark remains a local, manual step before each release.

## 11. Reliability and test strategy

The claim "no acknowledged write is lost" is only worth making if it is tested hard enough to fail. This section defines how Sift tries to break itself. Every test below has a place in the release gates in section 4.

### 11.1 Test layers

| Layer | What it covers | Examples | Runs |
| --- | --- | --- | --- |
| Unit tests | Single classes and functions | Tokeniser edge cases, stemmer against a word list, variable-byte codec round trip, BM25 arithmetic against hand-computed values, heap tie-breaking | Every commit |
| Property-based tests | Invariants over generated inputs | Encode-then-decode returns the input; merge-then-search equals search-then-combine; posting lists stay sorted; the query planner's rewrites do not change results | Every commit (fixed seed) and nightly (random seed) |
| Differential tests | Sift against a reference | Same corpus and query: results compared with Lucene and with a deliberately naive linear-scan implementation written for testing only | Every merge to main |
| Golden-file tests | Stable outputs | Analyser output for a fixed set of strings, API error bodies, on-disk file headers | Every commit |
| Integration tests | Several components over real files | Start an engine in a temporary directory, index, flush, merge, restart, query | Every commit |
| Cluster tests | Brokers and shards as real processes | Three-node cluster, bulk load, query, shard move | Every merge to main |
| Crash tests | Process death at controlled points | Section 11.3 | Nightly and before each release |
| Failure-injection tests | Network and node faults | Section 11.4 | Nightly and before each release |
| Load and soak tests | Behaviour over time | Four hours at moderate load with writes, checking for memory growth, file-handle leaks and latency drift | Before R2 and R3 |
| Fuzz tests | Hostile input | Malformed query strings, random bytes in the request body, corrupted files | Nightly with a time budget |

### 11.2 Correctness oracle

A small, deliberately slow reference engine is written for tests only. It stores documents in a list, tokenises with the same analyser and scores with a direct BM25 computation over every document. For any generated corpus and query, the real engine's top results must equal the oracle's (same documents, same order, scores within a small tolerance). This catches bugs in compression, skipping, pruning, merging and sharding because they must all agree with the brute-force answer.

### 11.3 Crash-consistency testing

The crash tests target the claims in NFR-DUR-1 and NFR-DUR-3.

| Technique | How it works | What it proves |
| --- | --- | --- |
| Process kill during load | A driver sends writes and records which were acknowledged; at a random moment the engine process is killed with a hard signal; it is restarted; every acknowledged write is searched for | No acknowledged write is lost on a process crash. 100 trials per release |
| Injected file-system faults | The engine writes through a thin file-system layer that can be told to fail or stop at the Nth operation (write, sync, rename, delete). The test enumerates every operation in a flush, a merge and a manifest swap and crashes at each one in turn | Recovery works from every possible interruption point (500 or more injected points) |
| Lost-unsynced-data simulation | The same layer remembers which data was synced; on a simulated crash it discards everything not synced, and optionally keeps a random prefix of the last write | Behaviour on power loss, including torn writes, matches the guarantees in section 9 |
| Bit-flip tests | Flip bytes in each file type and open the index | Corruption is detected by a checksum and reported; the engine never returns wrong results silently |
| Disk-full tests | Fill the disk during flush and merge | The engine reports an error, stays readable and recovers when space returns |
| Restart storms | Kill and restart repeatedly during recovery itself | Recovery is idempotent |

The fault-injecting file-system layer is part of the engine's design from the first milestone, not retrofitted: all file access goes through one interface so that tests can substitute the faulty version.

### 11.4 Distributed failure-injection matrix

Each scenario runs with the load generator active and states what must hold.

| # | Fault | Expected behaviour | Pass condition |
| --- | --- | --- | --- |
| F1 | Kill one replica | Reads continue from the other copy; replica rejoins and catches up | Error rate under 1 percent; replica converges to the primary's sequence number |
| F2 | Kill a primary | Controller promotes the most up-to-date replica; the epoch increases; writes resume | Zero lost acknowledged writes; recovery in at most 15 seconds |
| F3 | Kill the primary and then restart it after promotion | Old primary is fenced by the epoch and rejoins as a replica after resynchronising | No divergent data; no writes accepted by the old primary |
| F4 | Partition the primary from the controller but not from clients | Controller promotes a replica; the old primary, on seeing a newer epoch, refuses writes | No split-brain: at most one primary accepts writes at any time |
| F5 | Slow a shard (injected delay of 500 ms) | Broker times out or hedges to the other copy | p99 stays under the partial-result budget; the slow copy is reported |
| F6 | Drop a percentage of replication messages | Primary retries; replica detects gaps by sequence number and requests missing records | No gaps in the replica's log after recovery |
| F7 | Kill a shard with no replica | Queries return partial results flagged as partial; writes to that shard fail with a clear error | No hang; no wrong results presented as complete |
| F8 | Kill the controller | Reads and writes continue; no promotion happens until it returns | Behaviour matches NFR-AVL-5 |
| F9 | Kill a broker | Other brokers serve; clients retry | No state lost |
| F10 | Add a node and move a shard during load | Shard copy completes; routing switches at a new epoch | No missing or duplicated documents in results after the move |
| F11 | Pause a process for 10 seconds (simulates a long garbage-collection pause) | Heartbeats lapse and a replica may be promoted; the paused primary, when resumed, is fenced | No lost acknowledged writes |
| F12 | Clock skew between nodes | System does not depend on synchronised clocks for correctness | No change in behaviour; timeouts use local monotonic time |

A test harness starts the processes locally, injects faults by signal and by a controllable proxy placed between nodes, and checks the pass condition automatically. Results go into the benchmark report with the trial counts.

### 11.5 Concurrency testing

- **Queries during merges:** a stress test runs thousands of queries while merges and flushes happen, and checks each query against the oracle over the snapshot it saw.
- **Reference counting:** a test ensures that a segment's files are deleted only after its last reader closes, and that no reader ever sees a deleted file.
- **Thread-safety review:** shared mutable state is listed in the design document with the lock or the reason it needs none; a race detector for Java (a stress tool that randomises thread scheduling) runs on the concurrency tests where available.
- **Deadlock and leak checks:** the soak test watches thread counts, open files and memory over four hours.

### 11.6 Invariants checked continuously

A debug mode (always on in tests, optional in production) verifies the invariants in 9.8 after every flush and merge, and an offline command checks a whole index. If an invariant fails, the process stops with a clear message, because a loud failure is better than quietly wrong results.

### 11.7 Quality gates and coverage

| Gate | Threshold |
| --- | --- |
| Line coverage on the engine module | 80 percent overall, 90 percent for recovery and format code |
| Mutation testing on the codec, scoring and recovery packages | Report the score; target at least 70 percent of mutants killed (stretch) |
| Zero known data-loss or corruption bugs open at release | Required |
| Crash and failure-injection suites green on the release commit | Required |
| Benchmark smoke check within 15 percent of the last recorded result | Required |

### 11.8 Defect handling

Every bug found by a crash, fuzz or property test is turned into a permanent regression test with the failing seed or input saved. A short "bugs found by the tests" log is kept in the repository and summarised in the report; it is honest evidence that the tests have teeth, and it is useful interview material (what failed, why, and how the test found it).

## 12. Deployment, hosting and operations on free tiers

The budget is zero and there is no always-on laptop, so hosting is split in two. **Benchmarks run locally**, where the hardware is known and recorded, because free tiers are too small and too noisy to produce credible numbers. **A public demo runs on free services**, so that a recruiter can click a link and search without installing anything. The demo is honest about being a small deployment; it proves the system runs, while the report proves how well.

Free-tier limits change often. The figures below were gathered during planning and must be re-checked in week 1 and again before R2; the plan is written so that no single provider is a hard dependency.

### 12.1 Hosting options

| Option | What it offers (as researched) | Fit | Role in the plan |
| --- | --- | --- | --- |
| Render free web service | One small container (512 MB memory), sleeps after about 15 minutes idle, wakes on the next request, ephemeral disk | Fits a one-process demo with a small index; cold starts are the main cost | Primary host for the public demo |
| Cloudflare R2 | Object storage with a free allowance of about 10 GB and no charge for outbound transfer | Good for storing index snapshots | Holds the demo index snapshot that the demo downloads on start |
| Neon free Postgres | Small serverless Postgres | Not needed by the engine | Optional: demo analytics and a feedback table only |
| Oracle Cloud Always Free | A small always-on virtual machine (the allowance has been reduced over time; verify the current size) | Would allow a real three-process cluster demo, but sign-up can fail and capacity is not guaranteed | Backup option for a cluster demo; not relied on |
| AWS free plan | Credits for a limited period | Good for a short multi-machine scale-out run, then shut down | One optional, time-boxed run for the scale-out experiment; budget alerts and a hard stop set first |
| GitHub | Repository, Actions for continuous integration, Releases, Pages, container registry | Fits | Source, CI, release archives, container image and the report site |

### 12.2 Demo architecture

- **Shape:** one container running a broker and two shard processes (a primary and no replica) so that scatter-gather is real, even if replication is not shown in the free demo. The three-node cluster with failure injection is shown by a recorded demonstration and by the reproducible script, not by the free host.
- **Corpus:** a 100,000-article subset, about 150 to 250 MB of index, with the JVM limited to a heap that leaves room for the page cache inside 512 MB. If memory proves too tight, the demo drops to 50,000 articles and says so.
- **State:** the container's disk is ephemeral. On start the demo downloads the pinned index snapshot from object storage, verifies its checksums, and then serves. Nothing written to the demo's disk is expected to survive.
- **Writes:** disabled on the public endpoint; the demo token is read-only. A separate "try indexing" sandbox lets a visitor index a few documents into a throwaway in-memory index per session, with strict size limits.
- **Cold start:** the first request after sleeping takes longer. The plan is a start-up path under 30 seconds (download, verify, open), a static page that loads instantly and shows a "waking the engine" state, and a note in the README. A scheduled free health-check ping is allowed only if it stays within the host's terms and does not defeat the purpose of the free tier.
- **Front end:** a single static page (hosted on GitHub Pages or Cloudflare Pages) that calls the demo API: search box, results with snippets, a panel showing the query plan, shard timings and the segments consulted, and a link to the report. The panel makes the internals visible to a reviewer in under a minute.

### 12.3 Packaging

| Artifact | Contents | Built by |
| --- | --- | --- |
| Runnable archive | Broker, shard server and command-line tools | Maven build in CI |
| Container image | The same, on a slim Java 21 runtime, running as a non-root user | CI, published to the GitHub container registry |
| Local cluster script | Starts a three-node cluster on one machine with one command | Repository script, tested in CI |
| Index snapshot | A pinned demo index with a manifest and checksums | Built by the benchmark harness, uploaded to object storage |
| Report site | The generated benchmark report | CI job that publishes to GitHub Pages on each release |

### 12.4 Continuous integration and delivery

1. On every pull request: build, run unit, property, differential and integration tests, check formatting and analysis, check coverage and scan dependencies and secrets.
2. On every merge to main: run the cluster tests and the reduced benchmark (10.7), and build the container image.
3. Nightly: run the crash tests, fuzz tests, randomised property tests and a short failure-injection set; post the result to the repository's status page.
4. On a release tag: build the archive and image, attach them to the release, run the full local benchmark (by hand), publish the report and redeploy the demo.
5. Rollback: the demo deploys a tagged image, so rolling back means redeploying the previous tag; the snapshot format is versioned so an older build refuses a newer snapshot with a clear message.

### 12.5 Operational runbook

The repository contains a short runbook with one page per situation. Writing it is part of the project because it shows operational thinking.

| Situation | Content of the page |
| --- | --- |
| Start, stop and restart a node | Safe procedure, what to expect in the logs |
| Add a node and move a shard | Steps and how to verify the move |
| A node has failed | How to confirm, what the controller does, how to bring the node back |
| Disk filling up | How to check merge backlog and old files, what to delete and what never to delete |
| Corrupt segment reported | How the quarantine works, how to restore from a replica or snapshot |
| Slow queries | Which metrics and logs to read in order |
| Restore from snapshot | Steps and expected time |

### 12.6 Cost and quota controls

- **No credit card where avoidable.** Providers that require a card are used only for the time-boxed scale-out run, with a budget alert at a low threshold and a calendar reminder to shut everything down the same day.
- **Resource caps in the demo:** request size limits, per-client rate limiting and a global request ceiling, so that a burst of traffic cannot exhaust a free quota or take the demo down.
- **Egress awareness:** index snapshots are downloaded once per cold start; the size is kept small so that wake-ups do not consume a transfer allowance.
- **Fallback if the free host disappears or changes terms:** the container image runs unchanged on any host; the demo can be moved to the backup virtual machine or replaced by the recorded walkthrough, and the README states which is current.

### 12.7 Demo-day readiness checklist

Before sharing the link on a resume or with a recruiter: the demo wakes and answers within the cold-start budget; the report link works; the README has a screenshot, the headline table and a three-line explanation; the repository has a tagged release; and the walkthrough video (section 15) plays.

## 13. Milestones and schedule

The plan has nine weeks, from Monday 2 November to Sunday 3 January, ending the day before the Tekion start date. It assumes about 25 hours a week alongside college and placement duties; if the real figure is lower, the cut order in section 4 is applied earlier rather than the deadline moved. Every week ends with a working, tagged state, so the project is presentable at any stop.

### 13.1 Planning principles

- **Correctness before speed before scale.** A slow index that is right beats a fast one that is not, and a single shard that survives crashes beats a cluster that does not.
- **Measure from week one.** The benchmark harness and the Lucene baseline start in R0, so every later change has a number next to it.
- **Learn Java by building the engine.** The first week is deliberately plain Java with a test suite, because the engine module is framework-free (6.6). Spring Boot is introduced only when the network layer begins.
- **The test harness is built with the feature.** The fault-injecting file-system layer exists before the first flush is written (11.3).
- **Buffer is scheduled.** Week 9 holds no new features.
- **Write it down as you go.** Each week produces its slice of the design document, so the final week is for polishing, not for remembering.

### 13.2 Week-by-week plan

| Week | Dates | Focus | Deliverables | Exit criteria |
| --- | --- | --- | --- | --- |
| 1 | 2 to 8 Nov | R0: in-memory engine and baseline | Maven multi-module project and CI; analyser pipeline with tokeniser, normaliser, stop words and stemmer; in-memory inverted index with positions; BM25 and top-K heap; command-line indexer and searcher; benchmark harness skeleton that loads the 100k corpus and the Lucene baseline | Search over 100k documents works from the command line; differential test against the brute-force oracle passes; first nDCG and latency numbers recorded, even if poor |
| 2 | 9 to 15 Nov | Storage foundations | Fault-injecting file-system interface; segment writer and reader with checksums; term dictionary, postings blocks and stored fields; first on-disk format specification | An index written to disk can be reopened and searched; round-trip property tests pass; a bit-flip test is detected |
| 3 | 16 to 22 Nov | Durability | Write-ahead log; write buffer and refresh into segments; manifest with atomic swap; deletion bitmaps and replace-by-ID; start-up recovery | Process-kill test: 100 trials, no acknowledged write lost; injected-fault tests cover every file operation in flush and manifest swap |
| 4 | 23 to 29 Nov | R1: single-node engine as a service | Merge policy and background merging; snapshot isolation with reference counting; Spring Boot service with the HTTP API, bulk indexing, query parser (boolean, phrase, filters), pagination and highlights; metrics endpoint | R1 tagged: one node, durable, merging, queryable over HTTP; crash and concurrency tests green; README with a first benchmark table |
| 5 | 30 Nov to 6 Dec | Performance and compression | Variable-byte compression and skip pointers; block-level maximum scores; dynamic pruning (MaxScore, then WAND if time allows); decoded-block cache; profiling pass | Results with pruning identical to results without it on the verification set; p99 on 1M documents measured against the target; index size within 1.5x of Lucene or a written explanation of the gap |
| 6 | 7 to 13 Dec | Distribution | Shard server and broker; hash routing; scatter-gather, top-K merge and query-then-fetch; per-shard timeouts and partial results; optional global statistics phase; local three-node cluster script | Three-node cluster passes the differential tests against a single shard (same results); scale-out experiment runs at 1, 2 and 4 shards |
| 7 | 14 to 20 Dec | R2: replication and failure handling | Controller with heartbeats and routing table; primary-backup replication with epochs and fencing; failure-injection harness and scenarios F1 to F12 (as many as time allows, in order of value: F1, F2, F3, F5, F7, then the rest); hedged requests | R2 tagged: F1 to F5 and F7 pass with the load generator running; no acknowledged write lost in 50 primary-kill trials; first full local benchmark run |
| 8 | 21 to 27 Dec | Demo, report and documentation | Full benchmark and report generation; relevance judgments finished and nDCG computed; deployed demo with front end and query-plan panel; design document, format specification, ADRs and runbook; stretch items only if every gate is green | Report reproducible from one command; demo wakes within the budget; documentation complete |
| 9 | 28 Dec to 3 Jan | R3: hardening and presentation | No new features. Bug fixing from nightly runs; soak test; coverage and analysis cleanup; README, screenshot and headline table; walkthrough video; resume bullets and the interview notes from section 15; final tag | R3 tagged on Sunday 3 January with every release gate in section 4 passing or a miss recorded in the report |

### 13.3 Checkpoints and decisions

| Date | Check | If behind |
| --- | --- | --- |
| Sun 8 Nov | R0 exists, benchmark harness runs, Java environment and workflow settled | Cut stemmer sophistication (use a simple suffix stripper first); keep the harness |
| Sun 22 Nov | Durability proved by the kill test | This is the most important check: spend any buffer here; do not start merging until it passes |
| Sun 29 Nov | R1 tagged | Drop the phrase and filter extensions to the minimum; ship single-node and move compression to week 6 |
| Sun 6 Dec | Compression and pruning measured | Drop WAND and keep MaxScore, or drop pruning and report its absence honestly |
| Sun 13 Dec | Cluster works with fan-out and merge | Replication descoped to a documented design plus one tested scenario (kill a replica); sharding still ships |
| Sun 20 Dec | R2 tagged | Freeze features. Everything after this date is report, demo and hardening |
| Sun 27 Dec | Report and demo complete | Cut the demo to a static recorded walkthrough; the report is the priority |
| Sun 3 Jan | R3 tagged | Ship what is green and write the rest into the "misses" section of the report |

### 13.4 Exit criteria for each release

| Release | Must be true |
| --- | --- |
| R0 (8 Nov) | Analyser, in-memory index, BM25 and command-line search work; oracle differential test passes; benchmark harness runs against Lucene on 100k documents; CI is green |
| R1 (29 Nov) | All P0 requirements marked R1 in section 5 pass their tests; zero acknowledged writes lost over 100 kill trials; recovery within the budget; HTTP API documented; coverage above 80 percent on the engine module |
| R2 (20 Dec) | Sharded cluster with broker; replication with fencing; failure scenarios as per 13.2; pruning and compression measured; scale-out experiment complete |
| R3 (3 Jan) | Report published; demo live; documentation complete; resume bullets backed by numbers from the report; release gates passing or misses recorded |

### 13.5 Scope-control rules

1. A new idea during the build goes on a parking list; nothing from the list enters a week unless something of equal size leaves it.
2. A requirement is done when its test passes and its documentation line is written, not when the code compiles.
3. If a week ends with its exit criteria unmet, the next week's first day is spent finishing it, and the cut list is consulted that evening, not later.
4. No work starts on stretch items until every P0 and P1 requirement for the current release is green.
5. From 20 December only bug fixes, the report, the demo and documentation are accepted.

### 13.6 Stretch backlog (only after R2 gates are green)

Binary internal protocol; Raft-based controller; online shard splitting; block bit-packing for faster decoding; an approximate or learned ranking feature on top of BM25 with its own evaluation; query result caching with invalidation by refresh generation; a second language analyser.

## 14. Risks, assumptions and dependencies

### 14.1 Risk register

Likelihood and impact are rated low, medium or high. The trigger is the observable sign that the risk is materialising, so it can be acted on early.

| # | Risk | Likelihood | Impact | Trigger | Mitigation | Fallback |
| --- | --- | --- | --- | --- | --- | --- |
| R-1 | Schedule: nine weeks is too short for the full scope, especially while learning Java | High | High | A weekly exit criterion missed twice in a row | Cut order in section 4; weekly checkpoints in 13.3; the engine module is framework-free so there is less to learn at once | Ship R1 plus sharding without replication, and document replication as a tested design |
| R-2 | Time lost to college, placement duties and exams | High | High | Fewer than 15 productive hours in a week | Plan at 25 hours but guard the first four weeks, which carry the durability work; do the placement-related work in fixed blocks | Move the freeze date earlier and shrink the stretch list to nothing |
| R-3 | Durability bugs surface late (the hardest class of bug) | Medium | High | Kill test shows any lost write after week 3 | Fault-injection layer built before the first flush; 22 Nov check blocks further work; oracle and invariant checks | Reduce the scope of guarantees in writing (for example, synced policy only) and keep the tests that pass |
| R-4 | Performance misses the targets, or the gap to Lucene is large | Medium | Medium | Week 5 profile shows p99 above 2x the target | Profile before optimising; pruning and compression are planned for week 5; cache decoded blocks | Publish the honest number and the profile; the targets in section 2 are goals, and the misses section of the report is a planned part of the deliverable |
| R-5 | Relevance does not match Lucene because the stemmer or analyser differs | Medium | Low | nDCG gap above 2 percent in week 1 | Ablations to isolate the cause; the Lucene stemmer behaviour is the reference for tests | Report the gap with the ablation, or use a simpler documented analyser for both |
| R-6 | The benchmark is noisy or unfair | Medium | Medium | Run-to-run spread above 10 percent | Rules in 10.5, repeated runs, recorded environment, no other load on the machine | Report medians with ranges and say so |
| R-7 | The laptop is too weak for the 1M-document run (memory, disk or heat) | Medium | Medium | Out-of-memory or thermal throttling at 1M | Start with 100k; measure the real index size early; use external storage for the corpus if needed | Headline numbers at the largest size that runs reliably, stated clearly |
| R-8 | Free tier changes, sleeps or is withdrawn | Medium | Low | Demo fails to wake or the quota is hit | Provider-neutral container; snapshot in object storage; fallback options in 12.1 | Recorded walkthrough and a one-command local run |
| R-9 | Distributed correctness bug (split brain, lost write after promotion) | Medium | High | Failure-injection run F3, F4 or F11 fails | Epoch fencing and sequence-number checks designed up front; scenarios written before the code | Descope to a single replica scenario and document the known limitation |
| R-10 | Scope creep from new ideas or from feature comparisons with real search engines | High | Medium | Parking list gets longer than the backlog | Rules in 13.5 | None needed if enforced |
| R-11 | Learning-curve cost: JVM tuning, garbage collection pauses and memory-mapped file behaviour | Medium | Medium | Latency spikes with no clear cause | Record GC logs in every benchmark; limit heap; use off-heap memory-mapped files for large structures | Report the pauses and their cause |
| R-12 | Dependency or licensing problem with the corpus or the baseline | Low | Medium | Licence unclear for a dataset | Record licences; publish numbers and scripts, not the data | Use another public corpus |
| R-13 | The project does not move interviews | Medium | High | Little response in the first applications after R3 | Resume bullets backed by numbers; a short demo video; interview notes in section 15; keep data structures and algorithms practice running in parallel (see 14.3) | None beyond continuing the standard preparation |
| R-14 | Health, power or connectivity interruptions near the end | Low | Medium | Any lost days in December | Work is committed to a remote repository daily; week 9 holds no features | Freeze early |

### 14.2 Assumptions

1. The author can commit about 25 hours a week for nine weeks.
2. A laptop with at least 16 GB of memory and a solid-state disk is available for benchmarks (to be confirmed in week 1; if it has less, the headline corpus is reduced).
3. Free tiers for source hosting, continuous integration, object storage and a small web service stay available and keep roughly their current limits.
4. The Wikipedia text extract and Lucene's open-source licence allow the planned use.
5. A single author can judge relevance for 50 queries in a consistent way over a few sittings.
6. No collaborator is available, so reviews are done by the author with checklists, and by an assistant for second-opinion reads.
7. Employment at Tekion starts on 4 January, and no work on this project is expected to continue for the employer; any later work is the author's own, and the employment agreement is checked before publishing anything after the start date.

### 14.3 Dependencies

| Dependency | Needed for | Control |
| --- | --- | --- |
| Java 21 JDK and Maven | Everything | Verified in the working environment during planning |
| Apache Lucene (test and benchmark scope only) | Baseline and differential tests | Never a runtime dependency of the engine, enforced by the architecture test |
| A property-testing library and a load-generation or histogram library | Tests and benchmarks | Small, widely used and replaceable; pinned versions |
| Spring Boot | Broker and shard servers only | Not used in the engine module |
| GitHub (repository, Actions, Pages, container registry) | Source, CI, report and image | Daily push to the remote; image and report can move to another host |
| Object storage and a small web host | Demo | See 12.1 and 12.6 |
| A public corpus | All benchmarks | Pinned by hash; a second corpus is named as an alternative |

One dependency is not technical: **data structures and algorithms preparation**. The interview data gathered during planning shows that coding rounds still decide most large-company outcomes, so this project complements that preparation and does not replace it. The schedule assumes that a fixed daily block for it continues and is not counted in the 25 hours.

### 14.4 Early warning signals

A short checklist read at the end of every Sunday: Did the weekly exit criteria pass? Is the kill test still green? Did any benchmark regress by more than 15 percent? Is the parking list growing? Are more than two requirements marked at risk? Two or more "yes" answers to the last two, or any "no" on the first two, means the cut list is consulted that evening.

## 15. Resume and interview mapping

The project exists to be defended in a room. This section turns the build into resume lines, a demo script and a bank of questions with the answers the build should make possible. Numbers in square brackets are placeholders: they are filled from the benchmark report after R3 and never before, and a line whose number was missed is rewritten to say what was actually achieved.

### 15.1 How to frame the project

Sift is presented as a **general-purpose storage and indexing engine** with a search interface, not as a search-team project. The skills it demonstrates carry to any backend, infrastructure, storage, data or platform team: durable storage, concurrency, indexing data structures, distributed coordination, failure handling, benchmarking and operations. On the resume and in conversation the emphasis is on those, with search as the domain used to exercise them.

| Audience | What to lead with |
| --- | --- |
| Backend and platform teams | Write-ahead log, crash recovery, atomic manifest, snapshot isolation, replication with fencing, observability |
| Infrastructure and storage teams | Segment merges and write amplification, compaction policy, checksums, fault injection, resource limits |
| Data and ranking teams | BM25, evaluation with nDCG against a baseline, statistical care in comparisons, dynamic pruning |
| Product-minded teams | A live demo with a query-plan panel, a reproducible report and a README a stranger can follow |

### 15.2 Resume bullets (templates)

The project entry is three to four bullets, each with a verb, a mechanism and a number.

1. Built Sift, a distributed full-text search and indexing engine in Java 21 (about \[N\] lines, no search library at runtime): inverted index with positional postings, BM25 ranking, from-scratch analysis pipeline, and tiered segment merging.
2. Reached \[X\] percent of Lucene's throughput with p99 latency of \[Y\] ms on a \[Z\]M-document Wikipedia corpus and nDCG@10 within \[W\] percent of Lucene on 50 hand-labelled queries, using delta and variable-byte compression, skip pointers and MaxScore pruning, which cut postings scored by \[P\] percent.
3. Designed crash-safe storage (write-ahead log, checksummed immutable segments, atomic manifest swap) and verified it with \[N\] injected fault points and \[M\] process-kill trials, finding \[K\] real bugs and losing zero acknowledged writes.
4. Scaled out with hash sharding, scatter-gather over \[S\] shards and primary-backup replication with epoch fencing: \[E\] scale-out efficiency from 1 to 4 shards; survived single-node failure with \[R\] percent errors and \[T\] s recovery under load. Reproducible one-command benchmark report; live demo and CI on free-tier infrastructure.

A shorter two-line version for a crowded resume keeps bullets 2 and 3. The project's one-line description in the header is: "Distributed search and storage engine in Java; crash-safe, sharded and replicated; benchmarked against Lucene."

### 15.3 The two-minute pitch

1. **What:** "I built a search and indexing engine from scratch in Java, to learn how storage engines and distributed systems behave under failure."
2. **How it is built:** "Writes go to a log, become immutable segments and are merged in the background. Queries read a snapshot, so readers never block writers. A broker fans queries out to shards and merges the top results."
3. **Proof:** "I compared it with Lucene on one million Wikipedia articles: \[X\] percent of its throughput, nDCG within \[W\] percent. I also killed it \[M\] times during writes and no acknowledged write was lost."
4. **What I learned or would change:** one honest sentence about a miss from the report (for example the cost of the global statistics phase, or where the gap to Lucene remains).

### 15.4 Deep-dive questions and what the build should let the author say

The questions are grouped by area. Each line names the answer's key points, which come from decisions already recorded in this document, so that the answers are specific and not rehearsed generalities.

| Area | Likely question | Key points of the answer |
| --- | --- | --- |
| Data structures | How does an inverted index work and why store gaps? | Term to sorted postings; gaps are small numbers that compress well with variable-byte; skip pointers let intersection jump ahead (9.4) |
| Ranking | Explain BM25 and the role of k1 and b | Term-frequency saturation and length normalisation; defaults 1.2 and 0.75; ablation results from the report (10.3) |
| Ranking | Why can per-shard statistics change results? | Inverse document frequency is computed from shard-local counts, so uneven shards score differently; the global phase fixes it at an extra round trip; measured in the report (6.6, 7.5) |
| Performance | How does dynamic pruning avoid scoring everything? | Block-level maximum scores let the engine skip documents that cannot enter the top-K; correctness is checked by comparing with the unpruned result (11.2) |
| Performance | Why is the p99 higher than the p50, and what did you do about it? | Merges, garbage collection, cold cache and the slowest shard; hedged requests and merge throttling; evidence in the latency curves |
| Storage | Why immutable segments? | No locks for readers, simple crash recovery, sequential writes; cost is merge write amplification, which is measured (6.6) |
| Storage | Walk through what happens if the process dies in the middle of a merge | The five states in 9.5 and the recovery action for each |
| Durability | What does acknowledged mean in your system? | Written to the primary log, synced per policy, and acknowledged by every in-sync replica; the relaxed policy's exposure is documented (6.2, 9.3) |
| Durability | How did you test crash safety? | Fault-injecting file-system layer enumerating every operation, process-kill trials, bit-flip tests; bugs found and their tests (11.3, 11.8) |
| Concurrency | How do readers and merges coexist? | Snapshot of segment readers, reference counting, deletion bitmaps as separate versioned files (9.6) |
| Distribution | How did you partition data and what are the downsides? | Hash of the document ID into a fixed number of shards; even spread but a fixed count; every query touches every shard (6.6) |
| Distribution | What stops two primaries accepting writes? | Epochs: promotion bumps the epoch, requests carry it, an old primary is fenced; test F4 and F11 (6.5, 11.4) |
| Distribution | Why not Raft? | Scope and time; the single controller is a documented limitation and the 100x row of 7.6 names the replacement |
| Distribution | What happens when a client retries a write? | Writes are idempotent by external ID and sequence number, so a replay replaces the same version |
| Scalability | What breaks at ten times the data? | Merge bandwidth, global statistics round trip, serialisation cost (7.6) |
| Evaluation | How do you know your benchmark is fair? | Same machine and settings, equivalence check before timing, open-loop load, repeated runs, recorded environment (10.5) |
| Evaluation | Why is the relevance set trustworthy? | It is not fully: fifty queries, one judge; pooled candidates from several engines and confidence intervals reduce bias; limits are stated (10.3) |
| Tradeoffs | What would you do differently with another month? | Replace the HTTP and JSON internal protocol, add a Raft controller, bit-packed blocks; reasons grounded in measured costs |
| Debugging | Tell me about the hardest bug | Prepared from the "bugs found by the tests" log (11.8); each entry has symptom, cause, fix and the test that now guards it |

### 15.5 Design-round material

The project is a ready-made answer to several standard system-design prompts. The author should be able to sketch each in ten minutes using the real design as a reference and say where a production system would differ.

- Design a search engine or typeahead service.
- Design a distributed key-value store or document store (the storage, replication and failover parts map directly).
- Design a log or metrics ingestion pipeline (write-ahead log, batching, compaction, retention).
- Design a rate limiter or cache (the snapshot, cache and hot-key discussion).

### 15.6 Demo script (five minutes)

| Minute | Action | Point made |
| --- | --- | --- |
| 0:00 | Open the demo; run a three-word query | It works and is fast; the panel shows the query plan, shards touched and per-shard timings |
| 1:00 | Run a phrase query and a filtered query | The positions file and doc values are used only when needed |
| 2:00 | Show the report's headline table and one latency-versus-load chart | Numbers against Lucene, including a miss |
| 3:00 | Show the recorded failure-injection run (kill a primary during load) | Recovery time, zero lost writes, the epoch change in the logs |
| 4:00 | Open the repository: the architecture diagram, the format specification and the test directory | The tests are the proof; the design is written down |
| 5:00 | Stop | Leave questions to the interviewer |

### 15.7 Application plan after R3

- Update the resume with the filled bullets and place the project above older entries; remove or shorten entries that do not support the backend and infrastructure story.
- Prepare the repository for a stranger: pinned README, tagged release, issue templates, a short contributing note and a licence.
- Write one article (a post-mortem of the most interesting bug, or the cost of per-shard statistics) and publish it with a link from the README. A single concrete article is worth more than several summaries.
- Send the repository link with applications to teams where the project is relevant, and mention one specific finding from the report in the note.
- Keep the data-structure and algorithm practice running; the project is the differentiator that earns a closer look, and the coding rounds decide the outcome.

### 15.8 Honest-claims rules

1. Every number on the resume traces to a file in the repository.
2. Anything not built is not claimed; designed-but-untested items are labelled "designed".
3. Comparisons say which engine, which version and which hardware.
4. A missed target is reported as missed, and the explanation is part of the interview answer.

## 16. Open questions, decisions log and glossary

### 16.1 Open questions

Each question has an owner (the author), a date by which it must be settled, and a default that applies if it is not.

| # | Question | Decide by | Default if undecided |
| --- | --- | --- | --- |
| Q1 | How much memory and disk does the benchmark laptop have, and does it sustain 1M documents without throttling? | Fri 6 Nov | Headline corpus of 500k documents, stated in the report |
| Q2 | Is a public query log available under a usable licence, or are queries generated from the corpus? | Sun 8 Nov | Generated from the corpus with matching frequency skew |
| Q3 | Which Wikipedia dump date is pinned? | Sun 8 Nov | The most recent complete dump available on the day |
| Q4 | Stemmer: implement the full Porter algorithm, or a simpler suffix stripper first? | Sun 8 Nov | Simple stripper in R0, full algorithm in week 2 if the differential test shows a large gap |
| Q5 | Query parser: hand-written recursive descent or a generated parser? | Sun 8 Nov | Hand-written, because the grammar is small and the error messages matter |
| Q6 | Is the default fixed shard count of 8 right for a laptop run? | Sun 29 Nov | 8 shards, with 1, 2 and 4 nodes in the experiments |
| Q7 | Does the demo host's memory allow a two-shard process, or does it fall back to a single shard? | Sun 13 Dec | Single shard in the demo; the cluster shown by recording |
| Q8 | Is the internal protocol HTTP and JSON throughout, or does the replication stream need something leaner? | Sun 13 Dec | HTTP and JSON; measure the cost and report it |
| Q9 | Which licence for the repository (permissive or copyleft)? | Sun 20 Dec | Apache 2.0 |
| Q10 | Does the employment agreement with Tekion restrict publishing personal projects or continued work on them? | Before 4 Jan | Publish before the start date; ask HR before any further work |
| Q11 | Should a second ranking signal (for example a field boost for titles) be added, or kept out to protect the clean comparison with Lucene? | Sun 6 Dec | Keep out of the headline comparison; allow as a separately reported variant |

### 16.2 Decisions log

| # | Date | Decision | Reason | Alternatives rejected |
| --- | --- | --- | --- | --- |
| D1 | Oct 2026 | The flagship project is a general-purpose search and storage engine in Java | Strong interview coverage (data structures, storage, concurrency, distribution), measurable against a trusted baseline, buildable without a budget | A Drive clone (very common among applicants), a cache server (smaller surface), a pull-request reviewer (depends on external models and has weak metrics), a system-design practice site (a product more than an engineering artifact) |
| D2 | Oct 2026 | Frame the project as a general index and storage engine, not as a search-team project | Applications should not be limited to one team | Naming search-specific teams or products on the resume |
| D3 | Oct 2026 | Engine written without a search library at runtime; Lucene used only as a baseline | Shows the internals and gives a credible comparison | Building on Lucene or an off-the-shelf search server |
| D4 | Oct 2026 | Engine in plain Java; services in Spring Boot | Fits the goal of moving to Java and Spring while keeping the core understandable | Spring throughout; a different language |
| D5 | Oct 2026 | Benchmarks run locally; a small demo runs on free hosting | Free tiers are too small and noisy for credible numbers but fine for a demo | Running benchmarks on free cloud instances; no demo at all |
| D6 | Oct 2026 | Product requirements document first, with no code written until it is complete | Asked for by the author to fix scope and the plan before building | Starting the project scaffold immediately |
| D7 | Nov 2026 | Cut order: stretch items, then automatic rebalancing, then replication, then dynamic pruning; never correctness tests, crash recovery, the Lucene baseline or the benchmark report | Protects the parts that carry the most interview value and the most credibility | Cutting tests to save time |
| D8 | Nov 2026 | Primary-backup replication with epoch fencing and a single controller, rather than Raft | Delivers the key guarantees within the schedule; limit documented | A Raft implementation (high risk for the time) |
| D9 | Nov 2026 | Document-partitioned sharding with a fixed shard count | Simple routing and even spread | Term partitioning; consistent hashing with variable shard counts |

New decisions made during the build are appended here with a date, so that the log becomes the project's architecture-decision summary.

### 16.3 Glossary

| Term | Meaning |
| --- | --- |
| Analyser | The pipeline that turns text into terms: normalise, split into tokens, lowercase, remove stop words, stem |
| BM25 | A ranking function that scores a document for a query from term frequency (with saturation), inverse document frequency and document length normalisation |
| Bloom filter | A compact structure that says "definitely not present" or "possibly present"; used to skip segments that cannot contain an ID |
| Broker | The stateless service that accepts client queries, sends them to shards and merges the answers |
| Delta encoding | Storing differences between consecutive sorted numbers instead of the numbers |
| Document frequency | The number of documents containing a term |
| Dynamic pruning | Skipping documents that cannot reach the current top-K, using upper bounds on scores (MaxScore, WAND) |
| Epoch | A number that increases whenever a shard's primary changes; used to reject requests and writes from a stale primary |
| Fencing | Making a deposed primary unable to act, typically by rejecting its requests because they carry an old epoch |
| fsync | An operating-system call that forces written data to durable storage |
| Hedged request | A second copy of a request sent to another replica after a delay, to cut tail latency |
| In-sync replica | A replica that has acknowledged every write the primary has acknowledged |
| Inverted index | A map from each term to the list of documents that contain it |
| Manifest | The file that lists which segments are live; replaced atomically |
| MaxScore, WAND | Two families of dynamic-pruning algorithms |
| nDCG@10 | Normalised discounted cumulative gain over the top ten results; a graded measure of ranking quality from 0 to 1 |
| Open-loop load | A load generator that sends requests on a fixed schedule whatever the response times, which exposes queuing |
| Postings list | The list of documents (with frequencies and positions) for one term |
| Primary and replica | The shard copy that accepts writes, and the copies that follow it |
| Query then fetch | A two-step search: get ranked references from all shards, then fetch details only for the final page |
| Refresh | Making buffered writes searchable by writing them out as a new segment |
| Segment | An immutable on-disk unit of the index, merged with others over time |
| Sequence number | A per-shard counter that orders writes |
| Skip pointer | An entry that lets a reader jump over a block of postings |
| Snapshot isolation | A query sees one fixed set of segments from start to finish, whatever happens concurrently |
| Tail latency | The slowest few percent of requests (p99, p99.9) |
| Variable-byte encoding | Writing integers in as many bytes as needed, with a bit marking the last byte |
| WAL (write-ahead log) | A log written and synced before data is acknowledged, replayed after a crash |

### 16.4 References to collect during week 1

The original BM25 and probabilistic relevance papers; Lucene's file-format and codec documentation; published descriptions of the MaxScore and WAND algorithms; an article on coordinated omission in load testing; the primary-backup replication and chain replication literature; and a standard text on information retrieval for the relevance-evaluation methods. These are listed so that design-document citations are real and checked, not recalled from memory.
