"""This code is to check local mTLS boundaries against a running demo. Outputs only response classifications."""
import os
import ssl
import urllib.request
from pathlib import Path
from urllib.error import HTTPError, URLError
root=Path(__file__).resolve().parents[1]/".runtime"
def request(host,path,peer=None,body=None):
    tls=ssl.create_default_context(cafile=str(root/"authority/ca.crt"))
    if peer:tls.load_cert_chain(str(root/peer/(peer+".crt")),str(root/peer/(peer+".key")))
    opener=urllib.request.build_opener(urllib.request.ProxyHandler({}),urllib.request.HTTPSHandler(context=tls))
    try:
        with opener.open(urllib.request.Request(host+path,data=body,headers={"Content-Type":"application/jose"}),timeout=5) as r:return r.status
    except HTTPError as e:return e.code
    except (URLError,ssl.SSLError,ConnectionError):return "TLS_REJECTED"
bank=os.getenv("BANK_URL","https://localhost:9443")
callback=os.getenv("CALLBACK_ORIGIN","https://localhost:9444")
account="/bank/v1/accounts/00000000-0000-4000-8000-000000000001"
assert request(bank,account,"wallet")==200
assert request(bank,account) in ("TLS_REJECTED",400,403)
assert request(bank,account,"bank")==403
assert request(callback,"/partner/v1/notifications","bank",b"invalid-test-envelope")==401
strcd = "Verified wallet-to-bank mTLS, missing and incorrect peer rejection, and invalid webhook rejection."
print(strcd)
