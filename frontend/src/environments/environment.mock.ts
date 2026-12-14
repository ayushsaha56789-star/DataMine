// Demo environment (`npm run start:mock`): every /api call is answered by an
// in-memory fake backend (src/app/mock) so the UI runs without any server.
export const environment = {
  apiBase: '/api',
  mock: true,
};
