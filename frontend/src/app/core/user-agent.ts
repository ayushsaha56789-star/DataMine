/** What a session's User-Agent says about where it is, in words a person recognises. */
export interface Device {
  /** "Chrome on Windows", "Safari on iPhone", "curl" */
  name: string;
  /** A Material Symbols name. */
  icon: 'computer' | 'smartphone' | 'tablet' | 'terminal' | 'devices';
}

const BROWSERS: [RegExp, string][] = [
  [/\bEdg(e|A|iOS)?\//, 'Edge'],
  [/\b(OPR|Opera)\//, 'Opera'],
  [/\bSamsungBrowser\//, 'Samsung Internet'],
  [/\b(Firefox|FxiOS)\//, 'Firefox'],
  // A browser no one sits at (test tools, scrapers): worth telling apart in a list of sessions
  [/\bHeadlessChrome\//, 'Headless Chrome'],
  [/\b(Chrome|CriOS|Chromium)\//, 'Chrome'],
  [/\bVersion\/[\d.]+.*\bSafari\//, 'Safari'],
];

const SYSTEMS: [RegExp, string][] = [
  [/\biPhone\b/, 'iPhone'],
  [/\biPad\b/, 'iPad'],
  [/\bAndroid\b/, 'Android'],
  [/\bCrOS\b/, 'ChromeOS'],
  [/\bWindows\b/, 'Windows'],
  [/\bMac OS X\b|\bMacintosh\b/, 'macOS'],
  [/\bLinux\b/, 'Linux'],
];

/** Programs that call the API themselves, by the start of their User-Agent. */
const TOOLS: [RegExp, string][] = [
  [/^curl\//i, 'curl'],
  [/^(node|undici|node-fetch)\b/i, 'Node.js'],
  [/^Java-http-client\//i, 'Java'],
  [/^python-(requests|urllib)|^Python-urllib/i, 'Python'],
  [/^PowerShell\/|WindowsPowerShell/i, 'PowerShell'],
  [/^(PostmanRuntime|insomnia)\//i, 'API client'],
];

export function device(userAgent: string | null | undefined): Device {
  const ua = (userAgent ?? '').trim();
  if (!ua) return { name: 'Unknown device', icon: 'devices' };
  const tool = TOOLS.find(([re]) => re.test(ua));
  if (tool) return { name: tool[1], icon: 'terminal' };

  const browser = BROWSERS.find(([re]) => re.test(ua))?.[1];
  const system = SYSTEMS.find(([re]) => re.test(ua))?.[1];
  const name = browser && system ? `${browser} on ${system}` : (browser ?? system ?? 'Unknown browser');
  const tablet = system === 'iPad' || /\bTablet\b/i.test(ua) || (system === 'Android' && !/\bMobile\b/.test(ua));
  const phone = !tablet && (system === 'iPhone' || /\bMobile\b/.test(ua));
  return { name, icon: tablet ? 'tablet' : phone ? 'smartphone' : 'computer' };
}
