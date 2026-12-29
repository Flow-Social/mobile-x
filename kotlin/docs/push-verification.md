# Push verification on test devices

Use a test environment and disposable accounts. Record the OS, app build, delivery count and destination screen. Keep account details, message contents, device identifiers and tokens out of reports.

## iOS build

For a provisioned test build with Push Notifications enabled, set `FLOW_PUSH_ENTITLEMENTS` to `iosApp/PushNotifications.entitlements` in Xcode. Check that the signed entitlement matches the provider environment. Leave the setting unset for a build without push capability.

## Device checks

1. On Android and iPhone, allow notifications and send a test message from another account. Repeat after denying permission. Check that the conversation still updates in the app.
2. On two Android devices using the same account, acknowledge a message on one and delay the other. Check that fallback delivery targets only the unacknowledged device. Repeat after disconnecting the socket, entering Doze and restarting the app.
3. Tap a message and a reply notification with the app in the background and after a cold start. Verify the destination chat and message anchor. Check foreground handling for duplicates.
4. Mute the chat, send a message and check that chat history updates without an alert. Unmute and verify the next message.

Record untested cases explicitly. Simulator builds and provider unit tests do not establish device delivery.
