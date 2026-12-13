# Teams Status-Chasing Agent

Teams Status-Chasing Agent is a task dashboard and status-collection demo. Tasks can be entered manually or refreshed from Excel, and a server-side scheduler sends consolidated demo check-ins, parses replies, updates task history, and escalates silent P1 tasks. The local Teams simulator exercises the full interaction without Azure.

## What is implemented

- React + TypeScript dashboard: task list and filters, task create/edit status, task details, comments, history, notifications, manager status board, and Teams simulator.
- Spring Boot 3 / Java 21 REST API with JWT login and role checks.
- PostgreSQL schema managed by Flyway; task IDs are unique and Excel refreshes use database upsert.
- Excel `.xlsx` / `.xls` preview, automatic column detection, manual mapping, row validation, and refresh/import.
- Shared tasks with multiple employee assignees across import, dashboard access, reminders, Teams replies, and blocker-help routing.
- Excel imports create persistent `IN_APP` notifications for each assigned employee, visible in the dashboard Notifications page; Teams delivery is optional and can be enabled later.
- Tracker task delivery date, original status, progress percentage, and comments are retained and displayed; progress and delivery date can be corrected in task details.
- Persistent server-side ping and escalation records; the browser can be closed while the scheduler runs.
- Demo-mode timing: P1 check-in every minute and escalation after two minutes without a reply.
- Rules-based reply parser, with an optional Claude Messages API parser when `ANTHROPIC_API_KEY` is configured.
- Authenticated Server-Sent Events refresh the dashboard after task, status, import, ping, or escalation events.
- Seed data: manager, admin, six employees, and twenty example tasks.
- Optional two-way Bot Framework integration, gated by `TEAMS_TRANSPORT=botframework`: proactive Connector messages, JWT-validated activity endpoint, single-use account linking, and status replies from real Teams chats.

The simulator remains the default end-to-end demo and does not send data to Microsoft Teams. In Bot Framework mode, each workspace user links their own account with a short-lived, single-use code; verified Teams messages are tied to that user, parsed, and applied only to their assigned tasks. Real delivery still requires your tenant credentials, a publicly reachable HTTPS endpoint, and an installable Teams personal app.

Not included in this runnable slice: calendar and report/export screens, personal recurring reminders, browser push, SMTP/SMS delivery, per-user channel preferences, timezone-aware working-hour scheduling, and scheduled lead digests. Real Teams check-ins include per-task Adaptive Card status actions as well as free-text replies. No Microsoft Graph permissions are needed for the bot flow.

## Architecture

```mermaid
flowchart LR
  UI[React dashboard and Teams simulator] -->|JWT REST + SSE| API[Spring Boot API]
  API --> DB[(PostgreSQL)]
  API --> XLS[Apache POI Excel preview and upsert]
  API --> JOB[Server-side ping and escalation scheduler]
  JOB --> SIM[Simulator transport / inbox]
  JOB -. proactive .-> BOT[Bot Framework Connector]
  BOT -->|signed activity| IN[JWT-validated Teams endpoint]
  IN -->|one-time linked identity| API
  SIM -->|free text or status button| PARSE[Claude parser or rules fallback]
  IN --> PARSE
  PARSE --> DB
  DB --> BOARD[Live status board]
```

### Data tables

Flyway creates `users`, `tasks`, `status_updates`, `reminders`, `comments`, `task_history`, `notifications`, `escalation_events`, `agent_pings`, `teams_link_codes`, and `teams_inbound_activities`. Timestamps use PostgreSQL `TIMESTAMPTZ`; task deadlines are `DATE` values. Link codes are stored as SHA-256 hashes, expire after 10 minutes, and are consumed once. Teams identities are stored as tenant ID + Entra object ID; no Graph directory lookup is used.

## Run locally

Prerequisites: Docker Desktop with Compose. Copy `.env.example` to `.env`, then run:

```powershell
docker compose up --build
```

