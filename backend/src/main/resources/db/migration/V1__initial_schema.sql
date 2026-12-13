CREATE TABLE users (
  id BIGSERIAL PRIMARY KEY,
  display_name VARCHAR(120) NOT NULL,
  email VARCHAR(255) NOT NULL UNIQUE,
  password_hash VARCHAR(255) NOT NULL,
  role VARCHAR(20) NOT NULL CHECK (role IN ('ADMIN','MANAGER','EMPLOYEE')),
  department VARCHAR(120) NOT NULL DEFAULT 'Product',
  timezone VARCHAR(80) NOT NULL DEFAULT 'UTC',
  teams_conversation_ref TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE tasks (
  id BIGSERIAL PRIMARY KEY,
  task_key VARCHAR(80) NOT NULL UNIQUE,
  title VARCHAR(240) NOT NULL,
  description TEXT,
  assignee_id BIGINT REFERENCES users(id),
  assigned_by_id BIGINT REFERENCES users(id),
  department VARCHAR(120) NOT NULL DEFAULT 'Product',
  priority VARCHAR(2) NOT NULL DEFAULT 'P3' CHECK (priority IN ('P1','P2','P3','P4')),
  status VARCHAR(24) NOT NULL DEFAULT 'NOT_STARTED'
    CHECK (status IN ('NOT_STARTED','IN_PROGRESS','ON_HOLD','BLOCKED','COMPLETED')),
  start_date DATE,
  due_date DATE,
  reminder_at TIMESTAMPTZ,
  notes TEXT,
  blocker TEXT,
  blocker_owner VARCHAR(120),
  eta DATE,
  last_updated TIMESTAMPTZ NOT NULL DEFAULT now(),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_tasks_assignee_status ON tasks(assignee_id, status);
CREATE INDEX idx_tasks_due_date ON tasks(due_date);

CREATE TABLE status_updates (
  id BIGSERIAL PRIMARY KEY,
  task_id BIGINT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
  user_id BIGINT REFERENCES users(id),
  source VARCHAR(20) NOT NULL CHECK (source IN ('DASHBOARD','TEAMS')),
  raw_reply TEXT NOT NULL,
  status VARCHAR(24) NOT NULL,
  blocker TEXT,
  blocker_owner VARCHAR(120),
  new_eta DATE,
  confidence DOUBLE PRECISION NOT NULL DEFAULT 1,
  summary TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE reminders (
  id BIGSERIAL PRIMARY KEY,
  task_id BIGINT REFERENCES tasks(id) ON DELETE CASCADE,
  user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  title VARCHAR(240) NOT NULL,
  remind_at TIMESTAMPTZ NOT NULL,
  recurrence VARCHAR(20) NOT NULL DEFAULT 'NONE',
  completed BOOLEAN NOT NULL DEFAULT false
);
CREATE INDEX idx_reminders_due ON reminders(remind_at) WHERE completed = false;
CREATE TABLE comments (
  id BIGSERIAL PRIMARY KEY,
  task_id BIGINT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
  author_id BIGINT NOT NULL REFERENCES users(id),
  body TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE task_history (
  id BIGSERIAL PRIMARY KEY,
  task_id BIGINT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
  actor_id BIGINT REFERENCES users(id),
  action VARCHAR(80) NOT NULL,
  details TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE notifications (
  id BIGSERIAL PRIMARY KEY,
  user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  task_id BIGINT REFERENCES tasks(id) ON DELETE CASCADE,
  channel VARCHAR(20) NOT NULL DEFAULT 'IN_APP',
  message TEXT NOT NULL,
  read BOOLEAN NOT NULL DEFAULT false,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE escalation_events (
  id BIGSERIAL PRIMARY KEY,
  task_id BIGINT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
  assignee_id BIGINT REFERENCES users(id),
  lead_id BIGINT REFERENCES users(id),
  reason VARCHAR(240) NOT NULL,
  escalated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  resolved BOOLEAN NOT NULL DEFAULT false
);
