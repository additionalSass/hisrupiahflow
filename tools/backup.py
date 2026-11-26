"""Backup or restore three demo PostgreSQL databases using native PostgreSQL 18 client tools."""
import argparse
import os
import subprocess
from pathlib import Path

dbs=["hrf_wallet","hrf_bank","hrf_identity"]
p=argparse.ArgumentParser(description=__doc__)
p.add_argument("operation",choices=["backup","restore"])
p.add_argument("directory",type=Path)
args=p.parse_args()
def invoke(command): subprocess.run(command,check=True)
if args.operation=="backup":
    args.directory.mkdir(parents=True,exist_ok=True)
    for name in dbs:
        dest=args.directory/(name+".dump")
        if dest.exists():p.error(f"{dest} already exists")
    for name in dbs:
        target=args.directory/(name+".dump")
        tmp=target.with_suffix(".incomplete")
        invoke(["pg_dump","--format=custom","--file",str(tmp),"--dbname",name])
        tmp.replace(target)
else:
    # Restore only into an independently prepared, empty cluster with matching roles and database owners.
    for name in dbs:
        if not (args.directory/(name+".dump")).is_file():p.error("Missing dump for "+name)
        count=subprocess.check_output(["psql","-At","-d",name,"-c","select count(*) from pg_tables where schemaname='public'"],text=True).strip()
        if count!="0":p.error(f"{name} already contains tables; use a fresh target")
    for name in dbs:
        invoke(["pg_restore","--exit-on-error","--single-transaction","--dbname",name,str(args.directory/(name+".dump"))])
