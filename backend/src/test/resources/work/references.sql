CREATE TABLE test_reads (token_id BIGINT NOT NULL);
INSERT INTO life_entries(id,public_id,owner_id,category,label_ciphertext,value_ciphertext,created_at,updated_at)
VALUES (11,'le_A',11,'HOME','dummy-label','dummy-value',NOW(),NOW()),
       (12,'le_B',11,'HOME','other-label','other-value',NOW(),NOW());
