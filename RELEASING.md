# Branches & releasing

Two long-lived branches:

| Branch | Role |
|--------|------|
| `develop` | Integration. Day-to-day commits land here. CI builds `develop-<sha>` images. |
| `master` | Production. Only ever fast-forwarded from `develop`. CI tags `vX.Y.Z` and publishes a GitHub release on every push. The production server tracks this branch. |

`master` is always a strict prefix of `develop`'s history — they cannot diverge.

## Promote develop → master

1. **Write the release notes.** Add a section to the top of `CHANGELOG.md` headed with the
   version, e.g. `## v1.2.0 — 2027-02-01 — Short title`, and commit it to `develop`. The
   release publishes that section (without its heading), followed by the image to pull and a
   link to the full comparison. Trove's "What's new" dialog shows the same text. To preview it:
   `RELEASE_REF=HEAD scripts/release-notes.sh v1.2.0`. Without a section, the notes just list
   the commit subjects since the last release.
2. **Pick the version** if a patch bump isn't right: tag the commit first
   (`git tag v1.2.0 origin/develop && git push origin v1.2.0`), and the pipeline uses that tag as-is.
3. **Promote:**

   ```bash
   ./promote.sh
   ```

This fast-forwards `master` to `origin/develop` and pushes it. The push triggers
`.github/workflows/master-pipeline.yml`, which runs the test suite, computes the next
version (patch bump by default — put `#minor` or `#major` in a commit subject to override),
builds the jar and image, starts the image on an empty database to check it comes up,
pushes it to `ghcr.io/x2-consult/trove`, tags the commit, and publishes the GitHub release
with the notes above.

## Deploy to production

On the production server (checked out on `master`):

```bash
cd /opt/trove && ./deploy.sh
```

`deploy.sh` pulls, rebuilds, stamps the running version (`git describe`) into
`/etc/trove/trove.env` as `APP_VERSION`, and restarts the service. An admin can also
trigger this from the app itself (sidebar → version → **Update now**).

## Hotfixes

If you must patch production without promoting all of `develop`:

```bash
git checkout -b hotfix/xyz master
# ... fix, commit ...
git checkout master && git merge --ff-only hotfix/xyz && git push origin master
git checkout develop && git merge master && git push origin develop   # back-merge
```

This is the only situation where `master` and `develop` can briefly diverge; the back-merge
resolves it.
