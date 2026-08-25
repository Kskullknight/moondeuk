CREATE TABLE invite_code (
    member_id VARCHAR(36) NOT NULL,
    code VARCHAR(8) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (member_id),
    CONSTRAINT uk_invite_code_code UNIQUE (code)
);

CREATE TABLE invite_redemption (
    id BIGINT NOT NULL AUTO_INCREMENT,
    inviter_member_id VARCHAR(36) NULL,
    invitee_member_id VARCHAR(36) NULL,
    invitee_subject_hash VARCHAR(64) NOT NULL,
    code VARCHAR(8) NOT NULL,
    redeemed_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_invite_redemption_invitee UNIQUE (invitee_member_id),
    CONSTRAINT uk_invite_redemption_subject_hash UNIQUE (invitee_subject_hash)
);

CREATE INDEX idx_invite_redemption_inviter ON invite_redemption (inviter_member_id);
