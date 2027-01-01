/** Models of the REST API, see the module api-models. Dates are ISO strings; absent values are missing. */

export type InstanceKind = "SERVER" | "PROXY";
export type InstanceState = "PENDING" | "PREPARING" | "STARTING" | "RUNNING" | "STOPPING" | "STOPPED" | "CRASHED" | "LOST";
export type NodeStatus = "AWAITING_ENROLLMENT" | "ONLINE" | "DEGRADED" | "UNREACHABLE";
export type RootState = "ENABLED" | "MAINTENANCE" | "DRAINING" | "DISABLED";
export type Severity = "INFO" | "WARNING" | "CRITICAL";
export type SoftwareType = "PAPER" | "PURPUR" | "VELOCITY" | "CUSTOM";

export interface ApiError {
  code: string;
  message: string;
  details?: string[];
  requestId?: string;
}

export interface Identity {
  userId: string;
  username: string;
  displayName?: string;
  roles: string[];
  permissions: string[];
}

export interface Session {
  id: string;
  userAgent?: string;
  ip?: string;
  createdAt: string;
  lastSeenAt: string;
  expiresAt: string;
  current: boolean;
}

export interface CloudEvent {
  id: string;
  type: string;
  at: string;
  data: unknown;
}

export interface InstanceStats {
  cpuPercent: number;
  memoryMb: number;
  heapUsedMb: number;
  heapMaxMb: number;
  players: number;
  maxPlayers: number;
  tps?: number;
  mspt?: number;
  uptimeSeconds: number;
}

export interface Instance {
  id: string;
  name: string;
  kind: InstanceKind;
  group: string;
  software: SoftwareType;
  minecraftVersion: string;
  rootId?: string;
  rootName?: string;
  state: InstanceState;
  desiredState: InstanceState;
  persistent: boolean;
  maintenance: boolean;
  address?: string;
  port: number;
  memoryMb: number;
  ramLimitMb: number;
  cpuLimit: number;
  stats?: InstanceStats;
  lastError?: string;
  crashes: number;
  createdAt: string;
  startedAt?: string;
  stoppedAt?: string;
}

export interface CrashReport {
  id: string;
  instanceId: string;
  instanceName: string;
  group: string;
  rootId?: string;
  exitCode?: number;
  reason: string;
  logTail: string[];
  at: string;
}

export interface Backup {
  id: string;
  state: "RUNNING" | "READY" | "FAILED" | "RESTORING";
  reason: "MANUAL" | "SCHEDULED" | "BEFORE_RESTORE";
  note?: string;
  instanceId: string;
  instanceName: string;
  kind: InstanceKind;
  group: string;
  version?: string;
  rootId: string;
  rootName: string;
  sizeBytes: number;
  dataBytes: number;
  files: number;
  warnings: string[];
  error?: string;
  createdAt: string;
  finishedAt?: string;
  restoringTo?: string;
  restoredAt?: string;
}

export interface FileEntry {
  path: string;
  directory: boolean;
  size: number;
  modifiedAt: string;
}

export interface FileContent {
  path: string;
  content: string;
  sha256?: string;
}

export interface LogLines {
  instanceId: string;
  lines: string[];
}

export interface ResourceUsage {
  cpuPercent: number;
  loadAverage: number;
  memoryUsedMb: number;
  memoryTotalMb: number;
  diskUsedMb: number;
  diskTotalMb: number;
  rxBytesPerSecond: number;
  txBytesPerSecond: number;
  uptimeSeconds: number;
}

export interface RootLimits {
  reservedMemoryMb: number;
  memoryOvercommit: number;
  cpuOvercommit: number;
  maxInstances: number;
  portStart: number;
  portEnd: number;
}

export interface Root {
  id: string;
  name: string;
  description?: string;
  hostname?: string;
  publicAddress?: string;
  privateAddress?: string;
  network?: string;
  region?: string;
  latitude?: number;
  longitude?: number;
  tags: string[];
  groups: string[];
  priority: number;
  state: RootState;
  status: NodeStatus;
  nodeId: string;
  hardware?: { os: string; arch: string; cpuModel: string; cpuCores: number; memoryMb: number; diskMb: number; javaVersion: string };
  usage?: ResourceUsage;
  allocation: {
    servers: number;
    proxies: number;
    allocatedMemoryMb: number;
    allocatableMemoryMb: number;
    allocatedCpu: number;
    allocatableCpu: number;
    allocatedDiskMb: number;
  };
  limits: RootLimits;
  lastHeartbeat?: string;
  createdAt: string;
}

export interface Node {
  id: string;
  name: string;
  rootId: string;
  status: NodeStatus;
  remoteAddress?: string;
  agentVersion?: string;
  protocolVersion: number;
  instances: number;
  connectedSince?: string;
  lastHeartbeat?: string;
  enrolledAt?: string;
}

