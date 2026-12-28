# Fork release handoff

Use this checklist only when a release has been authorized. An ordinary PR does
not require creating a tag, a release, or a new latest version. The PR's Books
packages are preview artifacts, not tagged-release assets.

1. Record the stable tag and resolve its full commit (not a branch with the same
   name). Run Test & Benchmark on that tag. Both Windows and Mac Books jobs must
   pass, exercising the *extracted* archive. Never rename a PR archive to
   look like a release build. Download the two artifacts from this exact run.
2. Verify each archive against its own SHA256SUMS before combining those two
   lines as `SHA256SUMS-books.txt`. Stage these three files for the approved
   release: `WindowsBooks-<commit>.zip`, `MacBooks-<commit>.tar.gz`, and
   `SHA256SUMS-books.txt`. Do not substitute a registry wheel or silently
   overwrite a same-named asset. A checksum proves byte identity, not safety
   or compatibility on a user's physical device.
3. Confirm the tagged Java CLI ZIP and native archives for Linux x64/ARM64,
   Windows x64 and macOS ARM64 were built from the same tag. A cancelled Mac
   job does not produce a release-ready Mac binary. To recover just that job,
   choose **Native binaries → Run workflow** on the default branch with
   `platform=macos-arm64`, `release-tag` and `version` set to the existing
   release. First verify the tag commit and that its asset really is absent.
   Use the no-overwrite workflow, not a historical revision. Recovering an old
   tag does not grant permission to move `latest` or replace other assets.
4. After attaching **only the approved files**, get fresh release metadata and
   its actual published checksum file in an empty directory. For example:

   ```bash
   repo=KenShinNguyen/opendataloader-pdf
   tag=vX.Y.Z     # supply the real stable tag
   commit=$(gh api "repos/$repo/commits/tags/$tag" --jq .sha)
   gh api "repos/$repo/releases/tags/$tag" > release.json
   gh release download "$tag" --repo "$repo" --pattern SHA256SUMS-books.txt
   python /path/to/checkout/scripts/check-release-assets.py \
     --release-json release.json --tag "$tag" --commit "$commit" \
     --checksums SHA256SUMS-books.txt
   ```

5. A missing asset, different commit, pending upload, or digest mismatch is
   **not ready**. Only consider promoting a *newer* stable release after the
   validator passes, tagged build and smoke checks are green, and promotion is
   authorized. The validator only reads local files; it does not publish or
   change the latest release. Existing releases are not altered by this PR.
