import { type FormEvent, type ReactNode, useCallback, useEffect, useRef, useState } from "react";
import {
  Activity, ArrowDown, ArrowRight, Bell, CalendarDays, Check, CheckCheck, ChevronDown,
  CircleHelp, Clock3, FileSpreadsheet, Filter, LayoutDashboard, LoaderCircle, LogOut,
  MessageCircle, MoreHorizontal, Plus, Search, Send, ShieldAlert,
  Sparkles, Users, X,
} from "lucide-react";

type User = { id: number; name: string; email: string; role: string; department?: string };
type Task = {
  id: number; task_key: string; title: string; description?: string; department: string;
  priority: string; status: string; due_date?: string; assignee_id: number | null; assignee: string;
  assignee_ids?: string; assignees?: string;
  delivery_date?: string; progress_percent?: number; tracker_status?: string; tracker_comments?: string;
  blocker?: string; eta?: string; notes?: string; last_updated?: string;
};
type Page = "dashboard" | "all" | "mine" | "board" | "simulator" | "notifications";
type Props = { children: ReactNode; onClose: () => void };

const API = "/api";
const statusNames: Record<string, string> = {
  NOT_STARTED: "Not started", IN_PROGRESS: "In progress", ON_HOLD: "On hold",
  BLOCKED: "Blocked", COMPLETED: "Completed",
};
const priorityNames: Record<string, string> = { P1: "Critical", P2: "High", P3: "Medium", P4: "Low" };

async function request<T>(path: string, token: string, init?: RequestInit): Promise<T> {
  const response = await fetch(`${API}${path}`, {
    ...init,
    headers: {
      ...(init?.body instanceof FormData ? {} : { "Content-Type": "application/json" }),
      Authorization: `Bearer ${token}`,
      ...init?.headers,
    },
  });
  if (!response.ok) {
    const body = await response.json().catch(() => ({}));
    throw new Error(body.error || body.message || `Request failed (${response.status})`);
  }
  if (response.status === 204) return undefined as T;
  return response.json() as Promise<T>;
}

function initials(name: string) {
  return name.split(" ").map((part) => part[0]).slice(0, 2).join("").toUpperCase();
}

function taskAssigneeIds(task: Task) {
  if (task.assignee_ids) return task.assignee_ids.split(",").filter(Boolean).map(Number);
  return task.assignee_id ? [task.assignee_id] : [];
}

function Modal({ children, onClose }: Props) {
  return <div className="modal-backdrop" onMouseDown={(event) => event.target === event.currentTarget && onClose()}>
    <section className="modal">{children}</section>
  </div>;
}

export default function App() {
  const path = window.location.pathname.replace(/\/+$/, "") || "/";
  if (path === "/privacy") return <PolicyPage kind="privacy" />;
  if (path === "/terms") return <PolicyPage kind="terms" />;
  return <DashboardApp />;
}

