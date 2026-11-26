"""One-time native database bootstrap. Supply PGHOST, PGPORT, PGUSER and PGPASSWORD for postgres."""
import os
from pathlib import Path
import psycopg
from psycopg import sql
root=Path(__file__).resolve().parents[2]
v=dict(x.split("=",1) for x in (root/".env").read_text().splitlines() if "=" in x)
secrets={"owner_pw":"WALLET_OWNER_PASSWORD","wallet_pw":"WALLET_DB_PASSWORD","bank_pw":"BANK_DB_PASSWORD","kc_pw":"KC_DB_PASSWORD"}
with psycopg.connect(dbname="postgres",autocommit=True) as conn:
    for statement in (root/"infra/db/init.sql").read_text().split(";"):
        if not statement.strip(): continue
        for key,env in secrets.items():
            statement=statement.replace(":'"+key+"'",sql.Literal(v[env]).as_string(conn))
        conn.execute(statement)
