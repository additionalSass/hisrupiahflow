CREATE INDEX prepared_expiry ON payment(expires_at) WHERE state='PREPARED';