function DashboardApp() {
  const [token, setToken] = useState(localStorage.getItem("pulse-token") || "");
  const [user, setUser] = useState<User | null>(() => {
    try { return JSON.parse(localStorage.getItem("pulse-user") || "null") as User | null; } catch { return null; }
  });
  const [page, setPage] = useState<Page>("dashboard");
  const [tasks, setTasks] = useState<Task[]>([]);
  const [users, setUsers] = useState<User[]>([]);
  const [summary, setSummary] = useState<Record<string, number>>({});
  const [notifications, setNotifications] = useState<Record<string, unknown>[]>([]);
  const [search, setSearch] = useState("");
  const [statusFilter, setStatusFilter] = useState("");
  const [priorityFilter, setPriorityFilter] = useState("");
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const [modal, setModal] = useState<"task" | "import" | "detail" | null>(null);
  const [selectedTask, setSelectedTask] = useState<Task | null>(null);
  const [teamsLinkStatus, setTeamsLinkStatus] = useState({ enabled: false, linked: false });
  const [showTeamsLink, setShowTeamsLink] = useState(false);
  const [refresh, setRefresh] = useState(0);

  const load = useCallback(async () => {
    if (!token || !user) return;
    setLoading(true);
    setError("");
    try {
      const [taskRows, counts, members, notices, teamsLink] = await Promise.all([
        request<Task[]>(`/tasks?q=${encodeURIComponent(search)}&status=${statusFilter}&priority=${priorityFilter}`, token),
        request<Record<string, number>>("/summary", token),
        request<User[]>("/users", token),
        request<Record<string, unknown>[]>("/notifications", token),
        request<{ enabled: boolean; linked: boolean }>("/teams/link-status", token),
      ]);
      setTasks(taskRows);
      setSummary(counts);
      setUsers(members);
      setNotifications(notices);
      setTeamsLinkStatus(teamsLink);
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : "Could not load your workspace");
    } finally {
      setLoading(false);
    }
  }, [token, user, search, statusFilter, priorityFilter]);

  useEffect(() => { void load(); }, [load, refresh]);
  useEffect(() => {
    if (!token) return;
    const controller = new AbortController();
    const listen = async () => {
      while (!controller.signal.aborted) {
        try {
          const response = await fetch(`${API}/events`, { headers: { Authorization: `Bearer ${token}` }, signal: controller.signal });
          if (!response.ok || !response.body) throw new Error("event stream unavailable");
          const reader = response.body.getReader();
          const decoder = new TextDecoder();
          let buffer = "";
          while (!controller.signal.aborted) {
            const { value, done } = await reader.read();
            if (done) break;
            buffer += decoder.decode(value, { stream: true });
            if (buffer.includes("event: refresh")) {
              buffer = "";
              setRefresh((current) => current + 1);
            }
          }
        } catch {
          if (controller.signal.aborted) return;
          await new Promise((resolve) => window.setTimeout(resolve, 2500));
        }
      }
    };
    void listen();
    return () => controller.abort();
  }, [token]);

  function signOut() {
    localStorage.removeItem("pulse-token");
    localStorage.removeItem("pulse-user");
    setToken("");
    setUser(null);
    setPage("dashboard");
  }

  if (!token || !user) return <Login onLogin={(accessToken, currentUser) => {
    localStorage.setItem("pulse-token", accessToken);
    localStorage.setItem("pulse-user", JSON.stringify(currentUser));
    setToken(accessToken);
    setUser(currentUser);
  }} />;

  const visibleTasks = page === "mine" ? tasks.filter((task) => taskAssigneeIds(task).includes(user.id)) : tasks;
  const overdue = visibleTasks.filter((task) => task.status !== "COMPLETED" && task.due_date && task.due_date < new Date().toISOString().slice(0, 10));
  const dueToday = visibleTasks.filter((task) => task.status !== "COMPLETED" && task.due_date === new Date().toISOString().slice(0, 10));
  const upcoming = visibleTasks.filter((task) => task.status !== "COMPLETED" && task.due_date && task.due_date > new Date().toISOString().slice(0, 10));
  const unread = notifications.filter((notification) => notification.read === false).length;
  const titles: Record<Page, string> = {
    dashboard: "Dashboard", all: "All team tasks", mine: "My tasks",
    board: "Status board", simulator: "Teams simulator", notifications: "Notifications",
  };

  async function saveTask(input: Record<string, unknown>) {
    await request("/tasks", token, { method: "POST", body: JSON.stringify(input) });
    setModal(null);
    await load();
  }

  async function updateStatus(task: Task, nextStatus: string) {
    await request(`/tasks/${task.id}/status`, token, {
      method: "POST",
      body: JSON.stringify({ reply: statusNames[nextStatus] }),
    });
    await load();
  }

  async function openTask(task: Task) {
    setSelectedTask(task);
    setModal("detail");
  }

  const nav = [
    { key: "dashboard" as Page, label: "Dashboard", icon: LayoutDashboard },
    { key: "all" as Page, label: "All team tasks", icon: CheckCheck },
    { key: "mine" as Page, label: "My tasks", icon: CalendarDays },
    { key: "board" as Page, label: "Status board", icon: Activity },
    { key: "simulator" as Page, label: "Teams simulator", icon: MessageCircle, special: true },
    { key: "notifications" as Page, label: "Notifications", icon: Bell, count: unread },
  ];

  return <div className="app-shell">
    <aside className="sidebar">
      <a className="brand" href="#" onClick={(event) => { event.preventDefault(); setPage("dashboard"); }}>
        <span className="brand-mark"><Sparkles size={19} fill="currentColor" /></span>
        <span className="brand-title">Teams Status-Chasing<br />Agent<small>STATUS AGENT</small></span>
      </a>
      <div className="workspace-pill"><span className="workspace-icon">T</span><span>Product team<small>Workspace</small></span><ChevronDown size={15} /></div>
      <div className="nav-caption">WORKSPACE</div>
      <nav className="side-nav">
        {nav.filter((item) => user.role !== "EMPLOYEE" || ["dashboard", "mine", "simulator", "notifications"].includes(item.key)).map(({ key, label, icon: Icon, count, special }) => <button key={key} className={`nav-item ${page === key ? "active" : ""} ${special ? "nav-special" : ""}`} onClick={() => setPage(key)}>
          <Icon size={18} strokeWidth={1.8} /><span>{label}</span>
          {count ? <b className="nav-count">{count}</b> : special ? <span className="live-dot" /> : null}
        </button>)}
      </nav>
      <div className="sidebar-bottom">
        <div className="agent-card">
          <div className="agent-card-top"><span className="agent-spark"><Sparkles size={14} /></span><span>Agent is watching</span><span className="online-dot" /></div>
          <p>Collecting updates across your team so you don't have to chase.</p>
          <button onClick={() => setPage("simulator")}>See how it works <ArrowRight size={14} /></button>
        </div>
        <div className="profile">
          <div className="avatar">{initials(user.name)}</div>
          <div className="profile-copy"><strong>{user.name}</strong><small>{user.role.toLowerCase()}</small></div>
          <button aria-label="Sign out" className="icon-btn" onClick={signOut}><LogOut size={16} /></button>
        </div>
      </div>
    </aside>

    <main className="main-area">
      <header className="topbar">
        <div className="breadcrumb"><span>Workspace</span><span className="crumb-slash">/</span><b>{titles[page]}</b></div>
        <div className="topbar-right">
          <div className="demo-pill"><span className="online-dot" /> Demo mode</div>
          {teamsLinkStatus.enabled && <button className="secondary-btn teams-link-button" onClick={() => setShowTeamsLink(true)}>
            <MessageCircle size={15} />{teamsLinkStatus.linked ? "Teams connected" : "Connect Teams"}
          </button>}
          <button className="icon-btn notice-btn" aria-label="Notifications" onClick={() => setPage("notifications")}><Bell size={18} />{unread > 0 && <i>{unread}</i>}</button>
          <div className="avatar small-avatar">{initials(user.name)}</div>
        </div>
      </header>
      <div className="content">
        {error && <div className="error-banner"><ShieldAlert size={16} /><span>{error}</span><button onClick={() => void load()}>Try again</button><button className="dismiss" onClick={() => setError("")}><X size={15} /></button></div>}
        {page === "simulator" ? <Simulator token={token} users={users} tasks={tasks} onRefresh={() => setRefresh((value) => value + 1)} /> :
          page === "notifications" ? <Notifications token={token} notifications={notifications} onRefresh={() => setRefresh((value) => value + 1)} /> :
          page === "board" ? <StatusBoard tasks={visibleTasks} escalationsToken={token} /> :
          <>
            <section className="welcome-row">
              <div><div className="eyebrow"><span className="online-dot" /> LIVE TEAM STATUS</div><h1>{page === "mine" ? "Your work, at a glance." : "Good morning, " + user.name.split(" ")[0] + "."}</h1>
                <p>{page === "mine" ? "Here’s what’s on your plate today." : "Here’s where your team is — and what needs a nudge."}</p></div>
              {user.role !== "EMPLOYEE" && <div className="welcome-actions"><button className="secondary-btn" onClick={() => setModal("import")}><FileSpreadsheet size={16} /> Import Excel</button><button className="primary-btn" onClick={() => setModal("task")}><Plus size={17} /> New task</button></div>}
            </section>
            <section className="kpi-grid">
              <Kpi label="Total tasks" value={summary.total || 0} icon={<CheckCheck size={17} />} hint="Across your workspace" tone="blue" />
              <Kpi label="Completed" value={summary.completed || 0} icon={<Check size={17} />} hint="Nice work, team" tone="green" />
              <Kpi label="In progress" value={summary.in_progress || 0} icon={<Activity size={17} />} hint="Moving forward" tone="violet" />
              <Kpi label="Overdue" value={summary.overdue || 0} icon={<Clock3 size={17} />} hint={summary.overdue ? "Needs attention" : "You're all caught up"} tone="red" />
            </section>
            <div className="dashboard-grid">
              <section className="panel tasks-panel">
                <div className="panel-heading"><div><h2>{page === "mine" ? "Your tasks" : "Team tasks"}</h2><p>{page === "mine" ? "A focused view of what you own." : "The latest from across your team."}</p></div>
                  {user.role !== "EMPLOYEE" && <button className="text-button" onClick={() => setPage("all")}>View all <ArrowRight size={15} /></button>}
                </div>
                <div className="table-tools">
                  <label className="searchbox"><Search size={16} /><input placeholder="Search tasks..." value={search} onChange={(event) => setSearch(event.target.value)} /><kbd>⌘ K</kbd></label>
                  <label className="filter-select"><Filter size={15} /><select value={statusFilter} onChange={(event) => setStatusFilter(event.target.value)}><option value="">All statuses</option>{Object.entries(statusNames).map(([key, label]) => <option key={key} value={key}>{label}</option>)}</select></label>
                  <label className="filter-select"><select value={priorityFilter} onChange={(event) => setPriorityFilter(event.target.value)}><option value="">All priorities</option>{Object.entries(priorityNames).map(([key, label]) => <option key={key} value={key}>{label}</option>)}</select></label>
                </div>
                <TaskTable tasks={page === "all" ? visibleTasks : visibleTasks.slice(0, 8)} users={users} loading={loading} onOpen={openTask} onStatus={updateStatus} />
                <div className="table-footer"><span>Showing <b>{page === "all" ? visibleTasks.length : Math.min(visibleTasks.length, 8)}</b> of <b>{visibleTasks.length}</b> tasks</span><button className="pager-btn" disabled><ArrowDown size={14} /> Sorted by due date</button></div>
              </section>
              <aside className="right-column">
                <section className="panel today-panel"><div className="panel-heading compact"><div><h2>Today</h2><p>{new Date().toLocaleDateString(undefined, { weekday: "long", month: "long", day: "numeric" })}</p></div><CalendarDays size={18} className="muted-icon" /></div>
                  <div className="today-stat"><span className="today-icon orange"><Clock3 size={17} /></span><div><b>{dueToday.length} due today</b><small>{dueToday.length ? "Keep these moving" : "Clear skies ahead"}</small></div></div>
                  <div className="today-stat"><span className="today-icon red-soft"><ShieldAlert size={17} /></span><div><b>{overdue.length} overdue</b><small>{overdue.length ? "Could use a little love" : "Nothing past deadline"}</small></div></div>
                  <div className="today-stat"><span className="today-icon blue-soft"><ArrowRight size={17} /></span><div><b>{upcoming.length} coming up</b><small>Due later this week</small></div></div>
                </section>
                <section className="agent-note"><div className="agent-note-icon"><Sparkles size={18} /></div><div><strong>Let the status agent do the chasing</strong><p>Send a friendly Teams check-in to collect status updates from an assignee.</p><button onClick={() => setPage("simulator")}>Open Teams simulator <ArrowRight size={14} /></button></div></section>
                <section className="panel team-panel"><div className="panel-heading compact"><div><h2>Your team</h2><p>{users.filter((member) => member.role === "EMPLOYEE").length} people · Product workspace</p></div><Users size={18} className="muted-icon" /></div>
                  <div className="team-avatars">{users.filter((member) => member.role === "EMPLOYEE").slice(0, 6).map((member, index) => <div key={member.id} className={`avatar member-avatar member-${index}`}>{initials(member.name)}</div>)}<button className="more-avatars" onClick={() => setPage("all")}><MoreHorizontal size={17} /></button></div>
                  <div className="team-progress"><div><span>Team completion</span><b>{summary.total ? Math.round((summary.completed / summary.total) * 100) : 0}%</b></div><div className="progress-track"><span style={{ width: `${summary.total ? (summary.completed / summary.total) * 100 : 0}%` }} /></div></div>
                </section>
              </aside>
            </div>
          </>}
      </div>
    </main>
    {modal === "task" && <TaskModal users={users} token={token} onClose={() => setModal(null)} onSave={saveTask} />}
    {modal === "import" && <ImportModal token={token} onClose={() => setModal(null)} onComplete={() => { setModal(null); void load(); }} />}
    {modal === "detail" && selectedTask && <TaskDetail task={selectedTask} token={token} users={users} canEdit={user.role !== "EMPLOYEE"} onClose={() => setModal(null)} onRefresh={() => { setModal(null); void load(); }} />}
    {showTeamsLink && <TeamsLinkModal token={token} linked={teamsLinkStatus.linked} onClose={() => setShowTeamsLink(false)} />}
  </div>;
}

