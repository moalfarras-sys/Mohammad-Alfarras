import signedEnvelope from "./moplayer-endpoints.signed.json";

/**
 * The owner-signed list of website origins the MoPlayer apps may use for QR activation, runtime
 * config and updates (and the origins they must never contact again, such as an expired domain).
 *
 * App builds that embed the public key can verify the ECDSA P-256 signature with the public key they ship with
 * (`moplayer-endpoints.public-key.txt`), so this file may be served or mirrored by any host.
 * Edit `moplayer-endpoints.source.json`, then run `node scripts/release/moplayer-endpoints.mjs sign`;
 * never edit the signed file by hand.
 */
export type MoplayerEndpointsEnvelope = {
  format: "moalfarras-endpoints";
  version: 1;
  keyId: string;
  /** base64url of the exact UTF-8 JSON bytes that were signed. */
  payload: string;
  /** base64url DER ECDSA P-256 / SHA-256 signature over the payload bytes. */
  signature: string;
};

/** Where every web origin serves the signed manifest. */
export const moplayerEndpointsWellKnownPath =
  "/.well-known/moplayer-endpoints.json";

export const moplayerEndpointsEnvelope =
  signedEnvelope as MoplayerEndpointsEnvelope;
