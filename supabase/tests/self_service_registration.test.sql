\set ON_ERROR_STOP on
begin;

select '1..5';

create function pg_temp.registration_owner(n integer) returns uuid language sql immutable as $$
  select ('51000000-0000-4000-8000-' || lpad(n::text, 12, '0'))::uuid;
$$;

create function pg_temp.registration_session(n integer) returns uuid language sql immutable as $$
  select ('52000000-0000-4000-8000-' || lpad(n::text, 12, '0'))::uuid;
$$;

create function pg_temp.act_as_registration_user(n integer, session_number integer default null)
returns void language plpgsql as $$
begin
  perform set_config('request.jwt.claims', jsonb_build_object('role', 'authenticated',
    'sub', pg_temp.registration_owner(n), 'session_id', pg_temp.registration_session(coalesce(session_number, n)))::text, true);
end;
$$;

create function pg_temp.assert_registration(condition boolean, description text) returns void language plpgsql as $$
begin
  if condition is distinct from true then raise exception 'Registration assertion failed: %', description; end if;
end;
$$;

create function pg_temp.expect_registration_denied() returns void language plpgsql as $$
begin
  perform public.register_wallflow_google_account();
  raise exception 'Expected registration to be denied';
exception when insufficient_privilege then
  return;
end;
$$;

insert into auth.users (id, email, is_anonymous, banned_until, raw_user_meta_data)
select pg_temp.registration_owner(n), 'registration-' || n || '@example.invalid', n = 10,
  case when n = 6 then now() + interval '1 day' end,
  '{"provider":"google","sub":"untrusted-user-metadata"}'
from generate_series(1, 16) as users(n);

insert into auth.identities (id, user_id, provider, provider_id, identity_data)
select gen_random_uuid(), pg_temp.registration_owner(n), case when n = 3 then 'email' else 'google' end,
  'registration-subject-' || n, jsonb_build_object('sub', 'registration-subject-' || case when n = 5 then 99 else n end)
from generate_series(1, 16) as users(n);
insert into auth.identities (id, user_id, provider, provider_id, identity_data)
values (gen_random_uuid(), pg_temp.registration_owner(4), 'email', 'registration-extra-identity', '{}');

insert into auth.sessions (id, user_id, created_at, not_after)
select pg_temp.registration_session(n), pg_temp.registration_owner(n),
  case when n = 11 then now() - interval '15 days' else now() end,
  case when n = 12 then now() - interval '1 second' end
from generate_series(1, 16) as users(n) where n <> 14;

insert into public.profiles (owner_id, is_active)
values (pg_temp.registration_owner(7), false), (pg_temp.registration_owner(9), true), (pg_temp.registration_owner(13), true);
insert into wallflow_private.google_account_bindings (owner_id, google_sub)
values (pg_temp.registration_owner(9), 'registration-subject-9'), (pg_temp.registration_owner(13), 'old-registration-subject');
insert into wallflow_private.legacy_account_map (legacy_user_id, google_sub, legacy_is_active, owner_id, verified_at, workspace_reconciled_at)
values (gen_random_uuid(), 'registration-subject-8', true, null, null, null),
  (gen_random_uuid(), 'registration-subject-9', true, pg_temp.registration_owner(9), now(), now()),
  (gen_random_uuid(), 'registration-subject-16', false, null, null, null);

set local role anon;
do $$ begin perform pg_temp.expect_registration_denied(); end; $$;
reset role;

set local role authenticated;
do $$
declare
  actor integer;
begin
  for actor in select unnest(array[3, 4, 5, 6, 7, 8, 10, 11, 12, 13, 14, 16]) loop
    perform pg_temp.act_as_registration_user(actor);
    perform pg_temp.expect_registration_denied();
  end loop;
  perform pg_temp.act_as_registration_user(1, 2);
  perform pg_temp.expect_registration_denied();
  perform set_config('request.jwt.claims', jsonb_build_object('sub', pg_temp.registration_owner(1),
    'session_id', 'malformed', 'role', 'authenticated')::text, true);
  perform pg_temp.expect_registration_denied();
end;
$$;
reset role;

