# MovieAdda MovieBox Gateway

Separate FastAPI service for MovieAdda. This folder is deployed independently from the Android app using Render's Blueprint flow.

## Deploy
1. In Render, choose **New → Blueprint** and connect this repository.
2. Render detects `moviebox-server/render.yaml`.
3. Add the provider-issued API base URL and token as environment variables in the Render dashboard. Do not commit credentials.
4. Deploy and verify `/health`.

## Current status
The health endpoint is ready. The MovieBox provider adapter is intentionally not enabled yet: implement it only against the provider's documented/authorized API contract. Do not add headers or code intended to evade VIP, geographic, risk, subscription, or other access restrictions.

## Environment
- `MOVIEBOX_API_BASE`: provider-documented API base URL.
- `MOVIEBOX_API_TOKEN`: provider-issued token, stored only in Render environment variables.
- `ALLOWED_ORIGINS`: comma-separated allowed app origins; configure narrowly if browser clients are used.
