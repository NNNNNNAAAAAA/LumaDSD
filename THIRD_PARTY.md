# Third-party components

The MIT license applies to original LumaDSD code. The packages in deps.txt retain their respective licenses. APKs include this file and the license texts in licenses/. No libraries are built from private sources.

- [QuickJS 2026-06-04](https://bellard.org/quickjs/quickjs-2026-06-04.tar.xz), Fabrice Bellard and Charlie Gordon, MIT. Only the engine is linked into libsource.so. The QuickJS command line, standard library and OS bindings are excluded.
- [OkHttp 3.14.9](https://github.com/square/okhttp/tree/parent-3.14.9) and [Okio 1.17.5](https://github.com/square/okio/tree/okio-parent-1.17.5), Square, Inc., Apache License 2.0.

- [FFmpeg](https://github.com/FFmpeg/FFmpeg/tree/n8.1.3), copyright the FFmpeg developers. The APK dynamically links libffmpeg.so from [ffmpeg-standard 8.1.3-r1](https://github.com/yearsyan/ffmpeg-android-build), whose Maven metadata declares LGPL 2.1. See [the build recipes and components](https://github.com/yearsyan/ffmpeg-android-build) and [FFmpeg licensing](https://ffmpeg.org/legal.html). No modifications to FFmpeg.
- [jcifs-ng 2.1.10](https://github.com/AgNO3/jcifs-ng), copyright the jCIFS and jcifs-ng contributors, LGPL. [Source archive](https://repo.maven.apache.org/maven2/eu/agno3/jcifs/jcifs-ng/2.1.10/jcifs-ng-2.1.10-sources.jar).
- [Bouncy Castle 1.76](https://github.com/bcgit/bc-java/tree/r1rv76), copyright The Legion of the Bouncy Castle Inc., Bouncy Castle License.
- [SLF4J API and NOP 1.7.36](https://github.com/qos-ch/slf4j/tree/v_1.7.36), copyright QOS.ch Sarl, MIT.
- [juniversalchardet 2.4.0](https://github.com/albfernandez/juniversalchardet), copyright the Mozilla, juniversalchardet and port contributors. Unmodified charset detection library used under the LGPL 3.0 option. [Corresponding source](https://repo.maven.apache.org/maven2/com/github/albfernandez/juniversalchardet/2.4.0/juniversalchardet-2.4.0-sources.jar).

- [pypinyin 0.55.0](https://pypi.org/project/pypinyin/0.55.0/) (MIT, see licenses/Pinyin.txt). The offline Han reading table is derived from its pinyin_dict.json. To regenerate it, save the release wheel as local/pinyin.whl and run `python qa/pinyin.py`. The app does not require Python.

To modify and relink a dependency, substitute its rebuilt Maven artifact under local/libs/ or local/ff8.aar, update the matching SHA-256 in deps.txt and run build.ps1 -Dependencies with a new output directory or clean checkout. Development builds are locally signed. You can install your own rebuild after removing a differently signed installation. Reverse engineering to debug modifications to LGPL libraries is permitted. These components are provided without warranty.
