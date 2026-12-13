---
name: initialize
description: Analyze the repository and initialize the persistent .agent/memory/ baseline for future chat sessions.
---

# Initialize Workflow

## Purpose
Set up the agent’s long-term working context for a repository by analyzing the project and creating the persistent memory files that future sessions will rely on.

## Steps the AI Should Execute
1. Read `.agent/AGENT.md` and existing `.agent/memory/` files.
2. Inspect the repository at a high level to identify purpose, technologies, architecture, and key folders.
3. Populate `.agent/memory/{overview,architecture,index,current,decisions}.md` with concise, verified facts.
4. Create the first session log entry in `.agent/memory/sessions/YYYY-MM-DD.md`.
5. Stop after initialization and wait for user direction.