function Login({ onLogin }: { onLogin: (token: string, user: User) => void }) {
  const [email, setEmail] = useState("alex@pulse.demo");
  const [password, setPassword] = useState("demo1234");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  async function submit(event: FormEvent) {
    event.preventDefault(); setBusy(true); setError("");
    try {
      const response = await fetch(`${API}/auth/login`, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ email, password }) });
      const body = await response.json().catch(() => null);
      if (!response.ok) throw new Error(body?.message || body?.error || "Sign-in service unavailable. Start the backend and try again.");
      if (!body?.token || !body.user) throw new Error("The sign-in service returned an invalid response.");
      onLogin(body.token, { id: Number(body.user.id), name: body.user.name, email: body.user.email, role: body.user.role, department: body.user.department });
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Could not sign in"); }
    finally { setBusy(false); }
  }
  return <div className="login-shell"><div className="login-art"><div className="login-orbit orbit-one" /><div className="login-orbit orbit-two" /><div className="login-copy"><a className="brand login-brand"><span className="brand-mark"><Sparkles size={19} fill="currentColor" /></span><span className="brand-title">Teams Status-Chasing<br />Agent</span></a><span className="login-label">TEAM STATUS, WITHOUT THE CHASING</span><h1>Good work deserves<br />a clear signal.</h1><p>Your team’s updates, collected for you. The agent asks, understands, and keeps everyone in the loop.</p><div className="quote-card"><span className="quote-spark">✳</span><div><p>“Finally, I can see what’s blocked before stand-up — without another status meeting.”</p><small>Alex Morgan · Product lead</small></div></div><span className="login-foot">A little more focus. A lot less follow-up.</span></div></div>
    <div className="login-form-wrap"><form className="login-form" onSubmit={(event) => void submit(event)}><div className="eyebrow"><span className="online-dot" /> YOUR TEAM IS WAITING</div><h2>Welcome back</h2><p>Sign in to pick up where your team left off.</p>{error && <div className="inline-error">{error}</div>}<label>Email address<input type="email" autoComplete="username" value={email} onChange={(event) => setEmail(event.target.value)} required /></label><label>Password<input type="password" autoComplete="current-password" value={password} onChange={(event) => setPassword(event.target.value)} required /></label><button className="primary-btn login-submit" disabled={busy}>{busy ? <LoaderCircle size={17} className="spin" /> : null} Sign in <ArrowRight size={16} /></button><div className="demo-login"><Sparkles size={15} /><span><b>Demo workspace</b><small>Use the prefilled details to explore the app.</small></span><span className="demo-tag">DEMO</span></div><small className="login-help"><CircleHelp size={13} /> Need access? Ask your workspace admin.</small></form><div className="login-copyright">© 2026 Teams Status-Chasing Agent <span>·</span> Made for teams that move <span>·</span> <a href="/privacy">Privacy</a> <span>·</span> <a href="/terms">Terms</a></div></div>
  </div>;
}

function PolicyPage({ kind }: { kind: "privacy" | "terms" }) {
  const isPrivacy = kind === "privacy";
  useEffect(() => {
    const previousTitle = document.title;
    document.title = `${isPrivacy ? "Privacy Notice" : "Terms of Use"} | Teams Status-Chasing Agent`;
    return () => { document.title = previousTitle; };
  }, [isPrivacy]);

  return <main className="policy-shell">
    <header className="policy-header">
      <a className="brand" href="/">
        <span className="brand-mark"><Sparkles size={19} fill="currentColor" /></span>
        <span className="brand-title">Teams Status-Chasing<br />Agent<small>STATUS AGENT</small></span>
      </a>
      <nav aria-label="Legal pages">
        <a href="/privacy" aria-current={isPrivacy ? "page" : undefined}>Privacy</a>
        <a href="/terms" aria-current={!isPrivacy ? "page" : undefined}>Terms</a>
        <a href="/">Sign in</a>
      </nav>
    </header>
    <article className="policy-content">
      <div className="eyebrow"><span className="online-dot" /> TEAMS STATUS-CHASING AGENT</div>
      <h1>{isPrivacy ? "Privacy Notice" : "Terms of Use"}</h1>
      <p className="policy-updated">Last updated: December 11, 2026</p>
      {isPrivacy ? <PrivacyNotice /> : <TermsOfUse />}
      <footer className="policy-footer">
        <span>Hackathon and demonstration application.</span>
        <div><a href="/privacy">Privacy</a><a href="/terms">Terms</a><a href="/">Return to app</a></div>
      </footer>
    </article>
  </main>;
}

function PrivacyNotice() {
  return <div className="policy-sections">
    <p>This notice describes how the Teams Status-Chasing Agent demonstration application (“the app”) handles information when you use its task dashboard or connect it to Microsoft Teams. The app is intended for team task tracking and status updates.</p>
    <section>
      <h2>Information the app handles</h2>
      <ul>
        <li><b>Account details:</b> name, work email address, role, department, and a password hash used for dashboard sign-in. The app does not need your plaintext password after sign-in.</li>
        <li><b>Workspace information:</b> tasks, assignments, due dates, priorities, comments, reminders, status updates, blocker details, and task activity history entered or imported into the workspace.</li>
        <li><b>Teams connection information:</b> when you choose to link Teams, the app stores identifiers for your Teams tenant and account, the Teams conversation reference needed to deliver messages, and the one-time link-code record. Link codes expire and are stored as hashes.</li>
        <li><b>Interaction information:</b> messages you send to the bot and the status details parsed from those messages may be stored with the related task.</li>
      </ul>
    </section>
    <section>
      <h2>How information is used</h2>
      <p>The app uses this information to authenticate users, show tasks to authorized workspace members, send task check-ins, process replies, update task status, and maintain audit history and in-app notifications. Workspace managers and administrators may be able to see team task details and status updates according to their app role.</p>
    </section>
    <section>
      <h2>Microsoft Teams and optional AI processing</h2>
      <p>If Teams integration is enabled, message content and routing information are exchanged with Microsoft Teams and the Bot Framework to deliver bot messages and process replies. Teams account linking is initiated by the user; an email address alone is not used as a message destination.</p>
      <p>If the workspace operator configures an Anthropic API key, the text of a status reply may be sent to Anthropic’s API to classify the task status and extract blocker or ETA details. If that integration is not configured or is unavailable, the app uses local rules-based parsing instead. Do not include sensitive information in a reply unless your organization has approved its processing by the configured services.</p>
    </section>
    <section>
      <h2>Storage, access, and retention</h2>
      <p>Workspace data is stored in the application database and is available to users according to their role. Data is retained while it remains in the workspace; this demonstration app does not currently provide a self-service account or data deletion feature. Ask the workspace administrator or project operator about access, correction, or deletion requests and applicable retention requirements.</p>
    </section>
    <section>
      <h2>Security and your choices</h2>
      <p>The app uses authenticated access for dashboard features and validates signed Bot Framework activities for the Teams activity endpoint. Security also depends on the environment where the app is deployed and the workspace operator’s configuration. You can choose not to connect Teams; ask your workspace administrator to unlink or remove your account if you no longer want Teams check-ins.</p>
    </section>
    <section>
      <h2>Contact</h2>
      <p>For questions about information in this workspace, contact the workspace administrator or the project operator who provided your access. The organization operating a deployed instance should replace this contact guidance with its approved privacy contact and any organization-specific disclosures before wider distribution.</p>
    </section>
    <p className="policy-disclaimer">This notice is a project-specific draft for a hackathon/demo. It is not legal advice. The organization deploying the app is responsible for reviewing and adapting it to its actual data practices and policies.</p>
  </div>;
}

