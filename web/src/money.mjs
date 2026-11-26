export function rupiah(amount) {
  return (
    "Rp" +
    new Intl.NumberFormat("id-ID", { maximumFractionDigits: 0 }).format(
      BigInt(amount),
    )
  );
}
export function maximum(wallet) {
  return [
    BigInt(wallet.available),
    BigInt(wallet.remaining_daily),
    5000000n,
  ].reduce((a, b) => (a < b ? a : b));
}
export function validAmount(text, cap) {
  return /^[1-9][0-9]{0,18}$/.test(text) && BigInt(text) <= cap;
}
