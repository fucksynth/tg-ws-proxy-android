# Releasing

[ English | [Русский](releasing-ru.md) ]

GitHub builds the APKs, they are signed on the releaser's machine, and GitHub
puts the signed files into a draft release. The key never goes to GitHub, and
nothing reaches users until the draft is published by hand.

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Write the notes in `docs/releases/X.Y.Z.md`. The link to the commits is
   added by itself.
3. Commit and push `main`.
4. Run the script on the machine with the key:

   ```bat
   python tools/release/release.py X.Y.Z
   ```

5. Try the APK (signed copies are also in `out/`), then open the draft in
   [Releases](https://github.com/fucksynth/tg-ws-proxy-android/releases) and
   press **Publish**. The tag appears at that moment, and the app starts
   offering the update.

## What the script does

- Pushes the commit to `release/X.Y.Z`. The workflow
  [android.yml](../.github/workflows/android.yml) builds the core and the app,
  runs the tests and leaves the unsigned APKs in `unsigned/X.Y.Z`.
- Checks that they were built from this commit, that SHA-256, the package and
  the version match and that it isn't a debug build.
- Signs them with the key from `local.properties`
  (see [building.md](building.md#signing)) and pushes them to `signed/X.Y.Z`.
- [draft.yml](../.github/workflows/draft.yml) checks that the certificate is
  ours, makes the draft and deletes the three temporary branches.

It only uses `git push`, so no GitHub token is needed. Running it again
replaces the draft; a published release is never touched.

A fork needs its own key: put the SHA-256 of its certificate into `CERT` in
`draft.yml`, and its own repository and package into `release.py`.
