# releasing

[ english | [русский](releasing-ru.md) ]

github builds the apks, they are signed on the releaser's machine, and github
puts the signed files into a draft release. the key never goes to github, and
users get nothing until the draft is published by hand.

1. raise `versionCode` and `versionName` in `app/build.gradle.kts`.
2. write the notes in `docs/releases/X.Y.Z.md`, in english and
   russian, all lowercase. the link to the commits is
   added by itself.
3. commit and push `main`.
4. run the script on the machine with the key:

   ```bat
   python tools/release/release.py X.Y.Z
   ```

5. give the apk a spin (signed copies are also in `out/`), then open the draft in
   [releases](https://github.com/fucksynth/tg-ws-proxy-android/releases) and
   press **publish**. the tag appears at that moment, and the app starts
   offering the update.

## what the script does

- pushes the commit to `release/X.Y.Z`. the workflow
  [android.yml](../.github/workflows/android.yml) builds the core and the app,
  runs the tests and leaves the unsigned apks in `unsigned/X.Y.Z`.
- checks that they were built from this commit, that sha-256, the package and
  the version match and that it isn't a debug build.
- signs them with the key from `local.properties`
  (see [building.md](building.md#signing)) and pushes them to `signed/X.Y.Z`.
- [draft.yml](../.github/workflows/draft.yml) checks that the certificate is
  ours, makes the draft and deletes the three temporary branches.

it only uses `git push`, so no github token is needed. running it again
replaces the draft; a published release is never touched.

a fork needs its own key: put the sha-256 of its certificate into `CERT` in
`draft.yml`, and its own repository and package into `release.py`.
