ALTER TABLE tasks
  ADD COLUMN delivery_date DATE,
  ADD COLUMN progress_percent INTEGER CHECK (progress_percent BETWEEN 0 AND 100),
  ADD COLUMN tracker_status VARCHAR(160),
  ADD COLUMN tracker_comments TEXT;
