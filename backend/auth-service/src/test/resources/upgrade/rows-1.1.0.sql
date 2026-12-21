-- Rows as DataMine 1.1.0 kept them, for UpgradeTest: two system roles at the 1.1 defaults (version 2), where an
-- administrator took QUERY_RUN away from DATA_ENGINEER (it must stay away), a role of the users' own with a
-- permission 1.1 added, two users with their roles, and their audit trail.
insert into app_role (color, created_at, defaults_version, description, name, system_role)
    values ('#a78bfa', current_timestamp, 2, 'Full access to everything', 'ADMIN', true);
insert into app_role (color, created_at, defaults_version, description, name, system_role)
    values ('#22d3ee', current_timestamp, 2, 'Manages connections, applies schema sync and runs migrations', 'DATA_ENGINEER', true);
insert into app_role (color, created_at, description, name, system_role)
    values ('#94a3b8', current_timestamp, 'Reads the audit trail', 'AUDITOR', false);
insert into app_role_permission (role_id, permission) select id, 'DASHBOARD_VIEW' from app_role where name = 'ADMIN';
insert into app_role_permission (role_id, permission) select id, 'QUERY_RUN' from app_role where name = 'ADMIN';
insert into app_role_permission (role_id, permission) select id, 'DASHBOARD_VIEW' from app_role where name = 'DATA_ENGINEER';
insert into app_role_permission (role_id, permission) select id, 'MIGRATION_RUN' from app_role where name = 'DATA_ENGINEER';
insert into app_role_permission (role_id, permission) select id, 'AUDIT_READ' from app_role where name = 'AUDITOR';
insert into app_role_permission (role_id, permission) select id, 'QUERY_RUN' from app_role where name = 'AUDITOR';
insert into app_user (created_at, email, enabled, failed_logins, full_name, password_hash, theme, username)
    values (current_timestamp, 'ada@example.com', true, 0, 'Ada Admin', 'not-a-password-hash', 'dark', 'ada');
insert into app_user (created_at, email, enabled, failed_logins, full_name, password_hash, theme, username)
    values (current_timestamp, 'ed@example.com', true, 2, 'Ed Engineer', 'not-a-password-hash', 'light', 'ed');
insert into app_user_role (user_id, role_id)
    select u.id, r.id from app_user u, app_role r where u.username = 'ada' and r.name = 'ADMIN';
insert into app_user_role (user_id, role_id)
    select u.id, r.id from app_user u, app_role r where u.username = 'ed' and r.name in ('DATA_ENGINEER', 'AUDITOR');
insert into audit_event (action, ip, occurred_at, outcome, service, username)
    values ('LOGIN', '127.0.0.1', current_timestamp, 'SUCCESS', 'auth-service', 'ada');
insert into audit_event (action, details, ip, occurred_at, outcome, service, username)
    values ('LOGIN', 'Bad credentials', '127.0.0.1', current_timestamp, 'FAILURE', 'auth-service', 'ed');
