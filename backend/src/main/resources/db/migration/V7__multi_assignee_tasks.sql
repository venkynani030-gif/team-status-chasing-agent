CREATE TABLE task_assignees (
  task_id BIGINT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
  user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  assigned_by_id BIGINT REFERENCES users(id),
  assigned_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (task_id, user_id)
);

INSERT INTO task_assignees(task_id, user_id, assigned_by_id)
SELECT id, assignee_id, assigned_by_id
FROM tasks
WHERE assignee_id IS NOT NULL
ON CONFLICT DO NOTHING;

CREATE INDEX idx_task_assignees_user ON task_assignees(user_id, task_id);

ALTER TABLE status_updates
  ADD COLUMN progress_percent INTEGER CHECK (progress_percent BETWEEN 0 AND 100);
