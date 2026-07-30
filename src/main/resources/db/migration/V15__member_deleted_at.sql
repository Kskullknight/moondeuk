ALTER TABLE member ADD COLUMN deleted_at DATETIME(6) NULL;
CREATE INDEX idx_member_deleted_at ON member (deleted_at);
