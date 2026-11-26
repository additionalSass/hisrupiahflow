# Demonstrate the complete wallet

Let's do a fresh demo if you want to. Get to 'https://localhost:8443' and 'https://localhost:8025' if it is local. Currently, there is no 'create account' nor 'reset password' functionality YET, so you have to use prepared accounts for the demo. Sign in to Johnny Cetar, **johnny**, and Sari Putri, **sari** in separate browser profiles, with a third profile for the admin, **admin**. Complete the login code sent to each synthetic email in Mailpit. Each first successful login provisions the recipient’s wallet. Copy Sari’s number from **Receive** and download her receive QR. This is an illustrative series of actions you can do in the demo, not the only 'correct' way to do it. 

| Step | Action | Johnny available | Johnny held | Sari available |
|---|---|---:|---:|---:|
| 1 | Both wallets open. | 0 | 0 | 0 |
| 2 | Johnny selects **Top up**, enters **10000000**, chooses **DUPLICATE**, creates the QR and selects **Pay in Mock Bank**. Wait for the credited receipt. | 10.000.000 | 0 | 0 |
| 3 | Johnny selects **Send**, resolves Sari’s account number, reviews **1250000**, and confirms. | 8.750.000 | 0 | 1.250.000 |
| 4 | Johnny selects **Send → Scan QR**, uploads Sari’s QR image, reviews **2000000**, completes the action OTP and confirms. A camera can resolve the same recipient. | 6.750.000 | 0 | 3.250.000 |
| 5 | Sari resolves Johnny and enters **3250001**. Review is disabled. The API test also confirms the backend refuses an over-balance spend. | 6.750.000 | 0 | 3.250.000 |
| 6 | Johnny withdraws **2500000** with **FAIL**. The hold reserves funds, then the bank’s failure releases them. | 6.750.000 | 0 | 3.250.000 |
| 7 | Johnny withdraws **1500000** with **DELAY** and approves the action OTP. During the delay he can spend only Rp5.250.000. | 5.250.000 | 1.500.000 | 3.250.000 |
| 8 | Wait for the bank to settle the payout and inspect the receipt. | 5.250.000 | 0 | 3.250.000 |
| 9 | In Sari’s activity, open the **Rp1.250.000** incoming P2P, choose **Prepare full refund**, enter Sari’s OTP and confirm. | 6.500.000 | 0 | 2.000.000 |

There are two external cash movements through this point. Mock Bank received Rp10.000.000 and paid Rp1.500.000. Its clearing balance is Rp8.500.000, exactly the sum of the two wallet liabilities. The failed payout and internal transfers contribute zero net bank cash movement.

## Check the evidence by multiple accounts.

1. Budi’s activity is empty. A direct request for Johnny’s transaction ID under Budi’s session returns 404. His request for the global journal list returns 403.
2. Open **Operations → journals** as admin. Inspect both sides of a P2P, then the hold and capture for the paid payout. The normal users’ ledger screens show only their own accounts.
3. Under **reconciliation-runs**, select the current Jakarta business date and **Reconcile day**. The clean run has zero findings. Repeat it to see the same run ID for unchanged evidence.
4. **Load bank statement** displays the independent CSV and manifest. The automated browser test imports a separately hashed revision whose payout is Rp1 lower. It checks for an amount mismatch and verifies Johnny’s balance is unchanged. The original run remains available.
5. Optionally open the paid payout in **Operations → transactions**, enter a reason and select **Simulate bank return**. Mock Bank records the return and sends a new signed event. Johnny now has Rp8.000.000, Sari has Rp2.000.000, and the original payout remains traceable. Reconcile again to include the third external movement.
6. Sign out. The previous session can no longer fetch receipts.

**Bank scenarios.** NORMAL settles promptly. FAIL emits a definitive negative result. DELAY keeps a submitted payout pending for roughly 15 seconds. DUPLICATE sends the settled event twice. LATE_PENDING delays the initial bank event so settlement can arrive first. The receipt always shows committed wallet state.

**Recovery.** A bank interruption keeps submitted funds on hold. Workers retry stable order references and query older pending orders. Admin status refresh and retry endpoints require a reason. Inspect **GET /api/v1/admin/health** for job counts, inbox states, exceptions and audit records. Manual reconciliation review never changes money.
