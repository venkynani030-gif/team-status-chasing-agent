ALTER TABLE users
  ADD COLUMN teams_aad_object_id VARCHAR(128),
  ADD COLUMN teams_tenant_id VARCHAR(128);

CREATE UNIQUE INDEX uq_users_teams_identity
  ON users(teams_tenant_id, teams_aad_object_id)
  WHERE teams_tenant_id IS NOT NULL AND teams_aad_object_id IS NOT NULL;

CREATE TABLE teams_link_codes (
  token_hash CHAR(64) PRIMARY KEY,
  user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  expires_at TIMESTAMPTZ NOT NULL,
  consumed_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_teams_link_codes_user_expires
  ON teams_link_codes(user_id, expires_at DESC)
  WHERE consumed_at IS NULL;

CREATE UNIQUE INDEX uq_teams_link_codes_one_active_per_user
  ON teams_link_codes(user_id)
  WHERE consumed_at IS NULL;

CREATE TABLE teams_inbound_activities (
  tenant_id VARCHAR(128) NOT NULL,
  aad_object_id VARCHAR(128) NOT NULL,
  activity_id VARCHAR(256) NOT NULL,
  user_id BIGINT REFERENCES users(id) ON DELETE SET NULL,
  response_text TEXT NOT NULL DEFAULT '',
  processed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, aad_object_id, activity_id)
);
