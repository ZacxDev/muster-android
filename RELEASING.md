# Releasing muster-android

A release is a **tag push**. Pushing `v<versionName>` to this repository
starts the homelab Tekton pipeline, which builds the release APK, signs it
with the release key, and publishes the GitHub Release that Obtainium installs
from. Nobody builds or signs a release on a laptop any more; the manual
procedure at the end is the fallback for when the pipeline is down.

## Cut release `v<next>`

1. **Bump the version in a PR.** In `app/build.gradle.kts` set
   `versionName = "<next>"` and raise `versionCode` by one. Title the PR
   `<next>: <one-line summary>`, the way earlier releases are titled; the
   squash commit's subject becomes the release title, and its message the
   release notes.
2. **Merge it** once CI is green.
3. **Tag the merge commit and push the tag:**

   ```sh
   git fetch origin
   sha=$(git rev-parse origin/main)          # the squash commit from step 2
   git log --oneline -1 "$sha"               # check it is the bump
   git tag "v<next>" "$sha"
   git push origin "v<next>"
   ```

   The tag must be exactly `v` followed by the new `versionName`
   (`versionName = "0.4.6"` -> `v0.4.6`).
4. **Wait for the release.** Every run starts cold and downloads the Android
   SDK twice (once for the build, once for signing from a clean copy of the
   tag), so it is slow; the pipeline gives up after 90 minutes. Then check it:

   ```sh
   gh release view "v<next>" -R ZacxDev/muster-android --json name,assets --jq '.name, .assets[].name'
   # muster <next> (<summary>)
   # muster-<next>.apk
   # muster-<next>.apk.sha256
   ```

   Obtainium picks it up on its next check.

## What the pipeline does

For a `v*` tag pushed by the repository owner (any other sender, a tag
deletion or a non-`v` tag starts nothing):

1. **Clone the tag** and refuse unless the tag points at the commit the push
   named and `versionName` in `app/build.gradle.kts` equals the tag without its
   `v`. A copy of the tree is set aside before any build code runs.
2. **Build** with the flake, exactly as by hand:
   `nix develop -c ./gradlew --no-daemon -q assembleRelease`. This step has no
   key, no token and no access to the set-aside copy.
3. **Sign** from the set-aside copy, not the build tree:
   `KS_PASS=file:<password file> scripts/sign-release <unsigned.apk> <keystore>
   muster-release <certificate SHA-256> muster-<ver>.apk`. The password is only
   ever a file. `sign-release` refuses unless v2 and v3 verify and the signer's
   certificate is the one recorded in the README (`f660222a…f5e6`). Then
   `sha256sum muster-<ver>.apk > muster-<ver>.apk.sha256`.
4. **Publish**: refuse if any release, published or draft, already carries
   the tag (it never uploads over one); otherwise
   `gh release create v<ver> --target <commit>` with the two assets. Then
   verify by content: the tag resolves to the built commit, the release is
   published with exactly the two assets, and the downloaded APK's sha256 is
   the signed one.

The asset names are a contract with Obtainium: `muster-<ver>.apk` and
`muster-<ver>.apk.sha256`. Do not rename them.

The release key is never in this repository. It is held encrypted in the
homelab's GitOps repository and mounted only into the signing step, in a
namespace of its own, on the homelab's own machines.

## When a release fails

- **The run failed before publishing** (no release exists for the tag): fix
  the cause, then delete the tag and push it again, which starts a new run.

  ```sh
  git push origin --delete "v<next>"
  git push origin "v<next>"
  ```

  If the fix needed a new commit, bump nothing; move the tag:
  `git tag -f "v<next>" <new sha>` before pushing it again. `versionName` must
  still match.
- **A release for the tag already exists** (the run says so and stops): the
  pipeline never overwrites a published APK, because a phone may already have
  installed it. If that release is wrong, delete it on GitHub first, then
  re-push the tag as above. If it is right, there is nothing to do.
- **The wrong commit was released**: do not reuse the version. Bump to the
  next `versionName`/`versionCode` and release that; Android refuses to
  install a lower `versionCode` over a higher one.

## Manual fallback

Only when the pipeline is unavailable, on the machine that holds the release
key:

```sh
git fetch origin && git checkout <merge sha>
nix develop -c ./gradlew --no-daemon -q assembleRelease    # without the flake Gradle picks JVM 8 and fails
KS_PASS=file:<keystore.pass> nix develop -c scripts/sign-release \
  app/build/outputs/apk/release/app-release-unsigned.apk <muster-release.p12> muster-release \
  f660222a463633f6e65a87a1701d9ec862364ba4649e8e09d34b8171ad20f5e6 muster-<next>.apk
sha256sum muster-<next>.apk > muster-<next>.apk.sha256
git ls-remote --tags origin "v<next>"          # must print nothing: on an EXISTING tag
                                               # gh release create ignores --target
gh release create "v<next>" -R ZacxDev/muster-android --target <merge sha> \
  --title "muster <next> (<summary>)" muster-<next>.apk muster-<next>.apk.sha256
gh api repos/ZacxDev/muster-android/commits/v<next> --jq .sha   # must be <merge sha>
```

Note that `gh release create` makes the tag, and that tag push starts the
pipeline too; its run then stops at "a release already carries the tag",
which is expected.
