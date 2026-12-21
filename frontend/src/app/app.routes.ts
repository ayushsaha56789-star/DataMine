import { Routes } from '@angular/router';
import { authGuard, guestGuard, ownPasswordGuard, passwordToChooseGuard, permissionGuard } from './core/http';

/** Every page is lazy-loaded; the shell (sidebar + top bar) wraps all signed-in pages. */
export const routes: Routes = [
  {
    path: 'login',
    canActivate: [guestGuard],
    title: 'Sign in · DataMine',
    loadComponent: () => import('./features/auth/login').then((m) => m.LoginPage),
  },
  {
    // a password someone else chose is replaced before anything else: outside the shell, as signing in is
    path: 'change-password',
    canActivate: [authGuard, passwordToChooseGuard],
    title: 'Choose your password · DataMine',
    loadComponent: () => import('./features/auth/change-password').then((m) => m.ChangePasswordPage),
  },
  {
    // a page to print: outside the shell (no sidebar or top bar)
    path: 'migrations/:id/report',
    canActivate: [authGuard, ownPasswordGuard, permissionGuard('MIGRATION_READ')],
    title: 'Migration report · DataMine',
    loadComponent: () => import('./features/migrations/migration-report').then((m) => m.MigrationReportPage),
  },
  {
    path: '',
    canActivate: [authGuard, ownPasswordGuard],
    loadComponent: () => import('./layout/shell').then((m) => m.Shell),
    children: [
      {
        path: '',
        pathMatch: 'full',
        title: 'Dashboard · DataMine',
        canActivate: [permissionGuard('DASHBOARD_VIEW')],
        loadComponent: () => import('./features/dashboard/dashboard').then((m) => m.DashboardPage),
      },
      {
        path: 'connections',
        title: 'Connections · DataMine',
        canActivate: [permissionGuard('CONNECTION_READ')],
        loadComponent: () => import('./features/connections/connections').then((m) => m.ConnectionsPage),
      },
      {
        path: 'explorer',
        title: 'Explorer · DataMine',
        canActivate: [permissionGuard('CONNECTION_USE')],
        loadComponent: () => import('./features/explorer/explorer').then((m) => m.ExplorerPage),
      },
      {
        path: 'sql',
        title: 'SQL workspace · DataMine',
        canActivate: [permissionGuard('QUERY_RUN'), permissionGuard('CONNECTION_USE')],
        loadComponent: () => import('./features/sql/sql-workspace').then((m) => m.SqlWorkspacePage),
      },
      {
        path: 'schema-sync',
        title: 'Schema sync · DataMine',
        canActivate: [permissionGuard('SCHEMA_READ')],
        loadComponent: () => import('./features/schema/schema-sync').then((m) => m.SchemaSyncPage),
      },
      {
        path: 'schema-sync/history',
        title: 'Sync history · DataMine',
        canActivate: [permissionGuard('SCHEMA_READ')],
        loadComponent: () => import('./features/schema/sync-history').then((m) => m.SyncHistoryPage),
      },
      {
        path: 'type-mappings',
        title: 'Type mappings · DataMine',
        canActivate: [permissionGuard('SCHEMA_READ')],
        loadComponent: () => import('./features/schema/type-mappings').then((m) => m.TypeMappingsPage),
      },
      {
        path: 'migrations',
        title: 'Migrations · DataMine',
        canActivate: [permissionGuard('MIGRATION_READ')],
        loadComponent: () => import('./features/migrations/migrations').then((m) => m.MigrationsPage),
      },
      {
        path: 'migrations/new',
        title: 'New migration · DataMine',
        canActivate: [permissionGuard('MIGRATION_RUN')],
        loadComponent: () => import('./features/migrations/migration-wizard').then((m) => m.MigrationWizardPage),
      },
      {
        path: 'schedules',
        title: 'Schedules · DataMine',
        canActivate: [permissionGuard('MIGRATION_READ')],
        loadComponent: () => import('./features/schedules/schedules').then((m) => m.SchedulesPage),
      },
      {
        path: 'migrations/:id',
        title: 'Migration · DataMine',
        canActivate: [permissionGuard('MIGRATION_READ')],
        loadComponent: () => import('./features/migrations/migration-detail').then((m) => m.MigrationDetailPage),
      },
      {
        path: 'admin/users',
        title: 'Users · DataMine',
        canActivate: [permissionGuard('USER_MANAGE')],
        loadComponent: () => import('./features/admin/users').then((m) => m.UsersPage),
      },
      {
        path: 'admin/roles',
        title: 'Roles · DataMine',
        canActivate: [permissionGuard('ROLE_MANAGE')],
        loadComponent: () => import('./features/admin/roles').then((m) => m.RolesPage),
      },
      {
        path: 'admin/integrations',
        title: 'Integrations · DataMine',
        canActivate: [permissionGuard('INTEGRATION_MANAGE')],
        loadComponent: () => import('./features/admin/integrations').then((m) => m.IntegrationsPage),
      },
      {
        path: 'admin/audit',
        title: 'Audit trail · DataMine',
        canActivate: [permissionGuard('AUDIT_READ')],
        loadComponent: () => import('./features/admin/audit').then((m) => m.AuditPage),
      },
      {
        path: 'admin/system',
        title: 'System health · DataMine',
        canActivate: [permissionGuard('SYSTEM_MONITOR')],
        loadComponent: () => import('./features/admin/system').then((m) => m.SystemPage),
      },
      {
        path: 'profile',
        title: 'Profile · DataMine',
        loadComponent: () => import('./features/profile/profile').then((m) => m.ProfilePage),
      },
      {
        path: '**',
        title: 'Not found · DataMine',
        loadComponent: () => import('./features/not-found').then((m) => m.NotFoundPage),
      },
    ],
  },
];