export interface ManagedProcess {
  instanceId: string;
  name: string;
  pid: number;
  state: InstanceState;
  linked: boolean;
  startedAt?: string;
}

export interface Enrollment {
  rootId: string;
  nodeId: string;
  token: string;
  expiresAt: string;
  command: string;
}

export interface Group {
  name: string;
  type: SoftwareType;
  minecraftVersion: string;
  build?: number;
  description?: string;
  minServers: number;
  maxServers: number;
  memory: { min: number; max: number };
  resources: { cpuLimit: number; ramLimit: number; diskMb: number };
  scaling: {
    enabled?: boolean;
    minPlayers: number;
    maxPlayers: number;
    scaleUpThreshold: number;
    scaleDownThreshold: number;
    cpuThreshold: number;
    cooldownSeconds: number;
    manualCount?: number;
  };
  placement: { roots: string[]; excludeRoots: string[]; rootGroups: string[]; regions: string[]; tags: string[]; spread?: boolean };
  recovery: {
    onRootFailure: "REPROVISION" | "WAIT";
    rootFailureDelaySeconds?: number;
    restartOnCrash?: boolean;
    maxCrashes?: number;
    crashWindowSeconds?: number;
  };
  routing: { strategy: string; initial: boolean; priority: number; fallbackGroups: string[] };
  templates: string[];
  autoStart?: boolean;
  persistent: boolean;
  maintenance: boolean;
  priority: number;
  ports?: { start: number; end: number };
  jvmArgs: string[];
  properties: Record<string, string>;
  variables: Record<string, string>;
  startupTimeoutSeconds?: number;
  stopTimeoutSeconds?: number;
  /** Missing on controllers before 1.1. */
  backup?: { intervalHours: number; time: string; keep: number; exclude: string[] };
  /** This and the following are missing on controllers before 1.1. */
  kickAtMaintenance?: boolean;
  messages?: Record<string, string>;
  /** Only for proxy groups. */
  proxy?: ProxyLook;
  /** What plugins on the instances may do through PlayerAPI, ServerAPI and GroupAPI. */
  pluginPermissions?: string[];
}

export interface Motd {
  firstLine: string;
  secondLine: string;
  version?: string;
  hover: string[];
}

export interface TablistPage {
  header: string;
  footer: string;
}

export interface ProxyLook {
  tablist: { intervalSeconds?: number; pages: TablistPage[] };
  motd: Motd[];
  maintenanceMotd: Motd[];
}

export interface TemplateVersion {
  version: number;
  sha256: string;
  sizeBytes: number;
  files: number;
  source?: string;
  note?: string;
  createdBy?: string;
  createdAt: string;
}

export interface Template {
  name: string;
  scope: "GLOBAL" | "GROUP" | "SERVER";
  parent?: string;
  storage: "CENTRAL" | "NODE_LOCAL" | "HTTP";
  description?: string;
  activeVersion?: number;
  exclusions: string[];
  variables: Record<string, string>;
  versions: TemplateVersion[];
  createdAt: string;
}

export interface Rollout {
  template: string;
  version: number;
  status: "RUNNING" | "COMPLETED" | "FAILED" | "ROLLED_BACK";
  planned: string[];
  updated: string[];
  error?: string;
  startedAt: string;
  finishedAt?: string;
}

export interface Player {
  uuid: string;
  name: string;
  proxyId?: string;
  proxyName?: string;
  serverId?: string;
  serverName?: string;
  connectedAt: string;
}

export interface PlayerSession {
  uuid: string;
  name: string;
  proxyName?: string;
  lastServer?: string;
  connectedAt: string;
  disconnectedAt?: string;
}

export interface MetricSeries {
  subjectType: string;
  subjectId: string;
  stepSeconds: number;
  points: { at: string; values: Record<string, number | undefined> }[];
}

export interface Alert {
  id: string;
  rule: string;
  severity: Severity;
  subjectType: string;
  subjectId: string;
  subjectName: string;
  message: string;
  openedAt: string;
  resolvedAt?: string;
}

export interface Finding {
  severity: Severity;
  category: string;
  subject: string;
  message: string;
  remedy: string;
}

export interface SystemStatistics {
  roots: number;
  rootsOnline: number;
  nodes: number;
  nodesOnline: number;
  servers: number;
  serversRunning: number;
  proxies: number;
  proxiesRunning: number;
  players: number;
  cpuCores: number;
  cpuPercent: number;
  memoryTotalMb: number;
  memoryUsedMb: number;
  memoryAllocatedMb: number;
  memoryAllocatableMb: number;
  diskTotalMb: number;
  diskUsedMb: number;
  rxBytesPerSecond: number;
  txBytesPerSecond: number;
}

