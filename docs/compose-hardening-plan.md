# Compose files hardened - Plan
Status: in progress · Date: 2026-12-24

## Goal
A mistake or a hole in one container must not open the whole database. Source: security review 2026-12-24, user chose it as the next item.

## Scope / non-goals
- In: `server_docker/docker-compose.yml`, the local `docker-compose.yml`, `.env.example`, and the steps on each host.
- Out: app code, Redis password, how Nginx is set up.

## Decisions
| # | Question | Decision | Why | Date |
|---|---|---|---|---|
| 1 | Database page (mongo-express) on the servers | Commented out | The user checks whether it is needed at all | 2026-12-24 |
| 2 | MongoDB port 27017 on the servers | Not published | Nothing connects from outside | 2026-12-24 |
| 3 | Port 8080 | Stays published | Nginx runs on another machine | 2026-12-24 |
| 4 | MongoDB user of the app | Own user with `readWrite` on `db`, created with one command per host | The app needs no more: reads, writes, indexes, ping | 2026-12-24 |
| 5 | MongoDB version | Pinned to the major version that runs now | A new major version can't simply be undone | 2026-12-24 |
| 6 | Local setup (proposed) | Keeps root and the database page, all ports only on `127.0.0.1` | No real data; IntelliJ and Compass keep working | 2026-12-24 |
| 7 | Address allowed to set the real client IP (proposed) | Only the Nginx machine, `RATE_LIMIT_TRUSTED_PROXIES` in `.env` of each host | Otherwise the login limits can be avoided from inside the network | open |
| 8 | `server_docker/docker-compose.yml` | Same as the real file of production, plus these changes; database logs with a size limit | Repo and server can be compared | 2026-12-24 |

## Reuse
- `RATE_LIMIT_TRUSTED_PROXIES` already exists, no code change for decision 7.
- `backup.sh` and `update.sh` use `docker compose exec`, so they need no published port. `backup.sh` keeps using the root user from `.env`.

## Design
New in `.env`: `MONGODB_APP_USERNAME`, `MONGODB_APP_PASSWORD`. `SPRING_DATA_MONGODB_URI` in the server file uses them. The root user stays for the backup and for creating users.

## Compatibility + migration
- No data changes. The compose files on the hosts are edited by hand, so nothing changes there by itself.
- The user must exist before the app starts with the new address, otherwise the app can't log in to MongoDB.
- Rollback on a host: put the old compose file back and run `docker compose up -d`. The root user is untouched.

## Steps
1. Repo: both compose files, `.env.example`, `README.md` (steps for a host), `Todo.md` (release checklist). 5 files. Check: `docker compose config` for both files; in throwaway containers create the user with exactly the command from the README on a MongoDB with login, start the server with it, register and log in, and prove that the user can't read other databases.
2. Test server: the user follows the steps. Check: app works, `backup.sh` works, monitoring shows real client addresses.
3. Production: the same, with the public release at the latest.

## Steps on a host (final commands come from step 1, tested)
1. Run `backup.sh`.
2. Add the two new values to `.env`, the password from `openssl rand -hex 32`.
3. Create the user with the command.
4. Edit the compose file, then `docker compose up -d`.
5. Set `RATE_LIMIT_TRUSTED_PROXIES`, restart the app and check in the monitoring that different users have different addresses. If all share one address, take the setting back: they would share one rate limit.

## Done criteria + verification
- MongoDB and the database page are not reachable from another machine.
- The app runs with a user that can't leave `db`.
- A backup made after the change can be read.

## Open points
- MongoDB version on both hosts (decision 5).
- The compose file on a host differs from the repo (user 2026-12-24): other published ports, MongoDB port already closed, database page with login, `RATE_LIMIT_TRUSTED_PROXIES` without a default. The repo file should become the same as the real one, so that both can be compared.
- Decision 7: `RATE_LIMIT_TRUSTED_PROXIES` is set on production (private ranges); narrowing it to the Nginx machine is up to the user.
