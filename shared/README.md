# Shared Contracts & Assets

Single source of truth shared between `../android/`, `../ios/`, and `../services/room-recon/`.

- **`openapi.json`** — FastAPI contract for the local RTX GPU room-reconstruction service (`/health`, `/jobs`, `/jobs/{id}/resolve-point`).
  - Verified against Python FastAPI schema by `services/room-recon/tests/test_transport.py`.
  - Verified against Kotlin wire models by `android/app/src/test/java/com/arvr/app/roomui/RoomReconClientTest.kt`.