Open [http://localhost:5173](http://localhost:5173). PostgreSQL is available on port `5432`; the API is on port `8080`. Flyway initializes the database and the API seeds demo accounts on an empty database.

### Use the existing pgAdmin PostgreSQL server

When PostgreSQL is installed on Windows and the app should use its existing `status_agent` database, run:

```powershell
docker compose -f compose.pgadmin.yml up --build
```

This starts the backend and frontend containers without starting or replacing PostgreSQL. The root `.env` must contain `DATABASE_PASSWORD` for the `status_agent` PostgreSQL role; `DATABASE_USER` is optional and defaults to `status_agent`. The backend connects to Windows PostgreSQL at `host.docker.internal:5432`. Docker Desktop must be installed and running, and PostgreSQL must accept connections from Docker Desktop. If PostgreSQL reports that no `pg_hba.conf` entry exists, allow only Docker Desktop's actual source address for database `status_agent` and role `status_agent`, using `scram-sha-256`; do not allow all IP addresses or expose PostgreSQL to the public internet. If PostgreSQL listens only on localhost, update its `listen_addresses` to include the Docker-reachable interface and restart the PostgreSQL service. The UI is at [http://localhost:5173](http://localhost:5173), and the API is at port `8080`. Do not run the default `docker-compose.yml` at the same time: it starts a separate PostgreSQL container and also binds port `5432`.

### Demo accounts

All seeded users use password `demo1234`:

| Role | Email |
|---|---|
| Manager | `alex@pulse.demo` |
| Admin | `sam@pulse.demo` |
| Employee | `jordan@pulse.demo` |
| Employee | `priya@pulse.demo` |
| Employee | `marcus@pulse.demo` |
| Employee | `taylor@pulse.demo` |
| Employee | `casey@pulse.demo` |
| Employee | `riley@pulse.demo` |

### Three-minute demo

1. Sign in as `alex@pulse.demo`.
2. Open **Teams simulator**, choose an employee, and click **Ping**. One message lists that employee’s open tasks. The scheduler also sends due-soon work and open P1 tasks automatically.
3. Select a task and reply with a button or text such as `Blocked, waiting on test data. ETA 2026-12-15`.
4. See the parsed status in **What the agent recorded**, task history, and the live Status board. The command `what did you record` returns a summary of stored updates.
5. To see the no-reply path, select an employee with an open P1 and do not reply. Demo-mode escalation is recorded and shown in **Status board** after two minutes. P1 check-ins repeat every minute.

To disable compressed demo timers, set `DEMO_MODE=false` and restart the API. Production intervals are 45 minutes for P1, 8 hours for P2, daily for P3, and weekly for P4; P1 escalation is after 15 minutes.

## Excel format

`sample-tasks.xlsx` is a small example workbook. Upload from the dashboard, review the detected mappings, change any field mappings if needed, revalidate, then import. The importer recognizes tracker headers such as `Tracker Number`, `Task/CR Description`, `Assigned to`, `Task status`, `Task Delivery date`, `Target Delivery date`, `Task progress`, and `Comments`, as well as the existing generic headers. Target delivery is used as the task due date; task delivery is stored separately. Progress accepts whole percentages from 0 to 100, and tracker comments/status are retained and shown in task details.

Tracker statuses such as `With Dev`, `Move to UAT`, and `UAT` are categorized as In progress; `On Hold` maps to On hold; `Closed...` maps to Completed. The original tracker status remains visible. Slash-separated assignees (for example `Naidu/Venkatesh M`) are split and assigned together when every name or email uniquely matches an existing employee. Unmatched or ambiguous names are flagged as row-level errors; the workbook must use the exact display name or email of an existing employee account because the importer does not guess or create employee identities. A task is stored once regardless of how many employees are assigned. Every assigned employee can view and update it, and Teams requests/reply authorization are handled per linked employee. Re-uploading a Task ID synchronizes its assignees and refreshes mapped values without erasing existing values when the corresponding workbook cells are blank; duplicate tasks are never created.

## Configuration

| Variable | Purpose |
|---|---|
| `DATABASE_PASSWORD` | PostgreSQL password |
| `JWT_SECRET` | HMAC signing secret; use at least 32 random characters |
| `DEMO_MODE` | Compresses agent ping/escalation timers |
| `ANTHROPIC_API_KEY` | Optional Claude parsing; if unavailable or invalid, parsing falls back to local rules |
| `TEAMS_TRANSPORT` | `simulator` (default) or `botframework` for real two-way Teams messages and status cards |
| `TEAMS_BOT_ID` | Microsoft Entra application / Bot ID; required for `botframework` |
| `TEAMS_BOT_SECRET` | Client secret **value** (not Secret ID); required for outbound proactive messages |
| `MICROSOFT_TENANT_ID` | Entra tenant ID for token acquisition and account linking; required for `botframework` |
| `TEAMS_BOT_AUTH_TENANT` | Optional token authority override; normally leave blank for a single-tenant bot; use `botframework.com` only for a multi-tenant bot registration |
| `TEAMS_CHANNEL_TEAM_ID` | Optional Microsoft Teams Team ID for shared-channel notifications; set together with `TEAMS_CHANNEL_ID` |
| `TEAMS_CHANNEL_ID` | Optional channel ID within the configured Team; the bot posts assignment notices and consolidated status requests here |
| `SMTP_*`, `VAPID_*` | Reserved for notification transports not enabled in this phase |

The backend configuration is in `backend/src/main/resources/application.properties`; it reads these values from environment variables. Keep actual credentials in an untracked `.env` file or a secret manager; never hard-code or commit them. The simulator stores chat interactions in the app database and emits in-app notifications only. In `botframework` mode, messages are sent through the Bot Connector, and successful status replies update the task/history/status-update tables. Unlinked employees are skipped by the scheduled sender and logged; manual pings return a clear account-linking error. Email, push, and SMS are not sent.

## Azure Teams integration notes

### Configure the bot and endpoint

1. In Azure, confirm the Bot resource uses the App ID as `TEAMS_BOT_ID`, has a valid client secret **value** for `TEAMS_BOT_SECRET`, and has the Microsoft Teams channel enabled.
2. Deploy the backend behind a stable, public HTTPS URL. Set the Bot resource's messaging endpoint to `https://YOUR-HOST/api/teams/activities`. The endpoint accepts only Bot Framework-signed activities; it validates the RS256 signature, issuer, audience, expiry, Teams key endorsement, and that the signed `serviceUrl` matches the activity.
3. Copy `.env.example` to `.env`, set `TEAMS_TRANSPORT=botframework`, `TEAMS_BOT_ID`, `TEAMS_BOT_SECRET` (the secret **value**), and `MICROSOFT_TENANT_ID`, then restart the backend. With `docker compose`, Compose reads the root `.env`; a direct `mvn spring-boot:run` does not load it automatically. Never expose the secret to the frontend or commit `.env`.
4. The frontend provides public `/privacy` and `/terms` pages. For a Teams app package, set `developer.websiteUrl`, `developer.privacyUrl`, and `developer.termsOfUseUrl` to real, publicly reachable HTTPS pages. Local `localhost:5173` URLs are for development only; the ngrok tunnel to backend port `8080` does not serve the frontend pages. Deploy the frontend or host approved policy pages on an organization site, and have the organization review the demo policy text before distribution.
5. To post to one shared channel, set `TEAMS_CHANNEL_TEAM_ID` and `TEAMS_CHANNEL_ID` to the destination's IDs in `.env`, then restart the backend. Both values are required together. Add the bot to the Team/channel using the Teams Developer Portal app package and install the app in that Team. In the target channel, @mention the bot once; that signed activity registers the channel conversation reference in the database. The bot must be mentioned in channel replies so Teams routes them to the bot.
6. Each employee signs into the dashboard with their own workspace account, chooses **Connect Teams**, and sends `/link <one-time-code>` to the bot in a personal chat within 10 minutes. This one-time link is required to safely match a channel reply to a workspace identity and only accept status changes for tasks assigned to that person. Employees do not need a separate channel destination, but must be able to open the bot's personal chat to link once. Tenant Teams-app policies may require an admin to approve or upload the app.
7. Creating/reassigning tasks and scheduled check-ins post to the configured shared channel, grouped by assignee and listing task IDs, titles, priority, and due date. Replies must @mention the bot and include a task ID and status, e.g. `PULSE-1001 blocked, waiting on test data, ETA 2026-12-15`; the update is recorded as a status update, comment, and task-history entry and appears in the dashboard. The parser also extracts whole-number progress (for example `60%`) and ETA. A shared task can have multiple assignees; each responder must link their Teams account and can only update a task assigned to them. For blocker assistance, an assignee can mention the bot with `HELP PULSE-1001 teammate@company.com`; the selected workspace member is added as an additional task assignee, notified in the shared channel, and the request is stored in task history. These channel posts are visible to everyone in the channel; assignee names/emails are labels, not private messages or Teams @mentions. If no shared channel IDs are configured, the existing personal-chat delivery remains active.

For local development, Microsoft Teams cannot call `localhost`; use an organization-approved HTTPS tunnel or deploy to a test host, and configure the Bot messaging endpoint to that HTTPS address. Do not expose a development server publicly without the activity-token validation enabled. The bot uses Bot Connector OAuth and does **not** request Microsoft Graph permissions such as `User.Read.All`; do not grant broad directory access for this integration. Ask your Microsoft 365 administrator to confirm tenant app policies and bot channel setup, not to share admin credentials.

For a local ngrok demo, the Vite frontend can be the public HTTPS entry point while proxying `/api` requests to the backend on port `8080`. Set `NGROK_HOST` to the ngrok hostname (without `https://`) before starting Vite so the development server accepts that Host header. Use the same public hostname for the app website/policy routes and the bot endpoint at `/api/teams/activities`. This is a demo setup; deploy the frontend and backend behind a production web server before production use.

## Development and tests

Frontend:

```powershell
cd frontend
npm install
npm run dev
npm run build
```

Backend (JDK 21 and Maven):

```powershell
cd backend
mvn test
mvn spring-boot:run
```

Focused backend tests cover ping/escalation timing, free-text reply parsing, reminder-date shifts, Excel de-duplication, Bot Connector token verification and delivery, link-code handling, and inbound activity idempotency.