function TermsOfUse() {
  return <div className="policy-sections">
    <p>These terms apply to your use of the Teams Status-Chasing Agent demonstration application (“the app”). By accessing the app, you agree to follow these terms and your organization’s applicable policies.</p>
    <section>
      <h2>Purpose and eligibility</h2>
      <p>The app helps an authorized workspace team track tasks and collect status updates, including through Microsoft Teams when that integration is enabled. Use it only if you are authorized by the workspace administrator or organization operating it.</p>
    </section>
    <section>
      <h2>Accounts and workspace information</h2>
      <p>You are responsible for protecting your sign-in credentials and for submitting information you are authorized to share. Do not upload or enter confidential, regulated, or personal information unless your organization has approved using this app and its configured services for that information.</p>
      <p>Workspace tasks, comments, replies, and status history may be visible to managers and administrators according to the app’s role-based access. Do not treat a Teams message or task update as private from authorized workspace leads.</p>
    </section>
    <section>
      <h2>Teams messages and automated processing</h2>
      <p>If you connect your Teams account, the app may send task check-ins and process your replies to update assigned tasks. The app may use automated parsing, including an optional external AI service configured by the workspace operator. Automated parsing can be incomplete or incorrect; review important updates and correct them in the app as needed.</p>
      <p>Do not rely on the app as the only channel for urgent, safety-critical, legal, or other high-impact decisions. Notification delivery can be delayed, blocked, or unavailable.</p>
    </section>
    <section>
      <h2>Acceptable use</h2>
      <ul>
        <li>Use the app only for lawful, work-related purposes approved by your organization.</li>
        <li>Do not attempt to access another user’s account or data, disrupt the service, or bypass security controls.</li>
        <li>Do not use the app to send unwanted, harassing, or misleading messages.</li>
        <li>Follow your organization’s rules for handling task, employee, and Teams information.</li>
      </ul>
    </section>
    <section>
      <h2>Availability and changes</h2>
      <p>This is a hackathon/demo application and may change, be interrupted, or be withdrawn. Features are provided for demonstration and collaboration, not as a guaranteed service. The workspace operator may suspend access or remove data when required by its policies.</p>
    </section>
    <section>
      <h2>Contact</h2>
      <p>For questions or access issues, contact the workspace administrator or project operator who provided your access. The organization operating a deployed instance should review these terms and replace this contact guidance with its approved contact and organization-specific terms before wider distribution.</p>
    </section>
    <p className="policy-disclaimer">This page is a project-specific draft for a hackathon/demo and is not legal advice. Obtain the deploying organization’s approval before using it as official terms of service.</p>
  </div>;
}

function Kpi({ label, value, icon, hint, tone }: { label: string; value: number; icon: React.ReactNode; hint: string; tone: string }) {
  return <div className="kpi-card"><div className="kpi-top"><span>{label}</span><span className={`kpi-icon ${tone}`}>{icon}</span></div><strong>{value}</strong><small>{hint}</small></div>;
}

function TaskTable({ tasks, users, loading, onOpen, onStatus }: {
  tasks: Task[]; users: User[]; loading: boolean; onOpen: (task: Task) => void; onStatus: (task: Task, status: string) => Promise<void>;
}) {
  const [savingId, setSavingId] = useState<number | null>(null);
  async function change(task: Task, status: string) {
    setSavingId(task.id);
    try { await onStatus(task, status); } finally { setSavingId(null); }
  }
  if (loading && tasks.length === 0) return <div className="table-state"><LoaderCircle className="spin" size={22} /> Loading tasks…</div>;
  if (!tasks.length) return <div className="table-state empty-state"><span className="empty-icon"><CheckCheck size={23} /></span><b>No tasks found</b><span>Try changing a filter or add a new task.</span></div>;
  return <div className="table-wrap"><table className="task-table"><thead><tr><th>TASK</th><th>ASSIGNEE</th><th>PRIORITY</th><th>DUE DATE</th><th>STATUS</th><th></th></tr></thead><tbody>
    {tasks.map((task) => {
      const isLate = task.status !== "COMPLETED" && task.due_date && task.due_date < new Date().toISOString().slice(0, 10);
      const assignee = users.find((person) => person.id === task.assignee_id);
      return <tr key={task.id} className={`${isLate ? "row-overdue" : ""} ${task.status === "COMPLETED" ? "row-complete" : ""}`} onClick={() => onOpen(task)}>
        <td><div className="task-cell"><span className={`task-check ${task.status === "COMPLETED" ? "checked" : ""}`}>{task.status === "COMPLETED" && <Check size={12} />}</span><div><b>{task.title}</b><small>{task.task_key} <span>·</span> {task.department}{task.progress_percent != null && <> <span>·</span> {task.progress_percent}%</>}</small></div></div></td>
        <td><div className="assignee-cell"><span className={`avatar table-avatar member-${(task.assignee_id || 0) % 6}`}>{initials(task.assignees || task.assignee || assignee?.name || "NA")}</span><span>{task.assignees || task.assignee || assignee?.name || "Unassigned"}</span></div></td>
        <td><span className={`priority-badge ${task.priority.toLowerCase()}`}><i />{priorityNames[task.priority] || task.priority}</span></td>
        <td><span className={isLate ? "due-late" : ""}>{task.due_date ? new Date(`${task.due_date}T12:00:00`).toLocaleDateString(undefined, { month: "short", day: "numeric" }) : "—"}</span>{isLate && <small className="late-label">Overdue</small>}</td>
        <td onClick={(event) => event.stopPropagation()}><select className={`status-select status-${task.status.toLowerCase()}`} value={task.status} disabled={savingId === task.id} onChange={(event) => void change(task, event.target.value)}>{Object.entries(statusNames).map(([value, name]) => <option value={value} key={value}>{name}</option>)}</select></td>
        <td><button className="row-more" aria-label={`Open ${task.title}`} onClick={(event) => { event.stopPropagation(); onOpen(task); }}><MoreHorizontal size={17} /></button></td>
      </tr>;
    })}
  </tbody></table></div>;
}