export interface SystemStatus {
  controllerId: string;
  leader: boolean;
  epoch: number;
  version: string;
  health: string;
  components: Record<string, string>;
  openAlerts: number;
  startedAt: string;
}

export interface SystemVersion {
  version: string;
  api: string;
  protocolMin: number;
  protocolMax: number;
  minecraftVersions: string[];
}

export interface NetworkSettings {
  name: string;
  eulaAccepted: boolean;
  statsIntervalSeconds: number;
}

export interface User {
  id: string;
  username: string;
  displayName?: string;
  roles: string[];
  enabled: boolean;
  createdAt: string;
  lastLoginAt?: string;
}

export interface Role {
  name: string;
  description?: string;
  permissions: string[];
  builtin: boolean;
}

export interface ApiToken {
  id: string;
  name: string;
  owner: string;
  scopes: string[];
  allowedIps: string[];
  createdAt: string;
  expiresAt?: string;
  lastUsedAt?: string;
  revokedAt?: string;
  token?: string;
}

export interface AuditEntry {
  id: number;
  at: string;
  actor: string;
  actorType: string;
  ip?: string;
  action: string;
  target?: string;
  success: boolean;
  details?: Record<string, unknown>;
}

export interface Page<T> {
  items: T[];
  next?: string;
}

export interface Module {
  id: string;
  name: string;
  version: string;
  description?: string;
  state: string;
  error?: string;
  config: Record<string, unknown>;
}

export interface RootGroup {
  name: string;
  description?: string;
  roots: string[];
}

// ---- Cloudflare module ----

export type DnsType = "A" | "AAAA" | "CNAME" | "SRV" | "TXT";
export type DnsPurpose = "MINECRAFT" | "PROXY" | "INFRASTRUCTURE" | "DASHBOARD" | "API";
export type DnsState = "UNKNOWN" | "SYNCED" | "PENDING" | "CONFLICT" | "HOLDING" | "ERROR" | "PAUSED" | "REMOVING";

export interface DnsRecord {
  id?: string;
  type: DnsType;
  name: string;
  content: string;
  ttl: number;
  proxied: boolean;
  comment?: string;
}

export interface DnsPolicy {
  id: string;
  account: string;
  zoneId: string;
  zone: string;
  name: string;
  type: DnsType;
  purpose: DnsPurpose;
  enabled: boolean;
  ttl: number;
  proxied: boolean;
  description: string;
  values: string[];
  service?: string;
  priority: number;
  weight: number;
  port: number;
  proxyGroup?: string;
  maxValues: number;
  whenEmpty: "KEEP" | "REMOVE" | "FALLBACK";
  fallback: string[];
  withdrawDelaySeconds: number;
  probe: boolean;
  removing: boolean;
}

export interface DnsChange {
  action: "CREATE" | "UPDATE" | "DELETE" | "ADOPT" | "RELEASE";
  before?: DnsRecord;
  after?: DnsRecord;
  reason: string;
}

export interface DnsPlan {
  changes: DnsChange[];
  conflicts: string[];
  notes: string[];
}

export interface DnsPolicyView {
  policy: DnsPolicy;
  status: {
    state: DnsState;
    message?: string;
    notes: string[];
    conflicts: string[];
    records: DnsRecord[];
    pending: DnsChange[];
    syncedAt?: string;
    health?: { result: "OK" | "PROPAGATING" | "MISMATCH" | "UNKNOWN"; message?: string; answers: { record: string; values: string[] }[]; checkedAt: string };
  };
}

export interface DnsZone {
  account: string;
  id: string;
  name: string;
  status: string;
  plan: string;
}

export interface CloudflareAccount {
  id: string;
  name: string;
  createdAt: string;
  zones: DnsZone[];
  error?: string;
}

export interface SpectrumPolicy {
  id: string;
  account: string;
  zoneId: string;
  zone: string;
  name: string;
  port: number;
  enabled: boolean;
  proxyGroup?: string;
  origins: string[];
  proxyProtocol: boolean;
  probe: boolean;
}

export interface SpectrumView {
  policy: SpectrumPolicy;
  state: DnsState;
  message?: string;
  notes: string[];
  origins: string[];
  syncedAt?: string;
}

export interface CloudflareOverview {
  dryRun: boolean;
  spectrum: boolean;
  accounts: CloudflareAccount[];
  records: DnsPolicyView[];
  spectrumApps: SpectrumView[];
}

export interface ListedRecord {
  record: DnsRecord;
  owner: "FOREIGN" | "POLICY" | "ORPHAN" | "OTHER_INSTALLATION";
  policy?: string;
}

export interface DnsLogEntry {
  id: string;
  at: string;
  actor: string;
  policy?: string;
  zone: string;
  action: DnsChange["action"];
  target: string;
  before?: string;
  after?: string;
  reason: string;
  error?: string;
}
