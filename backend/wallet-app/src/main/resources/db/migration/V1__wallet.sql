CREATE TABLE app_user (
    id uuid PRIMARY KEY, handle text UNIQUE NOT NULL, display_name text NOT NULL,
    email text UNIQUE NOT NULL, is_admin boolean NOT NULL DEFAULT false
);
INSERT INTO app_user VALUES
('00000000-0000-4000-8000-000000000001','johnny','Johnny Cetar','johnny@example.test',false),
('00000000-0000-4000-8000-000000000002','sari','Sari Putri','sari@example.test',false),
('00000000-0000-4000-8000-000000000003','budi','Budi Santoso','budi@example.test',false),
('00000000-0000-4000-8000-000000000004','admin','Wallet Administrator','admin@example.test',true);
CREATE TABLE wallet (
    id uuid PRIMARY KEY REFERENCES app_user, number varchar(12) NOT NULL UNIQUE CHECK(number ~ '^71[0-9]{10}$'),
    receive_token text NOT NULL UNIQUE, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE wallet_position (
    wallet_id uuid PRIMARY KEY REFERENCES wallet, available bigint NOT NULL DEFAULT 0 CHECK(available>=0),
    held bigint NOT NULL DEFAULT 0 CHECK(held>=0), version bigint NOT NULL DEFAULT 0
);
CREATE TABLE ledger_account (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(), wallet_id uuid REFERENCES wallet,
    purpose text NOT NULL CHECK(purpose IN ('AVAILABLE','HELD','CLEARING')),
    CHECK ((wallet_id IS NULL)=(purpose='CLEARING')), UNIQUE NULLS NOT DISTINCT(wallet_id,purpose)
);
INSERT INTO ledger_account(purpose) VALUES('CLEARING');
CREATE TABLE payment (
    id uuid PRIMARY KEY, kind text NOT NULL CHECK(kind IN ('P2P','TOPUP','PAYOUT','REFUND','RETURN')),
    owner_id uuid NOT NULL REFERENCES wallet, recipient_id uuid REFERENCES wallet, amount bigint NOT NULL CHECK(amount>0),
    currency text NOT NULL DEFAULT 'IDR' CHECK(currency='IDR'), method text NOT NULL, state text NOT NULL,
    original_id uuid REFERENCES payment, qr_snapshot text, beneficiary text, bank_token text,
    scenario text NOT NULL DEFAULT 'NORMAL', quota_date date, external_movement uuid UNIQUE, booked_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL DEFAULT now()+interval '10 minutes',
    CHECK ((kind IN ('P2P','REFUND'))=(recipient_id IS NOT NULL)), CHECK(recipient_id<>owner_id)
);
CREATE UNIQUE INDEX one_refund ON payment(original_id,kind) WHERE kind='REFUND' AND state='POSTED';
CREATE UNIQUE INDEX one_return ON payment(original_id) WHERE kind='RETURN';
CREATE INDEX payment_owner ON payment(owner_id,created_at DESC,id DESC);
CREATE INDEX payment_recipient ON payment(recipient_id,created_at DESC,id DESC) WHERE recipient_id IS NOT NULL;
CREATE TABLE state_event (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, payment_id uuid NOT NULL REFERENCES payment,
    state text NOT NULL, at timestamptz NOT NULL DEFAULT now()
);
CREATE FUNCTION record_state() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF TG_OP='INSERT' OR NEW.state IS DISTINCT FROM OLD.state THEN
   INSERT INTO state_event(payment_id,state) VALUES(NEW.id,NEW.state);
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER state_log AFTER INSERT OR UPDATE ON payment FOR EACH ROW EXECUTE FUNCTION record_state();
CREATE TABLE journal (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(), payment_id uuid NOT NULL REFERENCES payment,
    effect text NOT NULL CHECK(effect IN ('CREDIT','TRANSFER','HOLD','CAPTURE','RELEASE','REFUND','RETURN')),
    at timestamptz NOT NULL DEFAULT now(), UNIQUE(payment_id,effect)
);
CREATE UNIQUE INDEX one_hold_resolution ON journal(payment_id) WHERE effect IN ('CAPTURE','RELEASE');
CREATE TABLE journal_line (
    journal_id uuid NOT NULL REFERENCES journal, account_id uuid NOT NULL REFERENCES ledger_account,
    side char(1) NOT NULL CHECK(side IN ('D','C')), amount bigint NOT NULL CHECK(amount>0),
    currency char(3) NOT NULL DEFAULT 'IDR' CHECK(currency='IDR'), PRIMARY KEY(journal_id,account_id)
);
CREATE INDEX line_by_account ON journal_line(account_id,journal_id);
CREATE FUNCTION check_journal() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE target uuid; count_lines integer; net numeric;
BEGIN
 IF TG_TABLE_NAME='journal' THEN target:=NEW.id; ELSE target:=NEW.journal_id; END IF;
 SELECT count(*),sum(CASE WHEN side='D' THEN amount::numeric ELSE -amount::numeric END)
 INTO count_lines,net FROM journal_line WHERE journal_id=target;
 IF count_lines<2 OR net<>0 THEN RAISE EXCEPTION 'Unbalanced journal %',target; END IF;
 RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER journal_complete AFTER INSERT ON journal DEFERRABLE INITIALLY DEFERRED
 FOR EACH ROW EXECUTE FUNCTION check_journal();
CREATE CONSTRAINT TRIGGER lines_balance AFTER INSERT ON journal_line DEFERRABLE INITIALLY DEFERRED
 FOR EACH ROW EXECUTE FUNCTION check_journal();
CREATE TABLE limit_day (
    wallet_id uuid REFERENCES wallet, day date NOT NULL, used bigint NOT NULL DEFAULT 0 CHECK(used>=0),
    reserved bigint NOT NULL DEFAULT 0 CHECK(reserved>=0), PRIMARY KEY(wallet_id,day)
);
CREATE TABLE command_key (
    actor uuid REFERENCES app_user, operation text, key text, digest text NOT NULL,
    status integer, result jsonb, PRIMARY KEY(actor,operation,key)
);
CREATE TABLE otp_challenge (
    id uuid PRIMARY KEY, actor uuid REFERENCES app_user, session_binding text NOT NULL, purpose text NOT NULL,
    intent uuid REFERENCES payment, digest text NOT NULL, attempts integer NOT NULL DEFAULT 0,
    expires_at timestamptz NOT NULL, created_at timestamptz DEFAULT now(), verified boolean DEFAULT false,
    consumed boolean DEFAULT false
);
CREATE INDEX otp_binding ON otp_challenge(actor,session_binding,purpose,created_at DESC);
CREATE TABLE resolution (
    handle text PRIMARY KEY, actor uuid REFERENCES wallet, recipient uuid REFERENCES wallet,
    method text NOT NULL, qr_snapshot text, expires_at timestamptz NOT NULL
);
CREATE TABLE rail_job (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, payment_id uuid NOT NULL REFERENCES payment,
    kind text NOT NULL, status text NOT NULL DEFAULT 'READY', attempts integer NOT NULL DEFAULT 0,
    due timestamptz NOT NULL DEFAULT now(), lease uuid, last_error text, UNIQUE(payment_id,kind)
);
CREATE INDEX rail_due ON rail_job(due,id) WHERE status IN ('READY','LEASED');
CREATE TABLE provider_inbox (
    event_id uuid PRIMARY KEY, payment_ref uuid NOT NULL, digest text NOT NULL, payload text NOT NULL,
    status text NOT NULL DEFAULT 'NEW', attempts int NOT NULL DEFAULT 0, due timestamptz NOT NULL DEFAULT now(),
    note text, received_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX inbox_due ON provider_inbox(due) WHERE status='NEW';
CREATE TABLE delivery_nonce (nonce text PRIMARY KEY, digest text NOT NULL, at timestamptz DEFAULT now());
CREATE TABLE discrepancy_event(id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, ref text, reason text NOT NULL, at timestamptz DEFAULT now());
CREATE TABLE dispute(id uuid PRIMARY KEY DEFAULT gen_random_uuid(), payment_id uuid REFERENCES payment, reporter uuid REFERENCES app_user,
 reason text NOT NULL, status text NOT NULL DEFAULT 'OPEN', review text, reviewer uuid REFERENCES app_user, at timestamptz DEFAULT now());
CREATE TABLE audit(id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, actor uuid REFERENCES app_user, action text NOT NULL, ref text, reason text, at timestamptz DEFAULT now());
CREATE TABLE recon_run(id uuid PRIMARY KEY, day date NOT NULL, fingerprint text NOT NULL UNIQUE, revision text NOT NULL,
 source text NOT NULL, input_csv text NOT NULL, manifest jsonb NOT NULL, snapshot jsonb NOT NULL, at timestamptz DEFAULT now());
CREATE TABLE finding(id uuid PRIMARY KEY DEFAULT gen_random_uuid(), run_id uuid REFERENCES recon_run, kind text NOT NULL,
 reference text, expected text, actual text, status text DEFAULT 'OPEN', review text, reviewer uuid REFERENCES app_user);
CREATE INDEX finding_run ON finding(run_id,status);
CREATE INDEX bank_booking ON payment(booked_at) WHERE external_movement IS NOT NULL;
CREATE FUNCTION open_wallet(actor uuid, public_no text, token text) RETURNS void
 LANGUAGE plpgsql SECURITY DEFINER SET search_path=public,pg_temp AS $$
BEGIN
 INSERT INTO wallet(id,number,receive_token) VALUES(actor,public_no,token) ON CONFLICT(id) DO NOTHING;
 INSERT INTO wallet_position(wallet_id) VALUES(actor) ON CONFLICT DO NOTHING;
 INSERT INTO ledger_account(wallet_id,purpose) VALUES(actor,'AVAILABLE'),(actor,'HELD') ON CONFLICT DO NOTHING;
END $$;
CREATE FUNCTION lock_wallets(a uuid,b uuid) RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path=public,pg_temp AS $$
BEGIN
 PERFORM wallet_id FROM wallet_position WHERE wallet_id IN (a,b) ORDER BY wallet_id FOR UPDATE;
END $$;
CREATE FUNCTION post_effect(p_id uuid, e text) RETURNS uuid LANGUAGE plpgsql SECURITY DEFINER SET search_path=public,pg_temp AS $$
DECLARE p payment%ROWTYPE; dr uuid; cr uuid; jid uuid; da uuid; ca uuid;
        dp text; cp text;
BEGIN
 SELECT * INTO STRICT p FROM payment WHERE id=p_id FOR UPDATE;
 PERFORM lock_wallets(p.owner_id,p.recipient_id);
 IF e='CREDIT' AND p.kind='TOPUP' AND p.state='PENDING' THEN dp:='CLEARING'; cp:='AVAILABLE'; ca:=p.owner_id;
 ELSIF e IN ('TRANSFER','REFUND') AND ((e='TRANSFER' AND p.kind='P2P') OR (e='REFUND' AND p.kind='REFUND')) AND p.state='PREPARED'
 THEN dp:='AVAILABLE'; cp:='AVAILABLE'; da:=p.owner_id; ca:=p.recipient_id;
 ELSIF e='HOLD' AND p.kind='PAYOUT' AND p.state='PREPARED' THEN dp:='AVAILABLE'; cp:='HELD'; da:=p.owner_id; ca:=da;
 ELSIF e IN ('RELEASE','CAPTURE') AND p.kind='PAYOUT' AND p.state IN ('HELD','SUBMITTED') AND EXISTS(SELECT FROM journal WHERE payment_id=p_id AND effect='HOLD')
 THEN dp:='HELD'; da:=p.owner_id; IF e='CAPTURE' THEN cp:='CLEARING'; ELSE cp:='AVAILABLE'; ca:=da; END IF;
 ELSIF e='RETURN' AND p.kind='RETURN' AND p.state='PENDING' THEN dp:='CLEARING'; cp:='AVAILABLE'; ca:=p.owner_id;
 ELSE RAISE EXCEPTION 'Illegal financial effect % on % (%)',e,p.kind,p.state; END IF;
 SELECT id INTO STRICT dr FROM ledger_account WHERE purpose=dp AND wallet_id IS NOT DISTINCT FROM da;
 SELECT id INTO STRICT cr FROM ledger_account WHERE purpose=cp AND wallet_id IS NOT DISTINCT FROM ca;
 INSERT INTO journal(payment_id,effect) VALUES(p_id,e) RETURNING id INTO jid;
 INSERT INTO journal_line(journal_id,account_id,side,amount) VALUES(jid,dr,'D',p.amount),(jid,cr,'C',p.amount);
 IF da IS NOT NULL THEN
  UPDATE wallet_position SET available=available-CASE WHEN dp='AVAILABLE' THEN p.amount ELSE 0 END,
    held=held-CASE WHEN dp='HELD' THEN p.amount ELSE 0 END,version=version+1 WHERE wallet_id=da;
 END IF;
 IF ca IS NOT NULL THEN
  UPDATE wallet_position SET available=available+CASE WHEN cp='AVAILABLE' THEN p.amount ELSE 0 END,
    held=held+CASE WHEN cp='HELD' THEN p.amount ELSE 0 END,version=version+1 WHERE wallet_id=ca;
 END IF;
 RETURN jid;
END $$;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
REVOKE ALL ON FUNCTION open_wallet(uuid,text,text),lock_wallets(uuid,uuid),post_effect(uuid,text) FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO wallet_app;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO wallet_app;
GRANT INSERT,UPDATE ON payment,limit_day,command_key,otp_challenge,rail_job,provider_inbox,dispute,finding TO wallet_app;
GRANT INSERT ON state_event,delivery_nonce,discrepancy_event,resolution,audit,recon_run TO wallet_app;
GRANT UPDATE(receive_token) ON wallet TO wallet_app;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA public TO wallet_app;
GRANT EXECUTE ON FUNCTION open_wallet(uuid,text,text),lock_wallets(uuid,uuid),post_effect(uuid,text) TO wallet_app;
