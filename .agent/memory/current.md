# Current Working State

- **Branch / HEAD:** `main` at `a1395c3` (clean working tree; `origin/main` configured at `b0578ba`, 1 commit ahead).
- **Build & Tests:** `./mvnw -B test` → **154 tests, 0 failures**. `cd web && npm run typecheck && npm run build` → clean.
- **Local Docker Cluster:** Verified end-to-end (`docker compose up -d --build`, `deploy/seed.sh` indexed 5,183 BEIR SciFact docs, `deploy/smoke.sh` passed, Next.js `npm run dev` verified live on all 5 pages + chaos node kill).
- **Current Status:** All 6 phases of the flagship plan + `.agent/` session workflows are complete.
- **Next Recommended Task:**
  1. Run `git push` to push the latest `.agent/` commit to `origin/main`.
  2. Provision Azure for Students VM (`Standard_B1s` free tier with 2 GB swap, or `Standard_B2s` using free credit), run `deploy/bootstrap-ubuntu.sh`, configure `.env` with `<IP>.nip.io`, `docker compose up -d --build`, seed & smoke-test.
  3. Deploy `web/` to Vercel with `Root Directory = web` and `SIFT_API_URL = https://<IP>.nip.io`.
