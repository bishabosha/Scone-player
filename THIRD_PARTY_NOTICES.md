# Third-Party Notices

This repository's original source code is licensed under Apache-2.0. Third-party
dependencies, tools, libraries, and binaries used during development or in built
application artifacts remain under their own licenses.

This project does not treat third-party software as relicensed under Apache-2.0.
If you build or redistribute application artifacts, review the licenses for all
bundled components and comply with their terms.

## Scope

- The source code in this repository is Apache-2.0 unless a file says otherwise.
- `npm install`, `npm run dev`, and packaging steps may fetch or bundle third-party
  software under separate licenses.
- Local user builds are different from the project maintainers distributing a
  prebuilt app, but they still involve third-party software with its own terms.

## Current project model

This repository is intended to be shared as source code and build instructions.
That is generally different from the project maintainers redistributing a built
application bundle. If the project later starts publishing packaged app
artifacts, the redistribution analysis should be revisited.

## Notable dependencies

The following list highlights important runtime and build-time components that are
currently used by this repository. It is a convenience notice, not an exhaustive
software bill of materials.

### Direct JavaScript dependencies

- Electron: MIT
  - Upstream: https://github.com/electron/electron
- electron-builder: MIT
  - Upstream: https://github.com/electron-userland/electron-builder
- webtorrent: MIT
  - Upstream: https://github.com/webtorrent/webtorrent
- youtube-dl-exec: MIT
  - Upstream: https://github.com/microlinkhq/youtube-dl-exec
- ffprobe-static: MIT package metadata
  - Upstream: https://www.npmjs.com/package/ffprobe-static

### Notable transitive dependencies observed in the current install

- node-datachannel: MPL 2.0
  - Included transitively in the current dependency graph.
  - Upstream package: https://www.npmjs.com/package/node-datachannel

### Scala / Scala.js dependencies declared in `build.sbt`

- cats-effect: Apache-2.0
- circe: Apache-2.0
- calico: Apache-2.0
- fs2-dom: Apache-2.0
- fs2: MIT
- scalajs-dom: MIT

## ffprobe note

This repository currently depends on `ffprobe-static`.

- `ffprobe-static` declares MIT in its package metadata, but it ships `ffprobe`
  binaries derived from the FFmpeg project family.
- The FFmpeg project states that its codebase is mainly LGPL, with optional
  components under GPL. Actual obligations can depend on the specific binaries
  being redistributed.

Because of that, built application artifacts should still carry clear
third-party notices when they bundle these components.

## yt-dlp note

`youtube-dl-exec` is MIT-licensed as a wrapper package. In the current install it
downloads a `yt-dlp` executable during install. The `yt-dlp` project is upstream
licensed under the Unlicense, and its release artifacts may include additional
third-party licensing details depending on the specific release form.

## Redistribution guidance

If you redistribute built application artifacts, a prudent minimum is to include:

- this notice file,
- the Apache-2.0 `LICENSE` file for this repository,
- and any required upstream license texts or attribution notices for bundled
  third-party components.

In particular, review the obligations for any bundled binary dependencies before
distributing packaged app artifacts.

## No warranty

This notice is informational only and is not legal advice.
