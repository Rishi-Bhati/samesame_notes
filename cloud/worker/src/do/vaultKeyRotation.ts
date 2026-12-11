// SEC-3 K4a/K4b: wire types of the vault-key rotation chain (GET/POST /api/vault/key-rotations).
// The server never sees a key: `sealed` is the new vault key encrypted with the previous one, `backSealed` the
// previous key encrypted with the new one. `keyId` is a one-way HKDF tag of the new key so a device can tell which
// rotation its current key belongs to.

export interface SealedKey {
  ciphertext: string;
  nonce: string;
}

export interface VaultKeyRotationPublishRequest {
  /** Vault epoch this rotation answers (the epoch after the device removal). */
  epoch: number;
  /** Epoch of the chain head this rotation extends (0 = the vault's first key). */
  prevEpoch: number;
  keyId: string;
  sealed: SealedKey;
  backSealed: SealedKey;
}

export interface VaultKeyRotationRecord extends VaultKeyRotationPublishRequest {
  deviceId: string;
  createdAt: number;
}

export interface VaultKeyRotationListResponse {
  rotations: VaultKeyRotationRecord[];
  latestEpoch: number;
  vaultEpoch: number;
}
