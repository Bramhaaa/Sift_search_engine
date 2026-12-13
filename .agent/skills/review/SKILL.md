---
name: review
description: Evaluate recent work or the repository for correctness, completeness, regressions, and alignment with project memory.
---

# Review Workflow

## Purpose
Evaluate the repository or recent work for correctness, completeness, consistency, and alignment with the agent’s memory.

## Steps the AI Should Execute
1. Read relevant `.agent/memory/` files and the files directly involved in the review.
2. Compare implementation against stated goals and invariants.
3. Report findings in priority order (confirmed issues vs residual risks), without modifying unrelated files.
4. Update `.agent/memory/current.md` or `decisions.md` only if durable changes are confirmed.
