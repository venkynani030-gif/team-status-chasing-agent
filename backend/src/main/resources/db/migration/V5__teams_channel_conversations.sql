CREATE TABLE teams_channel_conversations (
  tenant_id VARCHAR(128) NOT NULL,
  team_id VARCHAR(256) NOT NULL,
  channel_id VARCHAR(256) NOT NULL,
  conversation_ref TEXT NOT NULL,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, team_id, channel_id)
);
