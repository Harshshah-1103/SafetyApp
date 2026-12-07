# SafePath Firestore Security Specification

## 1. Data Invariants
1. Every device document `/devices/{deviceId}` must match `^SP-[A-Z0-9]{4}-[A-Z0-9]{4}$` and bind `ownerUid` to `request.auth.uid` on creation.
2. Top-level collection listing on `/devices` is strictly disabled (`allow list: if false`) so unlinked users cannot enumerate or scrape devices.
3. Parent devices access a specific child device strictly by exact `deviceId` lookup (`get` on `/devices/{deviceId}`) and query its `/devices/{deviceId}/locations` subcollection.
4. Only the publishing child device (`ownerUid == request.auth.uid` on the parent `/devices/{deviceId}` doc) can create telemetry records in `/devices/{deviceId}/locations/{locationId}`, update `/devices/{deviceId}`, or transition `/devices/{deviceId}/commands/location_enable` to `ACKNOWLEDGED`.
5. Timestamps (`createdAt`, `updatedAt`, `requestedAt`) must equal `request.time`, and `rawNetworkData` is bounded to at most 20 entries.
6. Only `/devices/{deviceId}/commands/location_enable` (`action == 'ENABLE_LOCATION'`) may be written by a signed-in paired user knowing `deviceId`; collection listing on `/commands` is disabled.

## 2. Adversarial Payloads Blocked
1. Enumerating `/devices` or `/devices/{deviceId}/commands` via collection list query (`PERMISSION_DENIED`).
2. Creating `/devices/invalid_id` or >128 char ID (`PERMISSION_DENIED`).
3. Spoofing `ownerUid` or `requestedByUid` to another user's UID (`PERMISSION_DENIED`).
4. Updating `/devices/{deviceId}` from a non-owner account (`PERMISSION_DENIED`).
5. Injecting shadow field `isAdmin: true` on create/update (`PERMISSION_DENIED`).
6. Mutating `createdAt` or `ownerUid` during update (`PERMISSION_DENIED`).
7. Writing `source: "SPOOFED"` outside `['GPS', 'FUSED', 'WIFI', 'CELL', 'ENFORCED_WIFI', 'ENFORCED_CELL', 'CACHED', 'IP', 'MANUAL']` (`PERMISSION_DENIED`).
8. Writing `latitude: 999` or `batteryLevel: 500` (`PERMISSION_DENIED`).
9. Injecting `rawNetworkData` with >20 entries (`PERMISSION_DENIED`).
10. Spoofing `createdAt` or `requestedAt` with a past client timestamp (`PERMISSION_DENIED`).
11. Writing to `/devices/{deviceId}/locations/{locationId}` or `/commands/location_enable` when parent `/devices/{deviceId}` does not exist (`PERMISSION_DENIED`).
12. Deleting historical location fixes or command records from client SDK (`PERMISSION_DENIED`).
