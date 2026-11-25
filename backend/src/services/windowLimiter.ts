/**
 * Tiny in-memory fixed-window counter for secondary limits that @fastify/rate-limit cannot
 * express on the same route (e.g. per device AND per IP). Bounded in size.
 */
export class WindowLimiter {
  private readonly hits = new Map<string, { n: number; resetAt: number }>();

  constructor(
    private readonly max: number,
    private readonly windowMs: number,
    private readonly now: () => number = Date.now,
    private readonly maxKeys = 20_000,
  ) {}

  /** Counts a hit; returns seconds until reset if the key is over the limit, else 0. */
  hit(key: string): number {
    const t = this.now();
    let e = this.hits.get(key);
    if (!e || e.resetAt <= t) {
      if (this.hits.size >= this.maxKeys) this.sweep(t);
      e = { n: 0, resetAt: t + this.windowMs };
      this.hits.set(key, e);
    }
    e.n++;
    return e.n > this.max ? Math.ceil((e.resetAt - t) / 1000) : 0;
  }

  private sweep(t: number): void {
    for (const [k, v] of this.hits) if (v.resetAt <= t) this.hits.delete(k);
    if (this.hits.size >= this.maxKeys) this.hits.clear();
  }
}
