"""Generate local-only demo configuration. Requires Python 3, OpenSSL and JDK keytool."""
import argparse
import json
import os
import re
import secrets
import shutil
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
RUNTIME = ROOT / ".runtime"
parser = argparse.ArgumentParser()
parser.add_argument("--host", default="localhost")
parser.add_argument("--port", type=int, default=8443)
args = parser.parse_args()
if not re.fullmatch(r"(?=.{1,253}$)[A-Za-z0-9][A-Za-z0-9.-]*", args.host) or not 1 <= args.port <= 65535:
    parser.error("Enter a DNS hostname and a valid port")
origin = f"https://{args.host}:{args.port}"
envfile = ROOT / ".env"
if not envfile.exists():
    values = {key: secrets.token_urlsafe(24) for key in [
        "POSTGRES_PASSWORD", "WALLET_DB_PASSWORD", "WALLET_OWNER_PASSWORD", "BANK_DB_PASSWORD",
        "KC_DB_PASSWORD", "OIDC_SECRET", "OTP_PEPPER", "PKI_PASSWORD", "DEMO_PASSWORD"]}
    values.update(PUBLIC_ORIGIN=origin, EDGE_PORT=str(args.port))
    envfile.write_text("".join(f"{k}={v}\n" for k,v in values.items()))
    envfile.chmod(0o600)
else:
    values = dict(line.split("=", 1) for line in envfile.read_text().splitlines() if "=" in line and not line.startswith("#"))
    if values["PUBLIC_ORIGIN"] != origin:
        parser.error("Existing PUBLIC_ORIGIN differs. Use the original --host and --port or a new extracted directory.")
for name in ["authority","edge","bank","wallet","keycloak"]:
    (RUNTIME/name).mkdir(parents=True, exist_ok=True)
if not shutil.which("openssl") or not shutil.which("keytool"):
    parser.error("Install OpenSSL and JDK 21 and add openssl and keytool to PATH")
pw = values["PKI_PASSWORD"]
def run(args):
    subprocess.run(args, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
ca = RUNTIME/"authority"
if not (ca/"ca.crt").exists():
    run(["openssl","req","-x509","-newkey","rsa:3072","-nodes","-days","3650","-subj","/CN=HRF local test CA",
         "-keyout",str(ca/"ca.key"),"-out",str(ca/"ca.crt")])
for name in ["edge","wallet","bank","bank-sign"]:
    folder = RUNTIME / ("bank" if name=="bank-sign" else name)
    key,csr,cert = [folder/f"{name}.{x}" for x in ["key","csr","crt"]]
    if not cert.exists():
        alt = "DNS:"+name+",DNS:localhost,IP:127.0.0.1"
        if name=="edge" and args.host!="localhost": alt+=",DNS:"+args.host
        ext=folder/f"{name}.ext"
        ext.write_text("basicConstraints=critical,CA:FALSE\nkeyUsage=digitalSignature,keyEncipherment\nsubjectAltName="+alt+"\nextendedKeyUsage=serverAuth,clientAuth\n")
        run(["openssl","req","-new","-newkey","rsa:2048","-nodes","-subj",f"/CN={name}","-keyout",str(key),"-out",str(csr)])
        run(["openssl","x509","-req","-in",str(csr),"-CA",str(ca/"ca.crt"),"-CAkey",str(ca/"ca.key"),"-CAcreateserial",
             "-out",str(cert),"-days","365","-sha256","-extfile",str(ext)])
    if name!="edge" and not (folder/f"{name}.p12").exists():
        run(["openssl","pkcs12","-export","-name",name,"-inkey",str(key),"-in",str(cert),"-certfile",str(ca/"ca.crt"),
             "-out",str(folder/f"{name}.p12"),"-passout","pass:"+pw])
for name in ["bank","wallet"]:
    trust=RUNTIME/name/"trust.p12"
    if not trust.exists():
        run(["keytool","-importcert","-noprompt","-alias","hrf-ca","-file",str(ca/"ca.crt"),"-keystore",str(trust),"-storetype","PKCS12","-storepass",pw])
shutil.copyfile(RUNTIME/"bank"/"bank-sign.crt",RUNTIME/"wallet"/"bank-sign.crt")
realm = {"realm":"hisrupiah","enabled":True,"sslRequired":"external","registrationAllowed":False,
         "bruteForceProtected":True,"clients":[{"clientId":"hisrupiah-wallet","enabled":True,"publicClient":False,
         "secret":values["OIDC_SECRET"],"standardFlowEnabled":True,"directAccessGrantsEnabled":False,
         "redirectUris":[origin+"/login/oauth2/code/keycloak"],"webOrigins":[origin],
         "attributes":{"pkce.code.challenge.method":"S256","post.logout.redirect.uris":origin+"/"}}],"users":[]}
for i,(handle,first,last) in enumerate([("johnny","Johnny","Cetar"),("sari","Sari","Putri"),("budi","Budi","Santoso"),("admin","Wallet","Administrator")],1):
    realm["users"].append({"id":f"00000000-0000-4000-8000-{i:012d}","enabled":True,"username":handle,"firstName":first,
        "lastName":last,"email":handle+"@example.test","emailVerified":True,
        "credentials":[{"type":"password","value":values["DEMO_PASSWORD"],"temporary":False}]})
(RUNTIME/"keycloak"/"realm.json").write_text(json.dumps(realm,indent=2))
print("Local configuration is ready. Read DEMO_PASSWORD in .env and trust .runtime/authority/ca.crt in your demo browser.")
