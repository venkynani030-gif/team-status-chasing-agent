CREATE UNIQUE INDEX uq_tasks_task_key_ci ON tasks (lower(task_key));
