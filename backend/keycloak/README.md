# Keycloak

`sports-news-realm.json` has all rules for the sign-in. Keycloak 26.4 imports it at the first start.
The tests in `KeycloakTest.java` import the same file and check the rules.

## Start

Put the file in `/opt/keycloak/data/import/` and start Keycloak with `start --import-realm`.
Keycloak replaces these names in the file with environment variables:

| Variable | Example | Note |
|---|---|---|
| `APP_URL` | `https://news.example` | The address of the app, without `/` at the end. The same value as in the backend |
| `KEYCLOAK_CLIENT_SECRET` | a long random text | The same value as in the backend. Make one with `openssl rand -hex 32` |
| `GOOGLE_CLIENT_ID` | from Google | See "Set up Google" |
| `GOOGLE_CLIENT_SECRET` | from Google | See "Set up Google" |
| `ANDROID_REDIRECT_URL` | `https://news.example/android` | Needed for the import, but not used yet. The Android client is off |

**Set all of them.** When a secret is missing, Keycloak does not stop. It then uses the text `${KEYCLOAK_CLIENT_SECRET}` as the secret, and everybody can read that text here. In Docker Compose, write `${KEYCLOAK_CLIENT_SECRET:?}`, so that the start fails.

Keycloak also needs its own settings:

- `KC_HOSTNAME`: its public address, such as `https://sign-in.example`. The backend setting `KEYCLOAK_ISSUER` is this address plus `/realms/sports-news`.
- `KC_PROXY_HEADERS=xforwarded` and `KC_HTTP_ENABLED=true`, when a web server in front of it does the HTTPS.
- `KC_BOOTSTRAP_ADMIN_USERNAME` and `KC_BOOTSTRAP_ADMIN_PASSWORD`, for the first start.
- Its own database.

The admin pages (`/admin` and `/realms/master`) must not be open to the internet. The web server in front must block them.

**After the first start:** in the realm `master`, create your own admin account with a password and with the required user action "Configure OTP". Give it the role `admin`, sign in with it, and delete the first admin account. The rules of this file are not for the realm `master`.

Keycloak imports the file only when the realm does not exist. To change something later, change it in the admin console, and change this file too.

## Add a user with a password

In the admin console, choose the realm `sports-news`.

1. Users → Create user. Fill in the username. The email and the names are optional. The app shows the names.
2. Credentials → Set password. Leave "Temporary" on.
3. Give the username and the password to the user, by two different ways.
4. The user signs in soon. Keycloak then asks for an authenticator app, a new password (12 characters or more) and to save the recovery codes.

Until this first sign-in, the password alone is enough to set up the 2FA. So do not wait long with step 4.

## Set up Google

1. In the [Google Cloud console](https://console.cloud.google.com/), make a project and an OAuth client of the type "Web application".
2. Add one redirect address: `<address of Keycloak>/realms/sports-news/broker/google/endpoint`.
3. Put the client id and the secret in `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET`.

No Google sign-in yet? Use a made-up text for both, and turn off the provider in "Identity providers" → "Google".

## Add a user with Google

You need the Google user id. It is a long number, not the email. Keycloak does not show it for a refused sign-in, so the user must look it up. One way is the [OAuth Playground](https://developers.google.com/oauthplayground/) of Google: ask for the scope `openid`, and read `sub` in the answer.

1. Users → Create user. Fill in the username. **Do not set a password.**
2. Identity provider links → Google → Link account. "User ID" is the Google user id. "Username" is the Google email.
3. The user signs in with the Google button, and sets up the authenticator app and the recovery codes.

An unknown Google account sees a message and can't get in, also when its email is the same as the email of a user. Nothing is linked and no account is made.

The first Google sign-in gives the account the role `google-account`. From then on, a password does not work for it. To change such an account to a password, remove the link and the role.

## Lost phone

- With a recovery code: at the code step, choose "Try another way". Each code works once. Then set up the new phone on the account page (`/realms/sports-news/account`).
- Without a recovery code: in Users → Credentials, delete the rows "Otp" and "Recovery-authn-codes". The next sign-in asks to set up both again. If only "Otp" is deleted, Keycloak asks for a recovery code.
- In both cases, delete the old "Otp" row. A user can't do that alone.

## Good to know

- After 5 wrong passwords or codes, the account is blocked for 1 minute, and longer after more mistakes, up to 15 minutes. Two mistakes within one second also block it. The page does not say so clearly. To end a block, turn off "Temporarily locked" on the page of the user.
- Every sign-in asks for the password (or Google) and a code, also when the browser has a Keycloak session. The account page does the same after a reload.
- On a shared browser, the first user must sign out before another user signs in. Otherwise Keycloak refuses the second one.
- Users can't change their name or email, and can't link a Google account. That needs the role `manage-account` or `manage-account-links`, so **never give these roles to anyone**. The account page still shows a "Link account" button, but it does nothing.
- Block a user: turn off "Enabled". The user can't sign in again, but a session in the app can live for 7 more days. To end all sessions of the app at once, empty the Redis with the sessions.
- "Forgot password" is off, because Keycloak has no email server here. Set a new temporary password for the user instead.

## Updates

1. Read the [upgrade notes](https://www.keycloak.org/docs/latest/upgrading/), and make a backup of the Keycloak database.
2. Change the version of the image, also in `KeycloakTest.java`, and run the tests.
3. Start the new version. It updates its database by itself.

Install security updates quickly.
