CREATE TABLE agent_pings (
  id BIGSERIAL PRIMARY KEY,
  user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  task_id BIGINT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
  sent_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  replied_at TIMESTAMPTZ,
  escalated_at TIMESTAMPTZ,
  message TEXT NOT NULL
);
CREATE INDEX idx_agent_pings_user_sent ON agent_pings(user_id, sent_at DESC);
CREATE UNIQUE INDEX uq_escalation_unresolved_task ON escalation_events(task_id) WHERE resolved=false;