function TaskModal({ users, onClose, onSave }: { users: User[]; token: string; onClose: () => void; onSave: (input: Record<string, unknown>) => Promise<void> }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault(); setBusy(true); setError("");
    const form = new FormData(event.currentTarget);
    try {
      await onSave({ taskKey: form.get("taskKey"), title: form.get("title"), description: form.get("description"),
        assigneeIds: form.getAll("assigneeIds").map(Number).filter(Boolean), department: form.get("department"),
        priority: form.get("priority"), status: "NOT_STARTED", dueDate: form.get("dueDate") || null });
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Could not save task"); }
    finally { setBusy(false); }
  }
  return <Modal onClose={onClose}><div className="modal-head"><div><span className="modal-icon"><Plus size={18} /></span><div><h2>Create a task</h2><p>Make the next step clear for everyone.</p></div></div><button className="icon-btn" onClick={onClose}><X size={18} /></button></div>
    <form className="modal-form" onSubmit={(event) => void submit(event)}>{error && <div className="inline-error">{error}</div>}
      <label>Task name<input name="title" placeholder="e.g. Review rate table formatter PR" required maxLength={240} /></label>
      <div className="form-two"><label>Task ID<input name="taskKey" placeholder="e.g. PULSE-1021" required /></label><label>Assignees<select name="assigneeIds" multiple size={4} className="multi-assignee-select">{users.filter((person) => person.role === "EMPLOYEE").map((person) => <option key={person.id} value={person.id}>{person.name}</option>)}</select><small>Hold Ctrl/⌘ to select more than one employee.</small></label></div>
      <div className="form-two"><label>Priority<select name="priority" defaultValue="P3"><option value="P1">P1 · Critical</option><option value="P2">P2 · High</option><option value="P3">P3 · Medium</option><option value="P4">P4 · Low</option></select></label><label>Due date<input name="dueDate" type="date" /></label></div>
      <label>Team<input name="department" defaultValue="Product" /></label><label>Description<textarea name="description" rows={3} placeholder="What does done look like?" /></label>
      <div className="modal-actions"><button type="button" className="secondary-btn" onClick={onClose}>Cancel</button><button className="primary-btn" disabled={busy}>{busy && <LoaderCircle size={15} className="spin" />} Create task <ArrowRight size={15} /></button></div>
    </form>
  </Modal>;
}

