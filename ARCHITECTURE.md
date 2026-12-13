# Teams Status-Chasing Agent — Architecture Design

## Purpose

Teams Status-Chasing Agent turns task tracking into a closed-loop status collection workflow. A lead imports or assigns work, the agent asks each assignee for updates, replies are interpreted and saved, and the lead sees changes and escalations on a live status board.

The local Teams simulator remains the default. An opt-in Bot Framework transport now supports proactive messages, personal-chat account linking, verified inbound activities, Adaptive Card status actions, and free-text replies. Real delivery requires the organization's bot credentials, a public HTTPS endpoint, and an installed Teams app.

## System architecture

```mermaid
flowchart LR
    Lead[Manager or admin]
    Employee[Employee]
    subgraph Client["Web client · React + TypeScript"]
        Dashboard[Task dashboard and status board]
        Simulator[Teams chat simulator]
        LinkUI[Connect Teams · one-time code]
        ImportUI[Excel import preview and mapping]
    end

    subgraph App["Application · Spring Boot / Java 21"]
        Auth[JWT authentication and role checks]
        Tasks[Task, comment, history and notification APIs]
        Import[Excel parser · Apache POI]
        Scheduler[Scheduled policy checks<br/>every 30 seconds]
        Agent[Status-chasing workflow]
        Policy[Priority and escalation policy]
        Adapter[TeamsMessagingClient interface]
        SimTransport[Simulator transport]
        BotTransport[Bot Framework Connector]
        ActivityAuth[Signed activity validation]
        ActivityHandler[Teams activity handler]
        Parser[Reply parser]
        Rules[Rules-based parser]
        Claude[Optional Claude API]
        SSE[Server-Sent Events]
    end

    DB[(PostgreSQL<br/>Flyway-managed schema)]
    Connector[Microsoft Bot Connector]

    Lead --> Dashboard
    Lead --> ImportUI
    Employee --> Simulator
    Employee --> LinkUI
    Dashboard -->|JWT · REST| Auth
    Simulator -->|JWT · REST| Auth
    LinkUI -->|JWT · REST| Auth
    ImportUI -->|JWT · REST| Auth
    Auth --> Tasks
    Auth --> Import
    Import -->|preview, validate, upsert| DB
    Tasks <--> DB
    Scheduler --> Agent
    Agent --> Policy
    Agent --> Adapter
    Adapter --> SimTransport
    SimTransport --> DB
    Adapter --> BotTransport
    BotTransport <-->|proactive messages| Connector
    Connector -->|signed activity| ActivityAuth
    ActivityAuth --> ActivityHandler
    ActivityHandler -->|hash + consume link code| DB
    ActivityHandler -->|linked user reply| Agent
    ActivityHandler -->|reply activity| BotTransport
    Auth --> Agent
    Agent --> Parser
    Parser --> Claude
    Parser --> Rules
    Agent --> Tasks
    Tasks --> DB
    Tasks --> SSE
    Import --> SSE
    Scheduler --> SSE
    SSE -->|live refresh| Dashboard
    SSE -->|live refresh| Simulator
```

## End-to-end status-chasing flow

```mermaid
sequenceDiagram
    actor Lead
    actor Assignee
    participant UI as React client
    participant API as Spring Boot API
    participant DB as PostgreSQL
    participant Job as Scheduled agent
    participant Chat as Simulator / Bot Framework
    participant Connector as Microsoft Bot Connector
    participant LLM as Claude / rules fallback

    Lead->>UI: Upload workbook or create task
    UI->>API: Preview, map columns, validate and commit
    API->>DB: Upsert task by Task ID; record history
    API-->>UI: Import result

    loop Server-side check (every 30 seconds)
        Job->>DB: Find due and pending tasks
        Job->>Job: Group by assignee; apply priority policy
        Job->>Chat: Send consolidated check-in and task status actions
        opt Bot Framework transport
            Chat->>DB: Load linked conversation reference
            Chat->>Connector: Send proactive message
        end
        Chat->>DB: Store successful ping and notification
    end

    Assignee->>Connector: Send /link code, text reply, or card action
    Connector->>API: Signed Bot Framework activity
    API->>API: Verify signature, issuer, audience, URL and Teams endorsement
    API->>DB: Resolve linked Entra identity; deduplicate activity
    API->>LLM: Parse free-text status, blocker and ETA
    LLM-->>API: Structured update (rules fallback if needed)
    API->>DB: Update task; save raw reply and task history
    API->>Connector: Confirm result in the personal chat
    Assignee->>UI: Simulator can exercise the same workflow locally
    API-->>UI: SSE refresh event

    opt No reply before escalation threshold
        Job->>DB: Find unanswered ping
        Job->>DB: Record escalation and notify lead
        Job-->>UI: SSE refresh event
    end
```

