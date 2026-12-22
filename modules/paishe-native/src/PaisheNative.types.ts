export type DataChangedEvent = { what: string };

export type PaisheNativeModuleEvents = {
  onDataChanged: (params: DataChangedEvent) => void;
};

export type Row = Record<string, string | number | null>;

export type RunResult = { lastId: number | null; changes: number };

export type SetupStatus = {
  sms: boolean;
  notificationAccess: boolean;
  overlay: boolean;
  postNotifications: boolean;
  battery: boolean;
  sdkInt: number;
  manufacturer: string;
  packageName: string;
};

export type SimulateResult = { kind: string; txId: number | null; message: string };

export type LaunchableApp = { packageName: string; label: string };
