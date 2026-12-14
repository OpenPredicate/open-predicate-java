# Releasing

A release is a tag, a GitHub Release, and four artifacts on Maven Central under
`tech.openpredicate`: `openpredicate-core`, `openpredicate-jpa`,
`openpredicate-spring-boot-autoconfigure` and `openpredicate-spring-boot-starter`, all at one
version. Gradle builds resolve them from Maven Central too (`mavenCentral()`); there is no separate
Gradle repository to publish to. The examples under `examples/` are never published.

Publishing the GitHub Release is the trigger: [`.github/workflows/release.yml`](./.github/workflows/release.yml)
checks the tag against the POM version, runs the tests, builds the sources and javadoc jars, signs
every file and uploads the bundle to the Central Portal. Central validates the bundle and
publishes it; a bundle it rejects is not published, and the workflow fails.

**A published version is permanent.** Maven Central never lets one be changed or deleted. A
mistake is fixed by releasing the next version.

## Cutting a release

1. Set the version in every `pom.xml` (the parent and each module's `<parent>`), for example
   `0.2.0`, and say in `README.md` which grammar versions it supports.
2. Optionally, run **Actions → Release → Run workflow** on that branch: a dry run that does
   everything but the upload, signing included.
3. Merge, then tag the merge commit: `git tag -a v0.2.0 -m "v0.2.0" && git push origin v0.2.0`.
4. On GitHub, draft a Release against the tag and **Publish release**.

The artifacts are usually resolvable within half an hour; search.maven.org can take longer to
list them.

## The one-time setup

All of this is done. It is recorded here for whoever has to redo it.

| What | Where |
| --- | --- |
| A Central Portal account, and the namespace `tech.openpredicate` verified by a DNS TXT record on `openpredicate.tech` | https://central.sonatype.com → Namespaces |
| A Central Portal user token, as the repository secrets `CENTRAL_USERNAME` and `CENTRAL_TOKEN` | Central Portal → Account → Generate User Token |
| A signing key ("OpenPredicate releases (RSA)", RSA 4096, fingerprint `4DD5D11308D71E6175A8EEE5028F63554E7EB04C`), its public half on `keyserver.ubuntu.com` and `keys.openpgp.org`, as the secrets `GPG_PRIVATE_KEY` (ASCII-armored) and `GPG_PASSPHRASE` | `gpg --quick-gen-key "…" rsa4096 sign 3y`, then `gpg --keyserver <server> --send-keys <fingerprint>` |

**The key must be RSA.** Central rejected every signature made with an ed25519 key ("Could not
find a public key by the key fingerprint"), although the signatures verified and the key was on
both keyservers.

Signing uses the Bouncy Castle signer of `maven-gpg-plugin`, which reads the key from
`MAVEN_GPG_KEY` and the passphrase from `MAVEN_GPG_PASSPHRASE`, so the runner needs no keyring.
The release job runs in the `maven-central` environment: add a required reviewer to it under
**Settings → Environments** to make publishing a two-person act.

When the key expires, extend it (`gpg --quick-set-expire <fingerprint> 3y`), send it to the
keyserver again, and update `GPG_PRIVATE_KEY`. When the token is revoked or regenerated, update
both Central secrets.

## Checking a release

```bash
curl -sI https://repo1.maven.org/maven2/tech/openpredicate/openpredicate-core/0.2.0/openpredicate-core-0.2.0.pom   # 200 once it is live
```
