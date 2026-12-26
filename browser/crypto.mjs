import { hmac } from '@noble/hashes/hmac';
import { p256 } from '@noble/curves/nist.js';
import { hkdf } from '@noble/hashes/hkdf';
import { sha256 } from '@noble/hashes/sha2';
import { gcm } from '@noble/ciphers/aes';

export function generate() {
  let secret, publicKey;
  // getRandomValues is available on ordinary HTTP origins, unlike SubtleCrypto.
  for (;;) {
    secret = globalThis.crypto.getRandomValues(new Uint8Array(32));
    try { publicKey = p256.getPublicKey(secret, false); break; }
    catch (_) { secret.fill(0); }
  }
  return { secret, publicKey };
}
export function derive(secret, remotePublic, salt) {
  const shared = p256.getSharedSecret(secret, remotePublic, true).slice(1);
  try { return hkdf(sha256, shared, salt, new TextEncoder().encode('EkranKoprusu/frame/v1'), 32); }
  finally { shared.fill(0); }
}
export function decrypt(key, packet) {
  if (packet.length < 29) throw new Error('Geçersiz görüntü paketi.');
  return gcm(key, packet.subarray(0, 12)).decrypt(packet.subarray(12));
}
export function encrypt(key, nonce, plain) {
  if (nonce.length!==12 || !(nonce[0]&128)) throw Error('Geçersiz istek numarası');
  const ciphertext=gcm(key,nonce).encrypt(plain);
  const packet=new Uint8Array(12+ciphertext.length);packet.set(nonce);packet.set(ciphertext,12);return packet;
}
export function verifyCode(key) {
  const digest=hmac(sha256,key,new TextEncoder().encode('EkranKoprusu/verify/v1'));
  return String(new DataView(digest.buffer,digest.byteOffset,4).getUint32(0)%1000000).padStart(6,'0');
}
