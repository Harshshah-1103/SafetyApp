# SafePath Firestore Security Specification

## 1. Data Invariants
1. Every device document `/devices/{deviceId}` must match `^SP-[A-Z0-9]{4}-[A-Z0-9]{4}$` and bind `ownerUid` to `request.auth.uid` on creation.
2. Top-level collection listing on `/devices` is strictly disabled (`allow list: if false`) so unlinked users cannot enumerate or scrape devices.
3. Parent devices access a specific child device strictly by exact `deviceId` lookup (`get` on `/devices/{deviceId}`) and query its `/devices/{deviceId}/locations` subcollection.
4. Only the publishing child device (`ownerUid == request.auth.uid` on the parent `/devices/{deviceId}` doc) can create telemetry records in `/devices/{deviceId}/locations/{locationId}` or update `/devices/{deviceId}`.
5. Timestamps (`createdAt`, `updatedAt`) must equal `request.time`, and `rawNetworkData` is bounded to at most 20 entries.

## 2. Adversarial Payloads Blocked
1. Enumerating `/devices` via collection list query (`PERMISSION_DENIED`).
2. Creating `/devices/invalid_id` or >128 char ID (`PERMISSION_DENIED`).
3. Spoofing `ownerUid` to another user's UID (`PERMISSION_DENIED`).
4. Updating `/devices/{deviceId}` from a non-owner account (`PERMISSION_DENIED`).
5. Injecting shadow field `isAdmin: true` on create/update (`PERMISSION_DENIED`).
6. Mutating `createdAt` or `ownerUid` during update (`PERMISSION_DENIED`).
7. Writing `source: "SPOOFED"` outside `['GPS', 'WIFI', 'CELL']` (`PERMISSION_DENIED`).
8. Writing `latitude: 999` or `batteryLevel: 500` (`PERMISSION_DENIED`).
9. Injecting `rawNetworkData` with >20 entries (`PERMISSION_DENIED`).
10. Spoofing `createdAt` with a past client timestamp (`PERMISSION_DENIED`).
11. Writing to `/devices/{deviceId}/locations/{locationId}` when parent `/devices/{deviceId}` does not exist (`PERMISSION_DENIED`).
12. Deleting historical location fixes from client SDK (`PERMISSION_DENIED`).
