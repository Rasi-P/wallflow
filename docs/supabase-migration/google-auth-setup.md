# Google Auth setup and account mapping

WALLFLOW uses Supabase Auth with Google PKCE and explicit callback handling. Use a disposable local Supabase stack for registration and database tests. Hosted OAuth tests and configuration changes require separate authorization.

## Provider and callbacks

For an approved environment, configure the Google OAuth client's consent screen, authorized Supabase provider callback, and test users. Store the client ID and secret in that environment's Supabase Google provider settings. The adapter uses Supabase's standard Google identity scopes.

| Environment | Google’s authorized redirect URI | WALLFLOW callback allowed by Supabase |
| --- | --- | --- |
| Local Supabase stack | `http://127.0.0.1:55321/auth/v1/callback` using the checked-in API port. Confirm the exact URL configured for the local provider. | `http://localhost:5173/auth/callback` |
| Hosted development | `https://<development-project-ref>.supabase.co/auth/v1/callback` | `http://localhost:5173/auth/callback` or the exact development app origin with `/auth/callback` |
| Existing WALLFLOW website and Android app | The `https://<project-ref>.supabase.co/auth/v1/callback` shown by the existing Supabase project | `https://wallflow-chi.vercel.app/auth/callback` and `https://wallflow-chi.vercel.app/auth/native/android/callback` |

Set the Auth Site URL to the app origin for each project. Use exact callback allowlists and separate production and development credentials. If serving local Vite on another port, add the exact callback for that origin. Keep unused providers and manual linking disabled. Run provider secrets through the local environment or Supabase provider settings and use the publishable key in Vite.

For an approved local Google OAuth rehearsal, configure the local provider with environment references. This example is for local use with the checked-in API port.

```toml
[auth.external.google]
enabled = true
client_id = "env(WALLFLOW_LOCAL_GOOGLE_CLIENT_ID)"
secret = "env(WALLFLOW_LOCAL_GOOGLE_CLIENT_SECRET)"
redirect_uri = "http://127.0.0.1:55321/auth/v1/callback"
```

## Browser flow

1. Start `signInWithOAuth` with the Google provider and the configured app callback as `redirectTo`. Request Google’s account chooser so the user can switch accounts after signing out.
2. After the return to WALLFLOW, pass the authorization code to `exchangeCodeForSession` exactly once in the browser that started the PKCE flow. Clean the callback URL and navigate to a fixed app destination. Keep callback failures and cancel/retry visible to the user.
3. Verify the signed-in identity and workspace eligibility before showing account data. Use SDK session persistence and token refresh with account-scoped auth events. Expired sessions require reauthentication. Support simultaneous sessions on phone and laptop.
4. Resolve pending edits before explicit sign-out when possible. On sign-out, session expiry, or an account-change signal, stop writes, reminders, and subscriptions, conceal the previous workspace, and scope any saved recovery payload to the verified previous owner.

The SQL read gate checks the session row and a 14-day maximum age. Supabase’s configurable time-box applies at refresh and requires an eligible plan. The app uses SDK-managed browser credentials. Decide whether to retain that credential model or add an HttpOnly session layer before production rollout.

## Self-service registration

Migration `20261129000100_wallflow_self_service_registration.sql` adds `register_wallflow_google_account()`. Web and Android try the existing workspace initializer first. On an eligibility denial, a verified session can invoke registration with an empty request body. The database verifies the current session and the single Google identity in `auth.identities`. It checks bans, inactive profiles and legacy holds, then creates the profile, Google binding and initial workspace in one transaction. A retry returns the same workspace. Data API and Realtime authorization use the existing owner policies.

Test the migration on a disposable local stack with `supabase test db --local` and `npm run test:supabase:api` using credentials from that local stack. Test two previously unused Google identities on the website and the matching Android APK only after hosted testing is authorized. New Google accounts on a project without the migration still need operator reconciliation. Verify the existing Android Supabase redirect allowlist and the App Links certificate separately. The checklist capture migration is required to test capture with a checklist.

To disable self-service registration after an approved rollout, revoke both execution grants in the intended environment. The existing initializer continues serving eligible workspaces, including those already provisioned.

```sql
revoke execute on function public.register_wallflow_google_account(),
  wallflow_private.register_google_account() from authenticated;
```

## Approve a development test account before self-service registration

1. Use the development project from [local development](local-development.md), sign in once with your development test Google account, and record its Auth user UUID from the development dashboard.
2. In that same development project's SQL editor, inspect the managed identity's provider and subject. Confirm that the candidate has exactly one identity and that its Google `provider_id` and identity `sub` agree. Approve a new synthetic test account with the operator function.

```sql
select provider, provider_id, identity_data ->> 'sub' as subject
from auth.identities
where user_id = '<development-auth-user-uuid>'::uuid;

select wallflow_private.reconcile_google_account(
  '<development-auth-user-uuid>'::uuid,
  '<verified-development-google-subject>'
);
```

3. A null reconciliation result means the new test profile was approved. A legacy UUID means the mapping is held for a future migration. For an approved account, choose **Retry session check**. Confirm the first board appears, cancel a separate sign-in, reload the page, sign out, and switch to a second approved account. Check both accounts on the approved development origin.

## Existing users

The private reconciliation function compares Django’s recorded Google `sub` with the single trusted Google identity in `auth.identities`. It records the original Django user UUID and the verified Supabase owner UUID. Duplicate mappings, other providers, misleading user metadata, mismatched subjects, and disabled legacy accounts cannot claim a workspace. Any already recorded match stays ineligible for cloud workspace access until a separately approved migration imports and reconciles its data. Use synthetic legacy mappings for development tests.

- [Supabase Google provider](https://supabase.com/docs/guides/auth/social-sign-in/auth-google)
- [Auth redirect URLs](https://supabase.com/docs/guides/auth/redirect-urls)
- [PKCE flow](https://supabase.com/docs/guides/auth/sessions/pkce-flow)
- [Google OpenID Connect claims](https://developers.google.com/identity/openid-connect/openid-connect#an-id-tokens-payload)
