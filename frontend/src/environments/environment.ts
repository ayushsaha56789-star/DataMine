// Default environment: talks to the real backend through the API gateway
// (the dev server proxies /api to http://localhost:8080, see proxy.conf.json).
export const environment = {
  apiBase: '/api',
  mock: false,
};
