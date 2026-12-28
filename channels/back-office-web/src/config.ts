/**
 * Runtime settings and the area table. Nothing here is a business rule: the table says which scope in the
 * token opens which area. The API checks scope and role again on every call, so hiding an area is a courtesy.
 */
export type AreaId = 'home' | 'repair' | 'approvals' | 'limits' | 'blocks' | 'search' | 'match';

export interface AreaConfig {
  id: AreaId;
  /** The area shows when the token holds at least one of these scopes. Empty means every signed-in person. */
  anyScope: readonly string[];
  group: 'work' | 'lookup';
}

export interface RoleConfig {
  /** The Keycloak realm role (the iam contract's x-horus-operator-roles). */
  id: string;
  label: string;
}

export interface AppConfig {
  /** OIDC issuer, for example https://id.example/realms/horus-bank. A path is resolved against this origin. */
  issuer: string;
  clientId: string;
  /** Prefix of the payments API. Empty means the same origin. */
  apiBase: string;
  tenantName: string;
  timeZone: string;
  /** The bank's own currency, used for amount inputs. */
  currency: string;
  /** Payment type codes of the bank profile, offered when a limit is requested. The types of a switch come from the payments API. */
  paymentTypes: readonly string[];
  /** Reasons offered when an evidence file is exported. */
  evidenceReasons: readonly string[];
  roles: readonly RoleConfig[];
  areas: readonly AreaConfig[];
}

export const SCOPE = {
  read: 'svc:payments.ops.read',
  make: 'svc:payments.ops.make',
  check: 'svc:payments.ops.check',
  operator: 'payments:operator',
  recall: 'svc:payments.recall-approve',
} as const;

export const DEFAULT_CONFIG: AppConfig = {
  issuer: '/realms/horus-bank',
  clientId: 'operator-web',
  apiBase: '',
  tenantName: 'Harbour Bank',
  timeZone: 'Asia/Singapore',
  currency: 'SGD',
  paymentTypes: ['SG_P2P', 'SG_FAST', 'SG_BILL', 'SG_INTERNAL_THIRD_PARTY'],
  evidenceReasons: ['Customer question', 'Audit request', 'Payment dispute', 'Regulator request'],
  // Highest authority first: the first match is the name shown under the person's name.
  roles: [
    { id: 'payments-ops-checker', label: 'Checker' },
    { id: 'payments-ops-maker', label: 'Maker' },
    { id: 'payments-ops-viewer', label: 'Viewer' },
  ],
  areas: [
    { id: 'home', anyScope: [], group: 'work' },
    { id: 'repair', anyScope: [SCOPE.make, SCOPE.check], group: 'work' },
    { id: 'approvals', anyScope: [SCOPE.make, SCOPE.check, SCOPE.operator], group: 'work' },
    { id: 'limits', anyScope: [SCOPE.operator], group: 'work' },
    { id: 'blocks', anyScope: [SCOPE.operator], group: 'work' },
    { id: 'search', anyScope: [SCOPE.read], group: 'lookup' },
    { id: 'match', anyScope: [SCOPE.read], group: 'lookup' },
  ],
};

let current: AppConfig = DEFAULT_CONFIG;

export function appConfig(): AppConfig {
  return current;
}

/** Reads /config.json (written by the deployment) over the defaults. A missing file keeps the defaults. */
export async function loadConfig(fetcher: typeof fetch = (...a) => fetch(...a)): Promise<AppConfig> {
  try {
    const res = await fetcher('/config.json', { headers: { Accept: 'application/json' } });
    if (res.ok && (res.headers.get('Content-Type') ?? '').includes('json')) {
      const body = (await res.json()) as Partial<AppConfig>;
      current = { ...DEFAULT_CONFIG, ...body };
    }
  } catch {
    current = DEFAULT_CONFIG;
  }
  return current;
}

export function setConfigForTest(cfg: AppConfig): void {
  current = cfg;
}