select pg_temp.assert_registration((select count(*) = 3 from public.profiles
  where owner_id::text like '51000000-0000-4000-8000-%'), 'denied calls did not create profiles');
select pg_temp.assert_registration((select not is_active from public.profiles
  where owner_id = pg_temp.registration_owner(7)), 'inactive profile remained inactive');
select 'ok 1 - provider, session, ban, inactive profile, binding and legacy checks fail closed';

set local role authenticated;
do $$
declare
  first_id uuid;
  second_id uuid;
begin
  perform pg_temp.act_as_registration_user(1);
  first_id := public.register_wallflow_google_account();
  perform pg_temp.assert_registration(first_id = public.register_wallflow_google_account(), 'repeat registration');
  perform pg_temp.assert_registration(first_id = public.initialize_wallflow_workspace(pg_temp.registration_owner(1)), 'reuse initializer');

  perform pg_temp.act_as_registration_user(2);
  second_id := public.register_wallflow_google_account();
  perform pg_temp.assert_registration(first_id <> second_id, 'separate workspaces');
  perform pg_temp.assert_registration((select count(*) = 1 and bool_and(id = second_id) from public.workspaces), 'owner-only workspaces');
  perform pg_temp.assert_registration(public.read_wallflow_workspace_preview(pg_temp.registration_owner(1)) is null, 'other owner preview');
end;
$$;
reset role;

select pg_temp.assert_registration((select count(*) = 2 and bool_and(binding.google_sub = 'registration-subject-' || n)
  from generate_series(1, 2) as users(n)
  join wallflow_private.google_account_bindings as binding on binding.owner_id = pg_temp.registration_owner(n)
  join public.workspaces as workspace using (owner_id)
  join public.boards as board on board.workspace_id = workspace.id and board.id = workspace.active_board_id
  join public.board_preferences as prefs on prefs.board_id = board.id), 'managed identity bindings and default boards');
select pg_temp.assert_registration((select count(*) = 2 from public.boards
  where owner_id in (pg_temp.registration_owner(1), pg_temp.registration_owner(2))), 'one board per new user');
select 'ok 2 - new Google accounts get one private workspace and one initial board each';

set local role authenticated;
do $$
declare
  existing_id uuid;
begin
  perform pg_temp.act_as_registration_user(9);
  existing_id := public.initialize_wallflow_workspace(pg_temp.registration_owner(9));
  perform pg_temp.assert_registration(existing_id = public.register_wallflow_google_account(), 'already reconciled account');
end;
$$;
reset role;
select 'ok 3 - existing reconciled accounts retain their workspace';

create function pg_temp.reject_test_board() returns trigger language plpgsql as $$
begin
  if new.owner_id = pg_temp.registration_owner(15) then raise exception 'forced initial board failure'; end if;
  return new;
end;
$$;
create trigger reject_test_board before insert on public.boards for each row execute function pg_temp.reject_test_board();

set local role authenticated;
do $$
begin
  perform pg_temp.act_as_registration_user(15);
  perform public.register_wallflow_google_account();
  raise exception 'expected initial board failure';
exception when raise_exception then
  if sqlerrm <> 'forced initial board failure' then raise; end if;
end;
$$;
reset role;

select pg_temp.assert_registration(not exists(select from public.profiles where owner_id = pg_temp.registration_owner(15))
  and not exists(select from wallflow_private.google_account_bindings where owner_id = pg_temp.registration_owner(15))
  and not exists(select from public.workspaces where owner_id = pg_temp.registration_owner(15)), 'creation rolled back');
select 'ok 4 - an initializer failure rolls back all registration rows';

revoke execute on function public.register_wallflow_google_account(), wallflow_private.register_google_account() from authenticated;
set local role authenticated;
do $$
begin
  perform pg_temp.act_as_registration_user(1);
  perform pg_temp.expect_registration_denied();
  perform pg_temp.assert_registration(public.initialize_wallflow_workspace(pg_temp.registration_owner(1)) is not null, 'use after disabling registration');
end;
$$;
reset role;
select 'ok 5 - disabling registration leaves provisioned workspaces usable';

rollback;
