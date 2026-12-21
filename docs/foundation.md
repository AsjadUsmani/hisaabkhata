# Foundation review

**Branch** · feat/01-foundation  
**Author** · Asjad Usmani

The runtime role has no row-security bypass. Flyway uses the separate schema owner. A transaction binds the actor and business in PostgreSQL, then verifies membership. Unscoped business reads fail closed. The membership self-read policy lets an authenticated user list their own business IDs. Profile reads mask owner-only fields for other roles.

Access cookies last ten minutes. Refresh credentials rotate on use and expire with their 30-day device. Reuse of a spent refresh token revokes that device. A six-digit PIN locks the server session on this device. PIN recovery is by signing out and authenticating again. Host a production deployment behind HTTPS. The HTTP exception is restricted to an explicitly opted-in loopback sandbox.

The local email/SMS adapter writes one-time secrets to a directory external to the served web root. Only the caller with filesystem access can obtain these credentials. Remove local challenge files and never publish them. No live send is simulated. Avoid using real customer identities.

The foundation gate includes tests against separate business owners, forbidden reads and updates, connection reuse, session revocation, CSRF, stale profile updates, repeated commands and one-use mobile codes. For startup and test commands see the root README. A production release additionally needs a verified provider, operational key rotation, a trusted proxy/IP rate-limiting policy, separate migration execution, recovery drills and a security review.
