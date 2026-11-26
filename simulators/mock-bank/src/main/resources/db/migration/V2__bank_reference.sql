ALTER TABLE bank_order ADD COLUMN bank_ref uuid NOT NULL DEFAULT gen_random_uuid() UNIQUE;
