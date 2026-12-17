# SparkMeet Browser Automation

This is a small, read-only Playwright + Chromium smoke-test package for the existing SparkMeet Cloudflare Worker. It does not change app code, signing configuration, Firebase settings, Cloudflare secrets, or production deployment.

## Included checks
- /health and / return the expected SparkMeet Worker health payload.
- A protected subscription endpoint rejects unauthenticated requests.
- Unknown routes return 404.
- CORS preflight is accepted.

These are public endpoint checks only. They do not create users, swipe, send messages, purchase subscriptions, issue rewards, modify Firestore, or deploy.

## Run locally
Requires Node.js 22 or newer.
```bash
npm install
npx playwright install --with-deps chromium
npm test
```
To target another Worker URL:
```bash
SPARKMEET_WORKER_URL=https://your-worker.example.workers.dev npm test
```
On Windows PowerShell:
```powershell
$env:SPARKMEET_WORKER_URL="https://your-worker.example.workers.dev"
npm test
```

## Add to the SparkMeet repository
The files are stored under automation/ and .github/workflows/. The workflow runs on relevant pushes and pull requests, and can also be started manually from GitHub Actions.

## Safety
The workflow uses read-only GitHub permissions and performs HTTP smoke checks only. It never deploys the Worker. No credentials or secrets are required.
