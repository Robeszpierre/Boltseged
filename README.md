# Boltséged.hu

Initial production-oriented foundation for a small DHL Express shipping and billing application.

## Stack

- `backend`: Java 21, Spring Boot 3, Spring Security, JPA, PostgreSQL, Flyway
- `frontend`: Vue 3, Vite, TypeScript, Pinia, Vue Router
- `infra`: Docker Compose, PostgreSQL, Caddy

## Run locally

1. Copy `.env.example` to `.env` and set `JWT_SECRET` to a long random value. The `.env` file is ignored by Git. To test Billingo locally, set `BILLINGO_API_KEY`; leaving it empty keeps Billingo optional.
2. Start the complete local stack:

   ```sh
   docker compose up -d
   ```

3. Open `http://127.0.0.1`.

The local stack uses `infra/Caddyfile.local`, plain HTTP and no local TLS certificate requests or manual Caddy reload. PostgreSQL and stored labels use named volumes. Do not run `docker compose down -v` when the local database must be retained.
Use `docker compose up -d --build` only when application images need rebuilding after source changes.

For source-level development, PostgreSQL can instead be started with `docker compose up -d postgres`, the API with `cd backend; ./mvnw spring-boot:run` (Windows: `mvnw.cmd spring-boot:run`), and the frontend with `cd frontend; npm install; npm run dev`.

The API listens on `http://localhost:8080`, and the Vite app on `http://localhost:5173`.
Flyway runs automatically at backend startup. The first administrator is provisioned from `ADMIN_EMAIL` and `ADMIN_PASSWORD` when the database is empty.

## Docker

The default `docker-compose.yml` is local-only and publishes the application on host port 80. Production uses the separate `compose.prod.yaml` and the VPS's existing Caddy proxy; production domains, TLS, networks and persistent volumes are not part of the local proxy configuration.

## VPS production deployment

The production deployment is intentionally separate from the development `docker-compose.yml`. Boltseged does **not** publish or own host ports 80/443; the existing VPS Caddy container remains the only public listener.

1. Create the shared external proxy network once:

   ```sh
   docker network create public-proxy
   ```

2. Clone this repository to `/opt/boltseged`.
3. Copy `.env.prod.example` to `.env.prod` and set the production database credentials, JWT secret, administrator credentials, and DHL credentials.
4. Start Boltseged:

   ```sh
   cd /opt/boltseged
   docker compose -f compose.prod.yaml --env-file .env.prod up -d --build
   ```

Attach the existing Caddy container to `public-proxy`, then route `boltseged.hu` to `boltseged-frontend` and `/api/*` to `boltseged-backend:8080`. This keeps frontend and API requests same-origin at `https://boltseged.hu/` and `https://boltseged.hu/api/`.

## Tests

`cd backend; ./mvnw test` (Windows: `mvnw.cmd test`)

## Configuration

See `.env.example`. DHL calls are intentionally behind `ShippingProvider`; until official MyDHL credentials and the applicable account-specific schema are configured, the adapter fails clearly rather than fabricating DHL responses.

Required production variables include PostgreSQL credentials, `JWT_SECRET`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `DHL_API_USERNAME`, `DHL_API_PASSWORD`, `DHL_ACCOUNT_NUMBER`, `DHL_TEST_MODE`, and `LABEL_STORAGE_PATH`. `DHL_API_BASE_URL` is optional; leave it blank to select the official test or production URL from `DHL_TEST_MODE`. `CORS_ALLOWED_ORIGINS` may be added when the deployment requires explicit cross-origin configuration.

## API outline

- `POST /api/auth/login`
- `GET /api/me`
- Customer: `GET /api/shipments`, `POST /api/shipments/quote`, `POST /api/shipments`, `GET /api/shipments/{id}`, `GET /api/shipments/{id}/labels/{labelId}`
- Admin: `GET /api/admin/accounts`, `POST /api/admin/accounts`, `PATCH /api/admin/accounts/{id}`, `GET /api/admin/billing`, `POST /api/admin/billing/invoice`

Shipment creation accepts an idempotency key in `Idempotency-Key`; the key is unique per account and repeated requests return the original shipment. DHL REST uses the official `GET /rates` operation for one package, `POST /rates` for multipiece quotes, and `POST /shipments` for shipment/label creation. Set `DHL_TEST_MODE=true` for `https://express.api.dhl.com/mydhlapi/test`, or false for production.