## Component responsibilities

| Component | Responsibility |
|---|---|
| React dashboard | Task management, manager status board, notifications, and employee views. |
| Excel import | Uploads `.xlsx` / `.xls`, detects or accepts column mappings, validates rows, and refreshes existing tasks by Task ID. |
| Spring Boot API | Authentication, role checks, task operations, status updates, comments, history, and notifications. |
| Scheduled agent | Checks task and ping state on the server, groups work by assignee, applies priority timing, and records escalations. It does not depend on a browser being open. |
| Reply parser | Uses Claude when configured; falls back to local rules when the API key is absent or parsing fails. |
| Messaging adapter | `TeamsMessagingClient` separates policy from delivery. Simulator mode stores local chat messages; Bot Framework mode sends proactive Adaptive Cards and text through the Connector. |
| Bot Framework activity endpoint | Validates Connector JWT signatures, issuer, audience, token time, Teams endorsement, and service URL before processing a personal-chat activity. |
| Teams account linking | A signed-in workspace user receives a high-entropy, single-use 10-minute code. The backend stores only its hash and links the verified Teams tenant + Entra object ID to that user. |
| PostgreSQL | Source of truth for users, tasks, status updates, pings, reminders, comments, history, notifications, and escalations. Flyway manages schema changes. |
| Server-Sent Events | Sends refresh events after imports, task changes, pings, replies, and escalations so open clients can update the board. |

## Data and deployment

- **Persistence:** PostgreSQL stores operational state; status replies retain both the raw text and parsed fields for traceability.
- **Authentication:** Login issues JWTs. Role checks distinguish manager/admin operations from employee actions.
- **Local deployment:** Docker Compose runs the database, API, and web client. Flyway initializes the schema; seed data supports a mentor demo.
- **Demo timing:** P1 check-ins run every minute, with escalation after two minutes without a response.
- **Privacy boundary:** inbound replies resolve only to the linked workspace user; task updates are checked against that user's assignment. The bot does not use Microsoft Graph or access other chats.

## Real Teams setup boundary

Set `TEAMS_TRANSPORT=botframework`, configure the Bot App ID, secret value, and tenant ID in the backend environment, and set the Azure Bot messaging endpoint to `https://YOUR-HOST/api/teams/activities`. The backend must be publicly reachable over HTTPS for Microsoft Teams; localhost is not reachable by the Connector. Install a Teams app with personal scope, then each employee signs into the dashboard and uses **Connect Teams** to generate a one-time code and sends `/link CODE` to the bot. After linking, proactive pings and per-task Adaptive Card actions work; text replies, `what did you record`, and manager/admin `/summary` are handled by the secured activity endpoint.

The simulator remains the default and does not send anything to Microsoft Teams. Real-tenant delivery has not been exercised without the organization's credentials, app package, public endpoint, and installed user conversations. The bot flow uses Bot Connector OAuth and requires no Microsoft Graph permission grants.

## Mentor talk track

“Teams Status-Chasing Agent is a server-side status-collection loop, not just a task dashboard. It imports the team's existing spreadsheet, groups due work into one check-in per person, turns replies into structured task updates, and escalates unanswered high-priority work. PostgreSQL keeps the workflow durable, and SSE makes the lead's board refresh live. The hackathon build supports both a local simulator and an opt-in real Teams Bot Framework path with secure account linking and verified replies.”
