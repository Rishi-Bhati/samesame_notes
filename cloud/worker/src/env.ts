export interface Env {
  VAULT_DO: DurableObjectNamespace;
  NOTE_ROOM_DO: DurableObjectNamespace;
  SETUP_CODE?: string;
  DEFAULT_ACCOUNT_ID?: string;
}

export interface VerifiedDevice {
  accountId: string;
  deviceId: string;
}

export interface VaultSocketAttachment {
  accountId: string;
  deviceId: string;
}

export interface RoomSocketAttachment {
  accountId: string;
  noteId: string;
  deviceId: string;
}
