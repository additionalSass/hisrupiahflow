CREATE FUNCTION new_dispute(p uuid,a uuid,r text) RETURNS TABLE(id uuid) LANGUAGE sql AS $$
 INSERT INTO dispute(payment_id,reporter,reason) VALUES(p,a,r) RETURNING dispute.id
$$;
