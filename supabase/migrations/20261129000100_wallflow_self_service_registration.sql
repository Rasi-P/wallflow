-- Resolve the caller before a profile exists. Only the registration writer may
-- inspect this result. The Data API has already authenticated the JWT.
create function wallflow_private.google_registration_identity()
returns table (owner_id uuid, google_sub text, legacy_held boolean)
language sql stable security definer set search_path = '' as $$
  select account.id, identity.subject, exists (
    select from wallflow_private.legacy_account_map as legacy
    where (legacy.owner_id = account.id or legacy.google_sub = identity.subject)
      and (legacy.owner_id is distinct from account.id or legacy.google_sub <> identity.subject
        or not legacy.legacy_is_active or legacy.workspace_reconciled_at is null)
  )
  from auth.users as account
  join auth.sessions as session on session.user_id = account.id
  cross join lateral (select wallflow_private.verified_google_subject(account.id) as subject) as identity
  where account.id = (select auth.uid()) and not account.is_anonymous
    and (account.banned_until is null or account.banned_until <= statement_timestamp())
    and session.id = case when (select auth.jwt() ->> 'session_id') ~ '^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$'
      then (select (auth.jwt() ->> 'session_id')::uuid) end
    and session.created_at > statement_timestamp() - interval '336 hours'
    and (session.not_after is null or session.not_after > statement_timestamp())
    and identity.subject is not null;
$$;

create role wallflow_registration_writer nologin noinherit nobypassrls;
grant wallflow_registration_writer to current_user;
grant usage on schema public, wallflow_private to wallflow_registration_writer;
grant create on schema wallflow_private to wallflow_registration_writer;

revoke all on function wallflow_private.google_registration_identity() from public, anon, authenticated, service_role;
grant execute on function wallflow_private.google_registration_identity(), wallflow_private.current_owner_id(),
  wallflow_private.initialize_workspace(uuid) to wallflow_registration_writer;

grant select (owner_id), insert (owner_id, is_active) on public.profiles to wallflow_registration_writer;
grant insert (owner_id, google_sub) on wallflow_private.google_account_bindings to wallflow_registration_writer;

create policy registration_read_profile on public.profiles for select to wallflow_registration_writer
  using (owner_id = (select identity.owner_id from wallflow_private.google_registration_identity() as identity));
create policy registration_insert_profile on public.profiles for insert to wallflow_registration_writer
  with check (is_active and owner_id = (
    select identity.owner_id from wallflow_private.google_registration_identity() as identity where not identity.legacy_held
  ));
create policy registration_insert_binding on wallflow_private.google_account_bindings for insert to wallflow_registration_writer
  with check ((owner_id, google_sub) in (
    select identity.owner_id, identity.google_sub from wallflow_private.google_registration_identity() as identity where not identity.legacy_held
  ));

create function wallflow_private.register_google_account()
returns uuid
language plpgsql volatile security definer set search_path = '' as $$
declare
  caller uuid;
  identity record;
begin
  select actor.owner_id into caller from wallflow_private.google_registration_identity() as actor;
  if caller is null then
    raise exception 'This account cannot register a workspace.' using errcode = '42501';
  end if;

  -- Synchronize with the operator's existing account reconciliation path.
  perform pg_advisory_xact_lock(hashtextextended(caller::text, 0));
  select * into identity from wallflow_private.google_registration_identity();
  if not found or identity.owner_id is distinct from caller or identity.legacy_held then
    raise exception 'This account cannot register a workspace.' using errcode = '42501';
  end if;

  if wallflow_private.current_owner_id() = caller then
    return wallflow_private.initialize_workspace(caller);
  end if;

  insert into public.profiles (owner_id, is_active) values (caller, true)
  on conflict (owner_id) do nothing;
  if not found then
    raise exception 'This account cannot register a workspace.' using errcode = '42501';
  end if;

  begin
    insert into wallflow_private.google_account_bindings (owner_id, google_sub) values (caller, identity.google_sub);
  exception when unique_violation then
    raise exception 'This account cannot register a workspace.' using errcode = '42501';
  end;

  return wallflow_private.initialize_workspace(caller);
end;
$$;

alter function wallflow_private.register_google_account() owner to wallflow_registration_writer;
revoke create on schema wallflow_private from wallflow_registration_writer;

create function public.register_wallflow_google_account()
returns uuid
language sql volatile security invoker set search_path = '' as $$
  select wallflow_private.register_google_account();
$$;

revoke all on function public.register_wallflow_google_account(), wallflow_private.register_google_account()
  from public, anon, authenticated, service_role;
grant execute on function public.register_wallflow_google_account(), wallflow_private.register_google_account()
  to authenticated;
