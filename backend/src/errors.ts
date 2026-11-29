export type Tier = 'free' | 'basic' | 'pro';

export class ApiError extends Error {
  constructor(
    public readonly status: number,
    public readonly code: string,
    message: string,
    public readonly extra: Record<string, unknown> = {},
  ) {
    super(message);
  }
}

export const tierRank: Record<Tier, number> = { free: 0, basic: 1, pro: 2 };

export function hasTier(actual: Tier, required: Tier): boolean {
  return tierRank[actual] >= tierRank[required];
}

export function requireTier(actual: Tier, required: Tier): void {
  if (!hasTier(actual, required)) {
    throw new ApiError(403, 'tier_required', `This feature requires the ${required} plan`, { requiredTier: required });
  }
}

export const E164 = /^\+[1-9]\d{6,14}$/;

export function maskPhone(e164: string): string {
  if (e164.length <= 6) return '•••';
  return e164.slice(0, 3) + '•'.repeat(Math.max(3, e164.length - 6)) + e164.slice(-3);
}
