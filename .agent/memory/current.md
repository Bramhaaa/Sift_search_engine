# Current Working State

- **Branch / HEAD:** `main` at `2245b89` (clean working tree; no git remote configured yet).
- **Build & Tests:** `./mvnw -B test` → **154 tests, 0 failures**. `cd web && npm run typecheck && npm run build` → clean.
- **Local Docker Cluster:** Verified end-to-end (`docker compose up -d --build`, `deploy/seed.sh` indexed 5,183 BEIR SciFact docs, `deploy/smoke.sh` passed, Next.js `npm run dev` verified live on all 5 pages + chaos node kill).
- **Current Status:** All 6 phases of the flagship plan are complete.
- **Next Recommended Task:**
  1. Push `main` to GitHub (`git remote add origin <url> && git push -u origin main`).
  2. Provision Azure for Students VM (`Standard_B1s` free tier with 2 GB swap, or `Standard_B2s` using free credit), run `deploy/bootstrap-ubuntu.sh`, configure `.env` with `<IP>.nip.io`, `docker compose up -d --build`, seed & smoke-test.
  3. Deploy `web/` to Vercel with `Root Directory = web` and `SIFT_API_URL = https://<IP>.nip.io`.
