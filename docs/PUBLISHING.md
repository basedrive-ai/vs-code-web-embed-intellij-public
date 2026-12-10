# Publishing Claude Code GUI: VS Code Embed

For maintainers: how a release gets to the JetBrains Marketplace and GitHub.

## Every release

1. Bump `version` in `build.gradle.kts`, and add a `## <version>` section at the top of `CHANGELOG.md`. The build
   fails without that section: it becomes the Marketplace's *What's New*.
2. Build and check:
   ```bash
   export JAVA_HOME="/Applications/IntelliJ IDEA.app/Contents/jbr/Contents/Home"
   ./gradlew clean check buildPlugin verifyPlugin   # check = Kotlin tests + the bridge's Node tests
   ```
   `verifyPlugin` must say **Compatible** (no internal, deprecated-for-removal or experimental API problems).
3. Try `build/distributions/vscode-embed-<version>.zip` in a real IntelliJ (Install Plugin from Disk), including on a
   project that isn't trusted yet, and `python3 scripts/e2e.py` (with the registry key `vscodeembed.dev.tools` on).
4. Sign and upload (below), then tag `v<version>` and create the GitHub release with the zip attached.

## Signing and uploading

The Marketplace wants signed plugins. Gradle reads the secrets from environment variables only:

| Variable | What |
|---|---|
| `CERTIFICATE_CHAIN` | The certificate chain (PEM text) |
| `PRIVATE_KEY` | The private key (PEM text) |
| `PRIVATE_KEY_PASSWORD` | Its password |
| `PUBLISH_TOKEN` | A Marketplace token: JetBrains Marketplace → your profile → **My Tokens** |

Make the key and certificate once, and keep them out of the repository (a password manager is a good place):

```bash
openssl genpkey -aes-256-cbc -algorithm RSA -out private_encrypted.pem -pkeyopt rsa_keygen_bits:4096
openssl rsa -in private_encrypted.pem -out private.pem
openssl req -key private.pem -new -x509 -days 3650 -out chain.crt
```

Then:

```bash
export CERTIFICATE_CHAIN="$(cat chain.crt)" PRIVATE_KEY="$(cat private.pem)" PRIVATE_KEY_PASSWORD=…
export PUBLISH_TOKEN=…
./gradlew signPlugin            # → build/distributions/vscode-embed-<version>-signed.zip
./gradlew verifyPluginSignature # in a run of its own, after signPlugin: checks the signed zip
./gradlew publishPlugin         # default (stable) channel
./gradlew publishPlugin -Pchannel=beta   # or a beta channel: users add its repository URL to get it
```

**The very first upload is by hand**, on plugins.jetbrains.com → **Upload plugin**, with the signed zip. JetBrains
reviews every new plugin and every update by hand (a few working days) before it appears.

## Versions

1.0.0-beta.1 is the first version. Betas count up (1.0.0-beta.2), then 1.0.0: the IDE sorts them in that order. They all go to the default (Stable) channel, where the
IDE's plugin search finds them; `-Pchannel=beta` is for builds that only people who added that channel's repository
are to get.

## Each new IntelliJ version

`sinceBuild` is 263 (2026.3), with no `untilBuild`: run `verifyPlugin` against each new IntelliJ major, and try the
plugin in it.
