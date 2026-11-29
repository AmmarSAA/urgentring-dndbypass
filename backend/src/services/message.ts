/**
 * Server-side message construction. Clients cannot supply free text, which keeps the shared
 * numbers from being usable as a spam relay.
 */

const NAME_CHARS = /^[\p{L}\p{M}\p{N} .'\-()]{1,40}$/u;
const DOMAIN_LIKE = /[\p{L}\p{N}]\.[\p{L}]{2,}/u;
/** Any Unicode decimal/other number (ASCII, full-width, Arabic-Indic, ...). */
const ANY_DIGIT = /\p{N}/gu;
/** At most this many digits in total: enough for "Agent 007", far too few for a phone number. */
export const MAX_NAME_DIGITS = 4;
/**
 * TLDs that make a spaced-out dot ("evil . com", "evil. co") read as a domain. Applied only after
 * collapsing spaces around dots, so ordinary initials and titles ("Dr. Smith", "J. R. Lee") pass.
 */
const TLDS =
  'com|net|org|info|biz|io|co|me|ly|app|dev|link|site|online|top|xyz|club|shop|store|vip|live|click|' +
  'ru|cn|uk|us|de|in|pk|ng|tk|ml|ga|cf|gq|cc|tv|ws|to|gg|su|ir|bd|id|ph|vn|br|mx|ar|tr|eu|fr|es|it|nl|pl';
// String.raw: in a plain template literal "\p" and "\." would lose their backslashes.
const SPACED_DOMAIN = new RegExp(String.raw`[\p{L}\p{N}]\.(?:${TLDS})(?![\p{L}\p{N}])`, 'iu');
const URL_WORDS = /\b(?:www|https?)\b/iu;

export function normalizeSenderName(raw: string): string {
  return raw.normalize('NFC').replace(/\s+/g, ' ').trim();
}

/** Returns an error reason, or null if the name is acceptable. */
export function senderNameProblem(name: string): string | null {
  if (!name) return 'empty';
  if (!NAME_CHARS.test(name)) return 'Only letters, digits, spaces and . \' - ( ) are allowed (max 40)';
  const collapsed = name.replace(/\s*\.\s*/g, '.');
  if (DOMAIN_LIKE.test(name) || SPACED_DOMAIN.test(collapsed) || URL_WORDS.test(name)) return 'Links or domain names are not allowed';
  if ((name.match(ANY_DIGIT)?.length ?? 0) > MAX_NAME_DIGITS) return 'Phone numbers are not allowed';
  return null;
}

export interface LocationFix {
  lat: number;
  lng: number;
  accuracyM?: number | undefined;
  fixTimeMs: number;
  timeZone?: string | undefined;
}

export function mapsLink(lat: number, lng: number): string {
  return `https://maps.google.com/?q=${lat.toFixed(5)},${lng.toFixed(5)}`;
}

export function formatTime(ms: number, timeZone?: string): string {
  const tz = timeZone ?? 'UTC';
  const s = new Intl.DateTimeFormat('en-GB', { hour: '2-digit', minute: '2-digit', hour12: false, timeZone: tz }).format(new Date(ms));
  return tz === 'UTC' ? `${s} UTC` : s;
}

export function isValidTimeZone(tz: string): boolean {
  try {
    new Intl.DateTimeFormat('en-GB', { timeZone: tz });
    return true;
  } catch {
    return false;
  }
}

/** "(±12 m, 14:05 UTC)" or "(14:05 UTC)" */
export function fixDetail(fix: LocationFix): string {
  const t = formatTime(fix.fixTimeMs, fix.timeZone);
  return fix.accuracyM !== undefined ? `(±${Math.round(fix.accuracyM)} m, ${t})` : `(${t})`;
}

export function buildWhatsAppText(senderName: string, fix: LocationFix): string {
  return (
    `${senderName} missed your call. Their location: ${mapsLink(fix.lat, fix.lng)} ${fixDetail(fix)}. ` +
    'Sent automatically by Urgent Ring. Reply STOP to stop these messages.'
  );
}

export function buildTelegramText(senderName: string, fix: LocationFix): string {
  return `Urgent Ring: ${senderName} missed a call. Location: ${mapsLink(fix.lat, fix.lng)} ${fixDetail(fix)}.`;
}

/** Cloud API template params: no newlines/tabs, no more than 4 consecutive spaces. */
export function templateParam(s: string): string {
  return s.replace(/[\r\n\t]+/g, ' ').replace(/ {4,}/g, '   ').trim();
}

export function cloudTemplateParams(senderName: string, fix: LocationFix): [string, string] {
  return [templateParam(senderName), templateParam(`${mapsLink(fix.lat, fix.lng)} ${fixDetail(fix)}`)];
}

export function parseOptKeyword(text: string | undefined | null): 'STOP' | 'START' | null {
  if (!text) return null;
  const t = text.trim().toUpperCase();
  if (t === 'STOP' || t === 'UNSUBSCRIBE' || t === 'STOP ALL') return 'STOP';
  if (t === 'START' || t === 'UNSTOP') return 'START';
  return null;
}
