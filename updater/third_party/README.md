# Copied sources, unmodified

The full build's watch installer speaks ADB to the watch's Wireless debugging. These libraries are published only on
JitPack, which glucowatch's build does not use, so their sources are copied here as they are upstream.

| Library | Upstream commit | Licence | Where |
|---|---|---|---|
| [libadb-android](https://github.com/MuntashirAkon/libadb-android) | e07f748785698132bbbeea9593adc64f2c1e7438 | Apache-2.0 (chosen from GPL-3.0-or-later OR Apache-2.0); some files also BSD-3-Clause or MIT | `src/main/java/io/github/muntashirakon/adb` |
| [spake2-java](https://github.com/MuntashirAkon/spake2-java) (the pure-Java module) | 39dc3b803874bebbaf0237bc9d6bba2ea0b3f31b | LGPL-3.0 | `src/main/java/io/github/muntashirakon/crypto` |

spake2-java is LGPL-3.0: its source is the upstream commit above, unmodified, and may be replaced by any compatible
build of it.
