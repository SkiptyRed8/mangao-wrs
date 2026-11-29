# Live server outage (Nov 16 to Nov 29, 2026)

- The Aiven database `mangao-system-db` (Developer-1 plan, DigitalOcean Singapore, created Oct 17, 2026) ran on Aiven's platform trial. The trial ended and Aiven powered the database off.
- Render then failed its health check: "Instance failed ... HTTP health check failed" on Nov 16, 2026, 12:14 PM. The online server stayed down until Nov 29.
- The deploys made on Nov 29 (7:50 PM, 8:29 PM) failed for the same reason: the health check timed out because the database could not be reached. The code was not the cause; it starts with production settings in CI (workflow "Server start (production settings)").
- **Fix (Nov 29, 9:00 PM Philippine time):**
  - The database was powered on in the Aiven console and restored from its last backup (about Nov 15).
  - Render deployed commit b3bf252.
  - Live check at 9:21 PM: health 200, database ok, 12 users; staff log in 200; the new features answered.
  - Android test with APK 1.0.30: log in and live updates work.
- **Still needed:** the trial is over, so add a payment method in Aiven for the Developer plan, or move to another MySQL database. Otherwise Aiven may power it off again.
- **Checking the server from GitHub:** Actions > "Server ping" (status and Render headers), or "Server status" (full check).
