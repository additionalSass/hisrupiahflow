CREATE TABLE bank_account(owner_id uuid PRIMARY KEY,balance bigint NOT NULL CHECK(balance>=0));
CREATE TABLE bank_order(ref uuid PRIMARY KEY,owner_id uuid NOT NULL REFERENCES bank_account,
 kind text NOT NULL CHECK(kind IN ('TOPUP','PAYOUT')),amount bigint NOT NULL CHECK(amount>0),
 beneficiary text NOT NULL, scenario text NOT NULL, token text NOT NULL UNIQUE,status text NOT NULL DEFAULT 'PENDING',
 expires_at timestamptz NOT NULL DEFAULT now()+interval '15 minutes',created_at timestamptz NOT NULL DEFAULT now());
CREATE TABLE movement(id uuid PRIMARY KEY,ref uuid REFERENCES bank_order,owner_id uuid NOT NULL REFERENCES bank_account,
 kind text NOT NULL CHECK(kind IN ('OPENING','TOPUP','PAYOUT','RETURN')),amount bigint NOT NULL CHECK(amount>0),
 booked_at timestamptz NOT NULL DEFAULT now(), UNIQUE(ref,kind));
CREATE TABLE bank_event(id uuid PRIMARY KEY,ref uuid REFERENCES bank_order,version integer NOT NULL,payload text NOT NULL,
 deliveries integer NOT NULL DEFAULT 0, required integer NOT NULL DEFAULT 1, attempts integer DEFAULT 0,
 due timestamptz NOT NULL DEFAULT now(), lease uuid, done boolean DEFAULT false, UNIQUE(ref,version));
CREATE INDEX bank_deliver ON bank_event(due) WHERE NOT done;
CREATE INDEX movement_day ON movement(booked_at);
INSERT INTO bank_account SELECT id,15000000 FROM (VALUES
 ('00000000-0000-4000-8000-000000000001'::uuid),('00000000-0000-4000-8000-000000000002'::uuid),
 ('00000000-0000-4000-8000-000000000003'::uuid),('00000000-0000-4000-8000-000000000004'::uuid)) u(id);
INSERT INTO movement SELECT gen_random_uuid(),null,owner_id,'OPENING',balance,now() FROM bank_account;
