ALTER TABLE delegations
    ADD COLUMN delegate_name VARCHAR(50) NULL,
    ADD COLUMN relationship VARCHAR(20) NULL,
    ADD COLUMN responded_at DATETIME(6) NULL;

UPDATE delegations d
    JOIN users u ON d.delegate_id = u.id
    SET d.delegate_name = u.name;

UPDATE delegations
SET responded_at = updated_at
WHERE status IN ('ACTIVE', 'REJECTED');

ALTER TABLE delegations
    MODIFY COLUMN delegate_name VARCHAR(50) NOT NULL;

ALTER TABLE delegations
    ADD CONSTRAINT chk_delegations_relationship
        CHECK (
            relationship IS NULL
                OR relationship IN (
                                    'FAMILY',
                                    'FRIEND',
                                    'NEIGHBOR',
                                    'ACQUAINTANCE',
                                    'OTHER'
                )
            );
