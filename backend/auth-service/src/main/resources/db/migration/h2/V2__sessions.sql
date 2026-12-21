-- V2 (DataMine 1.2): sign-in sessions and token versions.
--
-- A session is one sign-in: the browser keeps its refresh token in a cookie and renews its short access tokens with
-- it. The refresh token is not stored: it is the session id, a generation and a signature, and only the current
-- generation (or, for a few seconds, the one before) renews. A session ends when its user signs out, ends it, or is
-- disabled, deleted or given a new password; or when it was not used for a while or reached its maximum age.
-- token_version rises with every change that tokens already issued must not outlive (roles, a role's permissions,
-- the password, disabling); the gateway refuses tokens with an older version.

alter table app_user add column token_version integer default 0 not null;

create table user_session (
    id varchar(36) not null,
    user_id bigint not null,
    generation integer not null,
    created_at timestamp(6) with time zone not null,
    last_used_at timestamp(6) with time zone not null,
    rotated_at timestamp(6) with time zone not null,
    expires_at timestamp(6) with time zone not null,
    user_agent varchar(400),
    address varchar(64),
    primary key (id),
    constraint fk_user_session_user foreign key (user_id) references app_user (id) on delete cascade
);

create index ix_user_session_user on user_session (user_id);
