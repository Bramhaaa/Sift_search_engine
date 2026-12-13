---
name: refresh
description: Re-align stale .agent/memory/ files with the actual repository state after major changes or refactors.
---

# Refresh Workflow

## Purpose
Rebuild the agent’s understanding of the repository when the project has changed enough that the existing memory may be stale.

## Steps the AI Should Execute
1. Re-read changed areas and high-level structure of the repository.
2. Compare against `.agent/memory/{overview,architecture,index,current,decisions}.md`.
3. Update only verified stale memory files while preserving session history.
4. Report briefly what changed and why.
