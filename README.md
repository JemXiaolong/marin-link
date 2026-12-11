# Marin Link

Android app to chat with the Claude Code sessions running on the team's laptops: each session
is a chat, its transcript shown as messages and tool calls, with a box to write to it, buttons
for Claude's questions, and a way to open a new session.

## Access

There are no accounts or passwords in the app.

1. An administrator makes a single-use code on the server; it expires in 10 minutes.
2. The app creates a key pair inside the Android Keystore and registers the public key with that
   code. The private key cannot leave the phone. Each person has one paired phone.
3. To open the app, the server sends a one-time challenge and the phone signs it, which Android
   allows only after a fingerprint or the phone's PIN. The session lasts one hour, lives only in
   memory, and closes after two minutes away from the app.

The server checks the pairing on every call, so revoking a phone takes effect at once. The server
side is not in this repository.

## Build

```bash
export JAVA_HOME=~/.local/jdk/jdk-25.0.4.1+1
./gradlew assembleRelease   # signed with the fleet key when keystore.properties exists
tools/release.sh --notes "..."   # publish the pushed commit; installed apps update from it
```
