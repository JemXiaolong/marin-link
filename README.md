# Marin Link

Android app to chat with the Claude Code sessions running on Luis's laptops (PC1, PC2):
each session is a chat, its transcript shown as messages and tool calls, with a box to write
to it, buttons for Claude's permission prompts, and a way to open a new session.

## How it reaches the laptops

```
phone ── HTTPS ──> agromarin.mx/marin-link/api  (marin-link-api, user lmmg on ovh-xiuman)
                        │  ssh through /srv/ai/espejo/<host>.sock (reverse Unix socket kept by the laptop)
                        ▼
                   laptop: espejo-attach (forced command) → tmux -L espejo → claude
```

- Login is the Odoo login (`marin190`); the API grants a token only to members of the Odoo
  group `marin_link.group_users`. The app stores no credentials, only that token.
- The server side (API, `remote-control`, `espejo` user and sshd rule) is not in this repo yet;
  it is to be codified in `agromarin-infra`.

## Build

```bash
export JAVA_HOME=~/.local/jdk/jdk-25.0.4.1+1
./gradlew assembleRelease   # signed with the fleet key when keystore.properties exists
```

`keystore.properties` (gitignored) points at the fleet keystore, the same one as Odoo Companion.
