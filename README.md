# OpenClub

An open-source, free-to-use platform for clubs, starting with sports clubs and a floorball-club use case. It helps volunteers manage members, teams, trainings, helpers, fees and announcements without expensive software or a large technical team.

## Status

**Real member data approved for the pilot club** since 2026-12-14 (M2, [ADR-0008 addendum 60](docs/decisions/0008-owner-decisions-2026-11-18.md#addendum-60--m2-real-member-data-approved-2026-12-14)); the hosted demo stays synthetic. Each installation serves **one club** with its own PostgreSQL database ([ADR-0005](docs/decisions/0005-single-club-installation.md)), in German, English, French and Italian.

- **What it does today:** [docs/features.md](docs/features.md). How to use it: the [guides](docs/guides/README.md) for members and parents, coaches, the treasurer and administrators.
- **Accepted:** M1, the hosted synthetic demo (2026-12-09, addendum 57), and M2, real member data for the pilot club (2026-12-14, addendum 60; [#12](https://github.com/dkoller/OpenClub/issues/12), [#27](https://github.com/dkoller/OpenClub/issues/27), [#180](https://github.com/dkoller/OpenClub/issues/180)).
- **Authoritative status:** the [roadmap](docs/roadmap.md#delivery-gates), the [decision log](docs/decisions/0008-owner-decisions-2026-11-18.md) and the [open issues](https://github.com/dkoller/OpenClub/issues).

## Documentation

Every document by area: [docs/README.md](docs/README.md). Start with the [HTTP API contract](docs/contracts/openapi-v1.yaml), the [operator guide](docs/operations/operator-guide.md) (running a server), the [Infomaniak demo runbook](docs/deployment/infomaniak-demo.md) and the [agent rules](AGENTS.md).

## Contributing

Run locally with `docker compose up -d --build`; stop with `docker compose down` (data persists). See [cross-platform startup](docs/concepts/ai/one-command-run.md). For an opt-in, synthetic Keycloak login, follow [local provider setup](docs/development/keycloak-local.md) and operator-only first-club bootstrap; default Compose starts without authentication. For native development, use the checked-in `apps/api/gradlew` (or `gradlew.bat` on Windows) and `pnpm install --frozen-lockfile` in `apps/web`. Keep each PR at or below 5,000 changed lines, follow [agent rules](AGENTS.md), and update [affected documentation](docs/contributing/documentation.md) in the **same PR**.

## License

[MIT](LICENSE).