function ImportModal({ token, onClose, onComplete }: { token: string; onClose: () => void; onComplete: () => void }) {
  const [file, setFile] = useState<File | null>(null);
  const [preview, setPreview] = useState<{ previewId: string; rows: Record<string, unknown>[]; rowCount: number; mapping: Record<string, string>; columns: string[] } | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  async function loadPreview() {
    if (!file) return;
    setBusy(true); setError("");
    const form = new FormData(); form.append("file", file);
    try { setPreview(await request<{ previewId: string; rows: Record<string, unknown>[]; rowCount: number; mapping: Record<string, string>; columns: string[] }>("/import/preview", token, { method: "POST", body: form })); }
    catch (reason) { setError(reason instanceof Error ? reason.message : "Could not read workbook"); }
    finally { setBusy(false); }
  }
  async function revalidateMapping() {
    if (!preview) return;
    setBusy(true); setError("");
    try {
      const result = await request<{ rows: Record<string, unknown>[]; rowCount: number }>(`/import/preview/${preview.previewId}`, token, {
        method: "POST", body: JSON.stringify(preview.mapping),
      });
      setPreview({ ...preview, rows: result.rows, rowCount: result.rowCount });
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Could not validate this column mapping"); }
    finally { setBusy(false); }
  }
  async function commit() {
    if (!preview) return;
    setBusy(true); setError("");
    try {
      const result = await request<{ upserted: number; errors: string[] }>(`/import/commit/${preview.previewId}`, token, { method: "POST", body: JSON.stringify(preview.mapping) });
      if (result.errors.length) setError(`${result.upserted} rows saved. ${result.errors.slice(0, 3).join(" · ")}`);
      else onComplete();
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Could not import workbook"); }
    finally { setBusy(false); }
  }
  return <Modal onClose={onClose}><div className="modal-head"><div><span className="modal-icon green-icon"><FileSpreadsheet size={18} /></span><div><h2>Import from Excel</h2><p>Preview and validate rows before they reach your task list.</p></div></div><button className="icon-btn" onClick={onClose}><X size={18} /></button></div>
    {!preview ? <div className="upload-drop"><input type="file" accept=".xlsx,.xls" onChange={(event) => setFile(event.target.files?.[0] || null)} /><span className="upload-symbol"><FileSpreadsheet size={23} /></span><b>{file?.name || "Choose an Excel workbook"}</b><small>Supports .xlsx and .xls files. Assigned employees receive an in-app notification after import; Teams delivery can be enabled later.</small><button className="primary-btn" onClick={() => void loadPreview()} disabled={!file || busy}>{busy ? <LoaderCircle size={16} className="spin" /> : null} Preview import</button></div> :
      <><div className="import-summary"><Check size={16} /> {preview.rowCount} rows found. Review or adjust the detected column mapping.</div>
        <div className="mapping-grid">{[["taskKey","Task ID"],["title","Title"],["description","Description"],["assignee","Assignee"],["priority","Priority"],["status","Tracker status"],["dueDate","Target delivery date"],["deliveryDate","Task delivery date"],["progress","Task progress (%)"],["trackerComments","Comments"],["department","Team"]].map(([field,label]) => <label key={field}>{label}<select value={preview.mapping[field] || ""} onChange={(event) => setPreview({ ...preview, mapping: { ...preview.mapping, [field]: event.target.value } })}><option value="">Not mapped</option>{preview.columns.map((column) => <option value={column} key={column}>{column}</option>)}</select></label>)}</div>
        <button className="secondary-btn validate-mapping" onClick={() => void revalidateMapping()} disabled={busy}><Filter size={14} /> Revalidate preview</button>
        <div className="import-table"><table><thead><tr><th>Task ID</th><th>Title</th><th>Assignee</th><th>Tracker status</th><th>Progress</th><th>Target delivery</th><th>Validation</th></tr></thead><tbody>{preview.rows.map((row, index) => <tr key={index}><td>{String(row.taskKey || "—")}</td><td>{String(row.title || "—")}</td><td>{String(row.assignee || "Unassigned")}</td><td>{String(row.status || "—")} {row.dashboardStatus ? `(${statusNames[String(row.dashboardStatus)] || String(row.dashboardStatus)})` : ""}</td><td>{String(row.progress || "—")}</td><td>{String(row.dueDate || "—")}</td><td>{Array.isArray(row.errors) && row.errors.length ? <span className="validation-error">{(row.errors as string[]).join(", ")}</span> : <span className="validation-ok">Ready</span>}</td></tr>)}</tbody></table></div><div className="import-hint">Existing Task IDs are updated in place. Blank fields preserve existing imported values. Slash-separated assignees are supported when each name matches an employee. Each assigned employee receives an in-app notification; no Teams setup is needed for these notifications.</div></>}
    {error && <div className="inline-error">{error}</div>}<div className="modal-actions"><button type="button" className="secondary-btn" onClick={onClose}>Cancel</button>{preview && <button className="primary-btn" disabled={busy} onClick={() => void commit()}>{busy && <LoaderCircle size={15} className="spin" />} Import {preview.rowCount} rows <ArrowRight size={15} /></button>}</div>
  </Modal>;
}

function TaskDetail({ task, token, users, canEdit, onClose, onRefresh }: { task: Task; token: string; users: User[]; canEdit: boolean; onClose: () => void; onRefresh: () => void }) {
  const [comments, setComments] = useState<Record<string, unknown>[]>([]);
  const [history, setHistory] = useState<Record<string, unknown>[]>([]);
  const [comment, setComment] = useState("");
  const [error, setError] = useState("");
  const [editing, setEditing] = useState(false);
  const [saving, setSaving] = useState(false);
  useEffect(() => {
    Promise.all([request<Record<string, unknown>[]>(`/tasks/${task.id}/comments`, token), request<Record<string, unknown>[]>(`/tasks/${task.id}/history`, token)])
      .then(([newComments, newHistory]) => { setComments(newComments); setHistory(newHistory); })
      .catch((reason) => setError(reason instanceof Error ? reason.message : "Could not load task activity"));
  }, [task.id, token]);
  async function addComment(event: FormEvent) {
    event.preventDefault();
    try {
      await request(`/tasks/${task.id}/comments`, token, { method: "POST", body: JSON.stringify({ body: comment }) });
      setComment("");
      setComments(await request<Record<string, unknown>[]>(`/tasks/${task.id}/comments`, token));
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Could not add comment"); }
  }
  async function saveTask(event: FormEvent<HTMLFormElement>) {
    event.preventDefault(); setSaving(true); setError("");
    const form = new FormData(event.currentTarget);
    try {
      await request(`/tasks/${task.id}`, token, { method: "PATCH", body: JSON.stringify({
        title: form.get("title"), description: form.get("description"),
        assigneeIds: form.getAll("assigneeIds").map(Number).filter(Boolean), department: form.get("department"),
        priority: form.get("priority"), dueDate: form.get("dueDate") || null, notes: form.get("notes"),
        deliveryDate: form.get("deliveryDate") || null,
        progressPercent: form.get("progressPercent") || null,
      }) });
      onRefresh();
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Could not save task changes"); }
    finally { setSaving(false); }
  }
  return <div className="drawer-backdrop" onMouseDown={(event) => event.target === event.currentTarget && onClose()}><aside className="detail-drawer"><div className="drawer-head"><span className="eyebrow">TASK DETAILS</span><div className="drawer-head-actions">{canEdit && <button className="text-button" onClick={() => setEditing((value) => !value)}>{editing ? "Cancel edit" : "Edit task"}</button>}<button className="icon-btn" onClick={onClose}><X size={18} /></button></div></div><div className="drawer-content"><span className="task-key-chip">{task.task_key}</span>{editing ? <form className="edit-task-form" onSubmit={(event) => void saveTask(event)}><label>Task name<input name="title" defaultValue={task.title} required /></label><div className="form-two"><label>Assignees<select name="assigneeIds" multiple size={5} className="multi-assignee-select" defaultValue={taskAssigneeIds(task).map(String)}>{users.filter((person) => person.role === "EMPLOYEE").map((person) => <option key={person.id} value={person.id}>{person.name}</option>)}</select><small>Hold Ctrl/⌘ to select more than one employee.</small></label><label>Priority<select name="priority" defaultValue={task.priority}>{Object.entries(priorityNames).map(([key, label]) => <option key={key} value={key}>{key} · {label}</option>)}</select></label></div><div className="form-two"><label>Target delivery date<input name="dueDate" type="date" defaultValue={task.due_date || ""} /></label><label>Task delivery date<input name="deliveryDate" type="date" defaultValue={task.delivery_date || ""} /></label></div><div className="form-two"><label>Progress (%)<input name="progressPercent" type="number" min="0" max="100" step="1" defaultValue={task.progress_percent ?? ""} /></label><label>Team<input name="department" defaultValue={task.department} /></label></div><label>Description<textarea name="description" rows={3} defaultValue={task.description || ""} /></label><label>Notes<textarea name="notes" rows={2} defaultValue={task.notes || ""} /></label><button className="primary-btn" disabled={saving}>{saving && <LoaderCircle size={14} className="spin" />} Save changes</button></form> : <><h2>{task.title}</h2><p className="drawer-description">{task.description || "No description added yet."}</p></>}<div className="drawer-pills"><span className={`priority-badge ${task.priority.toLowerCase()}`}><i />{priorityNames[task.priority]}</span><span className={`status-tag status-${task.status.toLowerCase()}`}>{statusNames[task.status]}</span></div>
    <div className="detail-grid"><div><small>ASSIGNED EMPLOYEES</small><b>{task.assignees || task.assignee || "Unassigned"}</b></div><div><small>TARGET DELIVERY</small><b>{task.due_date ? new Date(`${task.due_date}T12:00:00`).toLocaleDateString() : "Not set"}</b></div><div><small>DELIVERY DATE</small><b>{task.delivery_date ? new Date(`${task.delivery_date}T12:00:00`).toLocaleDateString() : "Not recorded"}</b></div><div><small>TRACKER STATUS</small><b>{task.tracker_status || statusNames[task.status] || task.status}</b></div>{task.progress_percent != null && <div><small>PROGRESS</small><b>{task.progress_percent}%</b></div>}<div><small>TEAM</small><b>{task.department}</b></div><div><small>LAST UPDATED</small><b>{task.last_updated ? new Date(task.last_updated).toLocaleString() : "Recently"}</b></div></div>
    {task.tracker_comments && <section className="drawer-section"><h3>Imported tracker comments</h3><p style={{ whiteSpace: "pre-wrap" }}>{task.tracker_comments}</p></section>}
    {task.blocker && <div className="blocker-box"><ShieldAlert size={16} /><div><b>Blocker</b><p>{task.blocker}</p></div></div>}
    <section className="drawer-section"><h3>Comments <span>{comments.length}</span></h3><form className="comment-form" onSubmit={(event) => void addComment(event)}><input value={comment} onChange={(event) => setComment(event.target.value)} placeholder="Add a comment…" required /><button className="send-comment" aria-label="Send comment"><Send size={15} /></button></form>{comments.length ? comments.map((entry, index) => <div className="comment-item" key={String(entry.id || index)}><span className="avatar table-avatar">{initials(String(entry.author || "User"))}</span><div><b>{String(entry.author)}</b><small>{new Date(String(entry.created_at)).toLocaleString()}</small><p>{String(entry.body)}</p></div></div>) : <p className="muted-empty">No comments yet — start the conversation.</p>}</section>
    <section className="drawer-section"><h3>Activity</h3>{history.length ? history.slice(0, 8).map((entry, index) => <div className="history-item" key={String(entry.id || index)}><span className="history-dot" /><div><b>{String(entry.details)}</b><small>{String(entry.actor || "Status Agent")} · {new Date(String(entry.created_at)).toLocaleString()}</small></div></div>) : <p className="muted-empty">No activity recorded yet.</p>}</section>
    {error && <div className="inline-error">{error}</div>}<button className="secondary-btn drawer-done" onClick={onRefresh}>Done</button></div></aside></div>;
}

function Simulator({ token, users, tasks, onRefresh }: { token: string; users: User[]; tasks: Task[]; onRefresh: () => void }) {
  const employees = users.filter((person) => person.role === "EMPLOYEE");
  const [userId, setUserId] = useState<number>(employees[0]?.id || 0);
  const [inbox, setInbox] = useState<Record<string, unknown>[]>([]);
  const [recorded, setRecorded] = useState<Record<string, unknown> | null>(null);
  const [selectedTask, setSelectedTask] = useState("");
  const [message, setMessage] = useState("");
  const [busy, setBusy] = useState(false);
  const [feedback, setFeedback] = useState("");
  const [error, setError] = useState("");
  const [blockedTask, setBlockedTask] = useState<{ taskId: string; owner: string } | null>(null);
  const endRef = useRef<HTMLDivElement>(null);
  const myTasks = tasks.filter((task) => taskAssigneeIds(task).includes(userId) && task.status !== "COMPLETED");
  const loadInbox = useCallback(async () => {
    if (!userId) return;
    try {
      const [messages, profile] = await Promise.all([
        request<Record<string, unknown>[]>(`/teams/simulator/inbox/${userId}`, token),
        request<Record<string, unknown>>(`/teams/simulator/recorded/${userId}`, token),
      ]);
      setInbox(messages); setRecorded(profile);
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Could not load simulator"); }
  }, [token, userId]);
  useEffect(() => { void loadInbox(); }, [loadInbox]);
  useEffect(() => { endRef.current?.scrollIntoView({ behavior: "smooth" }); }, [inbox.length]);
  async function sendPing() {
    setBusy(true); setFeedback(""); setError("");
    try {
      const result = await request<{ taskCount: number }>(`/teams/simulator/ping/${userId}`, token, { method: "POST" });
      setFeedback(`Check-in sent for ${result.taskCount} pending task${result.taskCount === 1 ? "" : "s"}.`);
      await loadInbox();
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Could not send check-in"); }
    finally { setBusy(false); }
  }
  async function sendReply(reply: string) {
    if (/^\/?what did you record\??$/i.test(reply.trim())) {
      setBusy(true); setError("");
      try {
        const response = await request<{ updates: Record<string, unknown>[] }>(`/teams/simulator/recorded/${userId}`, token);
        const updates = response.updates.slice(0, 3).map((entry) => `${String(entry.task_key)}: ${statusNames[String(entry.status)] || String(entry.status)}`);
        setFeedback(updates.length ? `Here’s what I recorded: ${updates.join(" · ")}` : "I haven’t recorded any status updates for you yet.");
        setMessage("");
      } catch (reason) { setError(reason instanceof Error ? reason.message : "Could not load recorded updates"); }
      finally { setBusy(false); }
      return;
    }
    if (!selectedTask) { setError("Choose which task this update is about."); return; }
    setBusy(true); setError(""); setFeedback("");
    try {
      const result = await request<{ recorded: { status: string; summary: string; blockerOwner: string } }>("/teams/simulator/reply", token, {
        method: "POST", body: JSON.stringify({ userId, taskId: Number(selectedTask), message: reply }),
      });
      setFeedback(`The agent recorded ${statusNames[result.recorded.status] || result.recorded.status.toLowerCase()}: “${result.recorded.summary}”`);
      setBlockedTask(result.recorded.status === "BLOCKED" ? { taskId: selectedTask, owner: result.recorded.blockerOwner || "" } : null);
      setMessage(""); await loadInbox(); onRefresh();
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Could not record reply"); }
    finally { setBusy(false); }
  }
  async function askBlockerOwner(event: FormEvent) {
    event.preventDefault();
    if (!blockedTask) return;
    const form = event.currentTarget as HTMLFormElement;
    const owner = new FormData(form).get("owner")?.toString() || "";
    setBusy(true); setError("");
    try {
      const response = await request<{ owner: string }>("/teams/simulator/ask-owner", token, {
        method: "POST", body: JSON.stringify({ userId, taskId: Number(blockedTask.taskId), owner }),
      });
      setFeedback(`I’ve asked ${response.owner} to help unblock this task and notified your lead.`);
      setBlockedTask(null); onRefresh();
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Could not contact the blocker owner"); }
    finally { setBusy(false); }
  }
  const profileUpdates = Array.isArray(recorded?.updates) ? recorded.updates as Record<string, unknown>[] : [];
  return <><section className="welcome-row simulator-title"><div><div className="eyebrow"><span className="online-dot" /> LOCAL TEAMS CHAT</div><h1>Try the conversation.</h1><p>Test real ping, reply, status parsing, and lead escalation without Azure.</p></div><span className="simulator-badge"><span /> SIMULATOR CONNECTED</span></section>
    <div className="sim-grid"><section className="panel chat-panel"><div className="chat-header"><div className="chat-brand"><span className="teams-mark">T</span><div><b>Teams Status-Chasing Agent</b><small>Bot · Personal chat</small></div></div><div className="chat-user-control"><span>Chat as</span><select value={userId} onChange={(event) => { setUserId(Number(event.target.value)); setSelectedTask(""); }} aria-label="Select employee">{employees.map((person) => <option key={person.id} value={person.id}>{person.name}</option>)}</select></div></div>
      <div className="chat-content"><div className="chat-day">TODAY</div>{!inbox.length ? <div className="chat-empty"><span className="empty-icon"><MessageCircle size={24} /></span><b>No check-ins yet</b><p>Send a check-in to see the agent message appear here.</p><button className="primary-btn" disabled={busy || myTasks.length === 0} onClick={() => void sendPing()}>{busy ? <LoaderCircle size={15} className="spin" /> : <Sparkles size={15} />} Send check-in</button></div> : [...new Map(inbox.map((entry) => [`${String(entry.message)}:${String(entry.sent_at)}`, entry])).values()].map((entry, index) => <div className="chat-message-row" key={String(entry.id || index)}><span className="bot-avatar"><Sparkles size={15} /></span><div className="message-body"><div className="message-meta"><b>Teams Status-Chasing Agent</b><small>{new Date(String(entry.sent_at)).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" })}</small></div><div className="message-bubble"><p>{String(entry.message).split("\n\n")[0]}</p><ul>{String(entry.message).split("\n\n")[1]?.split("\n").map((line, lineIndex) => <li key={lineIndex}>{line.replace(/^• /, "")}</li>)}</ul><p className="bubble-footer">Reply with a task ID and status, or choose a task below.</p></div>{Boolean(entry.replied_at) && <small className="reply-received"><Check size={12} /> Update recorded</small>}</div></div>)}<div ref={endRef} /></div>
      <div className="chat-reply"><div className="task-picker-row"><label>Update for<select value={selectedTask} onChange={(event) => setSelectedTask(event.target.value)}><option value="">Choose a task…</option>{myTasks.map((task) => <option value={task.id} key={task.id}>{task.task_key} · {task.title}</option>)}{tasks.filter((task) => taskAssigneeIds(task).includes(userId) && task.status === "COMPLETED").map((task) => <option value={task.id} key={task.id}>{task.task_key} · {task.title} (Completed)</option>)}</select></label><button className="send-ping-btn" onClick={() => void sendPing()} disabled={busy || !myTasks.length}><Sparkles size={14} /> Ping</button></div>
        <div className="quick-replies">{[["Done", "Done"], ["In progress", "In progress"], ["Blocked", "Blocked"], ["Need more time", "Need more time"]].map(([label, text]) => <button key={label} disabled={busy} onClick={() => void sendReply(text)}>{label}</button>)}</div>
        <form className="chat-input" onSubmit={(event) => { event.preventDefault(); if (message.trim()) void sendReply(message); }}><input value={message} onChange={(event) => setMessage(event.target.value)} placeholder="Write an update… e.g. waiting on test data" /><button aria-label="Send message" disabled={busy || !message.trim()}><Send size={17} /></button></form>
        {blockedTask && <form className="blocker-followup" onSubmit={(event) => void askBlockerOwner(event)}><div><b>Want me to ask {blockedTask.owner || "the blocker owner"} for it?</b><small>Enter a teammate's name or email to send a follow-up.</small></div><div className="blocker-followup-controls"><input name="owner" defaultValue={blockedTask.owner} placeholder="Name or email" required /><button className="primary-btn" disabled={busy}>Ask them</button><button type="button" className="icon-btn" onClick={() => setBlockedTask(null)} aria-label="Dismiss"><X size={15} /></button></div></form>}
        {feedback && <div className="sim-feedback"><Check size={14} />{feedback}</div>}{error && <div className="inline-error">{error}</div>}
      </div>
    </section>
    <aside className="sim-side"><section className="panel sim-assignee"><div className="panel-heading compact"><div><h2>Assignee</h2><p>Select a team member for this demo.</p></div></div><select className="member-select" value={userId} onChange={(event) => { setUserId(Number(event.target.value)); setSelectedTask(""); }}>{employees.map((person) => <option key={person.id} value={person.id}>{person.name}</option>)}</select><div className="privacy-note"><ShieldAlert size={15} /><span>Simulated personal chat. Only tasks assigned to this person are included.</span></div></section>
      <section className="panel recorded-panel"><div className="panel-heading compact"><div><h2>What the agent recorded</h2><p>Visible to the lead in the live board.</p></div><Activity size={17} className="muted-icon" /></div>{profileUpdates.length ? profileUpdates.slice(0, 4).map((entry, index) => <div className="recorded-item" key={index}><span className="recorded-state"><Check size={13} /></span><div><b>{String(entry.task_key)} · {statusNames[String(entry.status)] || String(entry.status)}</b><p>{String(entry.raw_reply)}</p><small>{new Date(String(entry.created_at)).toLocaleString()}</small></div></div>) : <div className="recorded-empty"><span className="empty-icon"><MessageCircle size={20} /></span><b>No updates recorded yet</b><small>Send a reply in chat to see it here.</small></div>}</section>
      <div className="transparency-card"><Sparkles size={16} /><p><b>Always transparent</b><br />The agent tells each person it’s collecting updates for their lead. Type “what did you record” to see stored updates.</p></div>
    </aside></div>
  </>;
}

function TeamsLinkModal({ token, linked, onClose }: {
  token: string; linked: boolean; onClose: () => void;
}) {
  const [code, setCode] = useState("");
  const [expiresAt, setExpiresAt] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  async function generateCode() {
    setBusy(true); setError("");
    try {
      const result = await request<{ code: string; expiresAt: string }>("/teams/link-code", token, { method: "POST" });
      setCode(result.code);
      setExpiresAt(result.expiresAt);
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Could not create a Teams link code"); }
    finally { setBusy(false); }
  }
  return <Modal onClose={onClose}>
    <div className="modal-head"><div><span className="modal-icon"><MessageCircle size={18} /></span><div><h2>{linked ? "Reconnect your Teams chat" : "Connect your Teams chat"}</h2><p>Link your signed-in workspace account to your personal bot chat.</p></div></div><button className="icon-btn" onClick={onClose}><X size={17} /></button></div>
    {!code ? <div className="teams-link-content">
      <p>Generate a short-lived, single-use code. Open the bot in Teams and send <b>/link YOUR-CODE</b> before it expires.</p>
      {error && <div className="inline-error">{error}</div>}
      <button className="primary-btn" disabled={busy} onClick={() => void generateCode()}>{busy && <LoaderCircle size={14} className="spin" />} Generate one-time code</button>
    </div> : <div className="teams-link-content">
      <p>In Microsoft Teams, open the bot’s <b>personal chat</b> and send this command:</p>
      <code className="teams-link-code">/link {code}</code>
      <small className="teams-link-expiry">Expires {new Date(expiresAt).toLocaleTimeString()} · usable once</small>
      <p className="teams-link-safety">The code is bound to this signed-in account and the configured Microsoft 365 tenant. It is not your app secret.</p>
      <div className="modal-actions"><button className="secondary-btn" onClick={() => setCode("")}>Generate another</button><button className="primary-btn" onClick={onClose}>Done</button></div>
    </div>}
  </Modal>;
}

function StatusBoard({ tasks, escalationsToken }: { tasks: Task[]; escalationsToken: string }) {
  const [escalations, setEscalations] = useState<Record<string, unknown>[]>([]);
  const [silentAssignees, setSilentAssignees] = useState<Record<string, unknown>[]>([]);
  const [error, setError] = useState("");
  useEffect(() => {
    Promise.all([
      request<Record<string, unknown>[]>("/teams/simulator/escalations", escalationsToken),
      request<Record<string, unknown>[]>("/teams/simulator/silence", escalationsToken),
    ]).then(([recentEscalations, silent]) => { setEscalations(recentEscalations); setSilentAssignees(silent); })
      .catch((reason) => setError(reason instanceof Error ? reason.message : "Could not load the status board"));
  }, [escalationsToken, tasks]);
  const blocked = tasks.filter((task) => task.status === "BLOCKED");
  const atRisk = tasks.filter((task) => task.status !== "COMPLETED" && task.due_date && task.due_date < new Date().toISOString().slice(0, 10));
  return <><section className="welcome-row"><div><div className="eyebrow"><span className="online-dot" /> LIVE TEAM STATUS</div><h1>Status board</h1><p>A live view of blockers, at-risk work, and escalations.</p></div><span className="live-label"><span /> UPDATING LIVE</span></section>
    {error && <div className="inline-error">{error}</div>}<div className="board-kpis"><Kpi label="Blocked" value={blocked.length} icon={<ShieldAlert size={17} />} hint="Needs help to move" tone="red" /><Kpi label="Waiting on reply" value={silentAssignees.length} icon={<Clock3 size={17} />} hint="People with unanswered pings" tone="orange" /><Kpi label="At risk" value={atRisk.length} icon={<Activity size={17} />} hint="Past target date" tone="violet" /><Kpi label="Escalations" value={escalations.length} icon={<ArrowUpIcon />} hint="Raised to the lead" tone="blue" /></div>
    <div className="board-columns"><section className="panel board-panel"><div className="panel-heading"><div><h2>Needs attention</h2><p>Blocked and at-risk tasks surfaced by the agent.</p></div><span className="counter-chip">{blocked.length + atRisk.length}</span></div>{[...blocked, ...atRisk.filter((task) => !blocked.includes(task))].slice(0, 12).map((task) => <div className="board-task" key={task.id}><span className={`board-task-icon ${task.status === "BLOCKED" ? "red-soft" : "orange"}`}>{task.status === "BLOCKED" ? <ShieldAlert size={16} /> : <Clock3 size={16} />}</span><div><b>{task.title}</b><small>{task.task_key} · {task.assignees || task.assignee} · due {task.due_date}{task.progress_percent != null ? ` · ${task.progress_percent}%` : ""}</small>{task.blocker && <p>{task.blocker}</p>}</div><span className={`priority-badge ${task.priority.toLowerCase()}`}><i />{task.priority}</span></div>)}{!blocked.length && !atRisk.length && <div className="recorded-empty"><b>All clear</b><small>No blocked or overdue tasks right now.</small></div>}</section>
      <section className="panel board-panel"><div className="panel-heading"><div><h2>Waiting on a reply</h2><p>Assignees with a check-in that is still unanswered.</p></div><span className="counter-chip">{silentAssignees.length}</span></div>{silentAssignees.length ? silentAssignees.map((entry, index) => <div className="escalation-item" key={String(entry.id || index)}><span className="board-task-icon orange"><Clock3 size={16} /></span><div><b>{String(entry.name)} · {String(entry.pending_count)} {Number(entry.pending_count) === 1 ? "task" : "tasks"}</b><p>Waiting since {new Date(String(entry.waiting_since)).toLocaleString()}</p></div></div>) : <div className="recorded-empty"><span className="empty-icon"><Check size={20} /></span><b>Everyone has replied</b><small>No open status check-ins right now.</small></div>}</section>
      <section className="panel board-panel"><div className="panel-heading"><div><h2>Escalations</h2><p>Tasks raised to your team lead.</p></div><span className="counter-chip">{escalations.length}</span></div>{escalations.length ? escalations.map((entry, index) => <div className="escalation-item" key={String(entry.id || index)}><span className="escalation-icon"><ShieldAlert size={16} /></span><div><b>{String(entry.task_key)} · {String(entry.title)}</b><p>{String(entry.reason)} — {String(entry.assignee)}</p><small>{new Date(String(entry.escalated_at)).toLocaleString()}</small></div></div>) : <div className="recorded-empty"><span className="empty-icon"><Check size={20} /></span><b>No escalations</b><small>Quiet inbox, happy team.</small></div>}</section></div>
  </>;
}

function ArrowUpIcon() { return <ArrowRight size={17} />; }

function Notifications({ token, notifications, onRefresh }: { token: string; notifications: Record<string, unknown>[]; onRefresh: () => void }) {
  const [error, setError] = useState("");
  async function markRead(id: unknown) {
    try { await request(`/notifications/${id}/read`, token, { method: "POST" }); onRefresh(); }
    catch (reason) { setError(reason instanceof Error ? reason.message : "Could not update notification"); }
  }
  return <><section className="welcome-row"><div><div className="eyebrow">YOUR UPDATES</div><h1>Notifications</h1><p>Assignments, status changes, and reminders in one place.</p></div></section>{error && <div className="inline-error">{error}</div>}<section className="panel notification-list">{notifications.length ? notifications.map((item, index) => <div className={`notification-row ${item.read ? "" : "unread"}`} key={String(item.id || index)}><span className="notification-icon"><Bell size={17} /></span><div><b>{String(item.message)}</b><small>{new Date(String(item.created_at)).toLocaleString()}</small></div>{item.read ? <span className="read-label">Read</span> : <button className="text-button" onClick={() => void markRead(item.id)}>Mark read</button>}</div>) : <div className="table-state empty-state"><span className="empty-icon"><Bell size={22} /></span><b>You’re all caught up</b><span>New updates will show up here.</span></div>}</section></>;
}

