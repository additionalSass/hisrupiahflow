"""Launch the built local stack against the databases initialized by infra/db/native-init.py."""
import os
import shutil
import subprocess
import sys
import time
import tempfile
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
config=dict(x.split("=",1) for x in (ROOT/".env").read_text().splitlines() if "=" in x and not x.startswith("#"))
env={**os.environ,**config}
kc=Path(env["KC_HOME"])
pgport=env.get("PGPORT","5432")
pg="jdbc:postgresql://"+env.get("PGHOST","localhost")+":"+pgport+"/"
env.update(WALLET_DB_URL=pg+"hrf_wallet",BANK_DB_URL=pg+"hrf_bank",KC_DB_URL=pg+"hrf_identity",KC_DB="postgres",
    KC_DB_USERNAME="keycloak_owner",KC_DB_PASSWORD=config["KC_DB_PASSWORD"],KC_HOSTNAME=config["PUBLIC_ORIGIN"]+"/id",
    KC_HTTP_RELATIVE_PATH="/id",KC_PROXY_HEADERS="xforwarded",WALLET_PKI=str(ROOT/".runtime/wallet"),BANK_PKI=str(ROOT/".runtime/bank"),
    JAVA_OPTS_KC_HEAP=env.get("JAVA_OPTS_KC_HEAP","-Xms96m -Xmx320m"))
imp=kc/"data/import";imp.mkdir(parents=True,exist_ok=True)
shutil.copyfile(ROOT/".runtime/keycloak/realm.json",imp/"hisrupiah-realm.json")
logs=ROOT/".runtime/logs";logs.mkdir(exist_ok=True)
processes=[]
run_dir=Path(tempfile.mkdtemp(prefix="launch-",dir=ROOT/".runtime"))
def start(name,args):
    log=(logs/(name+".log")).open("w")
    proc=subprocess.Popen(args,cwd=ROOT,env=env,stdout=log,stderr=subprocess.STDOUT)
    processes.append((name,proc,log))
try:
    kc_cmd=str(kc/"bin"/("kc.bat" if os.name=="nt" else "kc.sh"))
    start("keycloak",[kc_cmd,"start-dev","--http-port=8180","--http-host=127.0.0.1","--import-realm"])
    start("mailpit",[env.get("MAILPIT_BIN","mailpit"),"--listen","127.0.0.1:8025","--smtp","127.0.0.1:1025"])
    java=str(Path(env["JAVA_HOME"])/"bin"/("java.exe" if os.name=="nt" else "java")) if "JAVA_HOME" in env else "java"
    for name,jar in [("bank","simulators/mock-bank/target/mock-bank-1.0.0.jar"),("wallet","backend/wallet-app/target/wallet-app-1.0.0.jar")]:
        staged=run_dir/(name+".jar")
        shutil.copyfile(ROOT/jar,staged)
        start(name,[java,"-Xms64m","-Xmx256m","-jar",str(staged)])
    start("edge",["node","tools/edge.mjs"])
    print("Starting services. Open "+config["PUBLIC_ORIGIN"]+" when wallet and Keycloak are ready. Logs: .runtime/logs",flush=True)
    while True:
        time.sleep(1)
        for name,p,_ in processes:
            if p.poll() is not None: raise RuntimeError(name+" exited; inspect .runtime/logs/"+name+".log")
except KeyboardInterrupt: pass
finally:
    for _,p,_ in reversed(processes):
        if p.poll() is None:p.terminate()
    for _,p,f in processes:
        try:p.wait(timeout=12)
        except subprocess.TimeoutExpired:p.kill()
        f.close()

    shutil.rmtree(run_dir, ignore_errors=True)
